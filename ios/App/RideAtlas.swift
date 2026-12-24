import Foundation
import SwiftUI

/// A sparse, offline grid. No track, exact location, date or source identifier
/// escapes the worker. A cell counts each contributing file at most once.
struct RideAtlas: Sendable {
  struct Cell: Hashable, Sendable {
    static let scale = 50
    static let width = 360 * scale
    let x: Int
    let y: Int

    init(_ point: GPXPoint) {
      x = Int(floor((point.lon + 180) * Double(Self.scale))) % Self.width
      y = min(180 * Self.scale - 1, Int(floor((point.lat + 90) * Double(Self.scale))))
    }
  }

  private(set) var cells: [Cell: Int] = [:]
  private(set) var rides = 0
  private(set) var meters = 0.0
  private(set) var longest = 0.0

  /// Protect both ends of every section, including recording gaps and merged rides.
  static func boundaries(_ route: GPXRoute) -> [GPXPoint] {
    route.source.segments.flatMap { [$0.first, $0.last].compactMap { $0 } }
  }

  struct Source: Equatable, Sendable {
    let file: URL
    let version: TourPlanStore.SourceVersion
    let boundaries: [GPXPoint]

    init(_ route: GPXRoute) throws {
      guard let url = route.storedFile, let stamp = route.storedVersion else { throw GPXError.read }
      file = url
      version = stamp
      boundaries = RideAtlas.boundaries(route)
    }

    var unchanged: Bool { TourPlanStore.SourceVersion(file) == version }
  }

  mutating func add(_ route: GPXRoute, centers: [GPXPoint], radius: Int) throws {
    var seen = Set<Cell>()
    var distance = 0.0
    // Include the route's own boundaries even if the caller omits one.
    let protected = (centers + Self.boundaries(route)).sorted { $0.lat < $1.lat }
    let diameter = 2 * (Double(max(radius, 500)) + 0.1)
    for (index, leg) in route.legs.enumerated() {
      if index.isMultiple(of: 512) { try Task.checkCancellation() }
      let length = leg.end - leg.start
      let limit = length + diameter
      // Latitude alone provides a conservative lower bound on great-circle distance.
      // Find the narrow band of candidate zones before computing spherical distances.
      let delta = limit / 111_000
      var left = 0
      var right = protected.count
      while left < right {
        let mid = (left + right) / 2
        if protected[mid].lat < leg.from.lat - delta { left = mid + 1 } else { right = mid }
      }
      let candidates = protected[left...].lazy.prefix { $0.lat <= leg.from.lat + delta }
      let hidden = candidates.contains { center in
        let a = center.leg(to: leg.from).meters
        guard a <= limit else { return false }
        return a + center.leg(to: leg.to).meters <= limit
      }
      guard !hidden else { continue }
      distance += length
      seen.insert(Cell(leg.from))
      seen.insert(Cell(leg.to))
    }
    guard !seen.isEmpty else { return }
    for cell in seen { cells[cell, default: 0] += 1 }
    rides += 1
    meters += distance
    longest = max(longest, distance)
  }

  @MainActor func recap(year: Int) -> String? {
    guard rides > 0 else { return nil }
    return """
      Mein Motorradjahr \(year)
      \(rides) \(rides == 1 ? "Fahrt" : "Fahrten") · \(GPXModel.distance(meters))
      Längste Fahrt · \(GPXModel.distance(longest))
      OpenSAB · Strecken außerhalb der Privatzonen
      """
  }
}

private actor RideAtlasWorker {
  /// Read one route at a time. Collect all zones before accepting a single leg.
  /// If a file becomes unavailable the entire request fails closed.
  func build(ids: [UUID], store: RideStore, radius: Int) async throws -> RideAtlas {
    var sources: [RideAtlas.Source] = []
    for id in ids {
      try Task.checkCancellation()
      sources.append(try RideAtlas.Source(await store.storedRoute(id)))
    }
    let centers = sources.flatMap(\.boundaries)
    var atlas = RideAtlas()
    for (id, source) in zip(ids, sources) {
      try Task.checkCancellation()
      let route = try await store.storedRoute(id)
      guard try RideAtlas.Source(route) == source else { throw GPXError.read }
      try atlas.add(route, centers: centers, radius: radius)
    }
    guard sources.allSatisfy(\.unchanged) else { throw GPXError.read }
    return atlas
  }
}

struct RideAtlasView: View {
  let ids: [UUID]
  let store: RideStore
  var year: Int?
  @State private var radius = 500
  @State private var atlas: RideAtlas?
  @State private var failed = false

  private struct Request: Equatable {
    let ids: [UUID]
    let radius: Int
    let year: Int?
  }
  @State private var loaded: Request?

  var body: some View {
    let request = Request(ids: ids, radius: radius, year: year)
    List {
      Section {
        Picker("Privatradius", selection: $radius) {
          Text("500 m").tag(500)
          Text("1 km").tag(1000)
          Text("2 km").tag(2000)
          Text("5 km").tag(5000)
        }
      } footer: {
        Text(
          "Start und Ziel jedes Abschnitts bleiben in der gesamten Auswahl verborgen. Das gilt auch für spätere Durchfahrten. Die Originalfahrten bleiben erhalten."
        )
      }
      if loaded != request {
        ProgressView("Privatzonen werden geprüft …")
      } else if failed {
        ContentUnavailableView(
          "Fahrt nicht lesbar", systemImage: "lock",
          description: Text("Öffne das Fahrtenbuch erneut und prüfe die Auswahl."))
      } else if let atlas, atlas.rides > 0 {
        Section {
          AtlasGrid(atlas: atlas)
            .frame(height: 270)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Regionskarte mit \(atlas.cells.count) besuchten Feldern")
          LabeledContent("Felder", value: String(atlas.cells.count))
          LabeledContent("Fahrten mit sichtbaren Punkten", value: "\(atlas.rides) / \(ids.count)")
        } header: {
          Text("Regionskarte · Norden oben")
        } footer: {
          Text(
            "Ein Feld entspricht 0,02° Breite und Länge. Kräftigere Punkte zeigen häufiger besuchte Felder. Die Karte entsteht lokal ohne Kartendienst."
          )
        }
        if let year, let text = atlas.recap(year: year) {
          Section {
            Text(verbatim: text)
            ShareLink(item: text) {
              Label("Jahresrückblick teilen", systemImage: "square.and.arrow.up")
            }.accessibilityIdentifier("rides.shareRecap")
          } header: {
            Text("Vorschau")
          } footer: {
            Text("Du teilst nur diesen Text. Die Karte und alle Namen bleiben auf deinem iPhone.")
          }
        }
      } else {
        ContentUnavailableView(
          "Keine sichtbaren Strecken", systemImage: "map",
          description: Text("Alle Abschnitte liegen in einer Privatzone oder berühren sie."))
      }
    }
    .navigationTitle(year.map { "Rückblick \($0)" } ?? "Regionskarte")
    .task(id: request) {
      do {
        let result = try await RideAtlasWorker().build(
          ids: request.ids, store: store, radius: request.radius)
        try Task.checkCancellation()
        atlas = result
        failed = false
        loaded = request
      } catch {
        guard !Task.isCancelled else { return }
        failed = true
        atlas = nil
        loaded = request
      }
    }
  }
}

private struct AtlasGrid: View {
  let atlas: RideAtlas

  var body: some View {
    Canvas { context, size in
      let cells = atlas.cells
      let columns = Set(cells.keys.map(\.x)).sorted()
      guard let first = columns.first, let last = columns.last,
        let south = cells.keys.map(\.y).min(), let north = cells.keys.map(\.y).max(),
        let peak = cells.values.max()
      else { return }
      // Cut at the largest empty arc so neighbouring dateline cells stay together.
      let width = RideAtlas.Cell.width
      var origin = first
      var gap = first + width - last
      for (a, b) in zip(columns, columns.dropFirst()) where b - a > gap {
        gap = b - a
        origin = b
      }
      let latitude = Double(north + south + 1) / Double(2 * RideAtlas.Cell.scale) - 90
      let ratio = max(0.05, cos(latitude * .pi / 180))
      let spanX = Double(width - gap) * ratio
      let spanY = Double(north - south)
      guard size.width > 32, size.height > 66 else { return }
      let step = min((size.width - 30) / max(1, spanX), (size.height - 64) / max(1, spanY))
      let dot = max(2, min(14, step * 0.9))
      var grid = Path()
      for i in 1...3 {
        let x = size.width * Double(i) / 4
        let y = 24 + (size.height - 48) * Double(i) / 4
        grid.move(to: CGPoint(x: x, y: 24))
        grid.addLine(to: CGPoint(x: x, y: size.height - 24))
        grid.move(to: CGPoint(x: 0, y: y))
        grid.addLine(to: CGPoint(x: size.width, y: y))
      }
      context.stroke(
        grid, with: .color(.secondary.opacity(0.25)),
        style: StrokeStyle(lineWidth: 0.5, dash: [3, 5]))
      for (cell, count) in cells {
        let dx = Double((cell.x + width - origin) % width) * ratio
        let x = size.width / 2 + (dx - spanX / 2) * step
        let y = size.height / 2 + (spanY / 2 - Double(cell.y - south)) * step
        let marker = CGRect(x: x - dot / 2, y: y - dot / 2, width: dot, height: dot)
        let opacity = 0.35 + 0.65 * Double(count) / Double(peak)
        context.fill(Path(ellipseIn: marker), with: .color(.orange.opacity(opacity)))
      }
      let scale = Double(RideAtlas.Cell.scale)
      let approximateWidth = Int((size.width / step * 111.195 / scale).rounded())
      context.draw(
        Text("Breite ca. \(approximateWidth) km").font(.caption),
        at: CGPoint(x: size.width / 2, y: 12))
      let lon = (Double(origin) + 0.5 + Double(width - gap) / 2) / scale - 180
      let label = String(format: "Mitte  %.2f°   %.2f°", latitude, lon > 180 ? lon - 360 : lon)
      context.draw(
        Text(label).font(.caption.monospacedDigit()),
        at: CGPoint(x: size.width / 2, y: size.height - 10))
    }
    .background(.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
  }
}
