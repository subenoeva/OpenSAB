import Foundation

/// A log entry is a separate, validated GPXSource. No link to the original document
/// and no persistent index. Backups and deletions cannot leave a stale route list.
actor RideStore {
  struct Entry: Identifiable, Sendable {
    let id: UUID
    let name: String
    let date: Date?
    let length: Double?
    let imported: Date
    let measurement: RideStatistics.Measurement?
    let rideCount: Int
    let pointCount: Int

    init(id: UUID, route: GPXRoute?, imported: Date) {
      self.id = id
      self.measurement = route.flatMap(RideStatistics.Measurement.init)
      self.name = route?.name ?? "Nicht lesbare Fahrt"
      self.date = route?.legs.first?.from.time
      self.length = route?.length
      self.imported = imported
      self.rideCount = route?.source.rideCount ?? 0
      self.pointCount = (route?.legs.count ?? 0) + (route?.source.segments.count ?? 0)
    }
  }

  private let folder: URL
  nonisolated let checkpoint: RecordingCheckpoint
  init(folder: URL = AppData.support.appending(path: "OpenSAB-Rides")) {
    self.folder = folder
    checkpoint = RecordingCheckpoint(folder: folder)
  }

  private func file(_ id: UUID) -> GPXStore {
    GPXStore(file: folder.appending(path: id.uuidString + ".json"))
  }

  #if DEBUG && targetEnvironment(simulator)
    func seedMergeExercise() async throws {
      let flags = ProcessInfo.processInfo.arguments
      let parent = folder.deletingLastPathComponent().standardizedFileURL
      guard flags.contains("-isolatedCockpit"), flags.contains("-seedRideMerge"),
        parent.deletingLastPathComponent().path == URL.temporaryDirectory.standardizedFileURL.path,
        UUID(uuidString: parent.lastPathComponent) != nil,
        try await list().isEmpty
      else { return }
      for index in 1...2 {
        let points = (0...20).map { x in
          GPXPoint(lat: 0, lon: Double(index * 30 + x) / 1000)
        }
        let id = UUID(uuid: (0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, UInt8(index)))
        _ = try await saveRecording(.init(name: "Etappe \(index)", segments: [points]), id: id)
      }
    }
  #endif

  func list() async throws -> [Entry] {
    guard FileManager.default.fileExists(atPath: folder.path) else { return [] }
    let urls = try FileManager.default.contentsOfDirectory(
      at: folder,
      includingPropertiesForKeys: [.creationDateKey, .isRegularFileKey, .isSymbolicLinkKey])
    var entries: [Entry] = []
    for url in urls {
      try Task.checkCancellation()
      guard let id = UUID(uuidString: url.deletingPathExtension().lastPathComponent),
        url.lastPathComponent == id.uuidString + ".json",
        let info = try? url.resourceValues(forKeys: [
          .creationDateKey, .isRegularFileKey, .isSymbolicLinkKey,
        ]),
        info.isRegularFile == true, info.isSymbolicLink != true
      else { continue }
      let route = try? await file(id).load()
      entries.append(Entry(id: id, route: route, imported: info.creationDate ?? .distantPast))
    }
    return entries.sorted { $0.imported > $1.imported }
  }

  func add(_ url: URL) async throws -> Entry {
    let id = UUID()
    let route = try await file(id).replace(with: url, keepMeasurements: true)
    return Entry(id: id, route: route, imported: Date())
  }

  func saveRecording(_ source: GPXSource, id: UUID = UUID()) async throws -> UUID {
    let route = try GPXRoute(source)
    if let existing = try await recordedRide(id) {
      guard existing.source.segments == route.source.segments else { throw GPXError.store }
      return id
    }
    try await file(id).save(route)
    return id
  }

  /// Don't treat a protected, temporarily unavailable ride as a new save.
  private func recordedRide(_ id: UUID) async throws -> GPXRoute? {
    let storage = file(id)
    do {
      _ = try storage.file.resourceValues(forKeys: [.isRegularFileKey])
    } catch CocoaError.fileReadNoSuchFile {
      return nil
    } catch CocoaError.fileNoSuchFile {
      return nil
    }
    guard let route = try await storage.load() else { throw GPXError.read }
    return route
  }

  func interruptedRecording() async throws -> (RecordingCheckpoint.Draft, Bool)? {
    guard let draft = try checkpoint.load() else { return nil }
    // Saving and removing the draft are separate atomic operations. Resolve a
    // completed save before offering any controls that could extend the ride.
    if let completed = try await recordedRide(draft.id) {
      let source = GPXSource(name: "", segments: RecordingCheckpoint.Sample.segments(draft.samples))
      guard try GPXRoute(source).source.segments == completed.source.segments else {
        throw GPXError.read
      }
      return (draft, true)
    }
    return (draft, false)
  }

  func storedRoute(_ id: UUID) async throws -> GPXRoute {
    guard let route = try await file(id).load() else { throw GPXError.read }
    return route
  }

  func load(_ id: UUID) async throws -> RideAnalysis {
    RideAnalysis(route: try await storedRoute(id))
  }

  func delete(_ id: UUID) async throws {
    // Let recovery resolve an interrupted commit before its receipt is removed.
    guard try !checkpoint.contains(id) else { throw GPXError.delete }
    try await file(id).delete()
  }
}

struct RideAnalysis: Sendable {
  /// Standalone example, never inserted into RideStore or included in backups.
  static let example: RideAnalysis = {
    let route = GPXRoute.example
    var points: [GPXPoint] = []
    let start = Date(timeIntervalSince1970: 1_767_268_800)
    for (index, leg) in route.legs.enumerated() {
      let n = Int(ceil((leg.end - leg.start) / 25))
      for i in (index == 0 ? 0 : 1)...n {
        let fraction = Double(i) / Double(n)
        let distance = leg.start + (leg.end - leg.start) * fraction
        let position = distance / route.length * .pi
        points.append(
          GPXPoint(
            lat: leg.from.lat + (leg.to.lat - leg.from.lat) * fraction,
            lon: leg.from.lon + (leg.to.lon - leg.from.lon) * fraction,
            elevation: 22 + 13 * sin(position * 3) + 6 * cos(position * 9),
            time: start.addingTimeInterval(distance / 9 + 12 * sin(position * 2))))
      }
    }
    let source = GPXSource(name: "Hafenrunde · Demo", segments: [points])
    return RideAnalysis(route: (try? GPXRoute(source, isExample: true)) ?? route)
  }()

  struct Split: Identifiable, Sendable {
    let id: Int
    let length: Double
    var duration: Double? = 0
    var ascent: Double? = 0
    var descent: Double? = 0

    var speed: Double? {
      guard let duration, duration > 0 else { return nil }
      return length * 3.6 / duration
    }

    mutating func add(_ leg: GPXRoute.Leg, fraction: Double) {
      if let a = leg.from.time, let b = leg.to.time, b > a {
        duration = duration.map { $0 + b.timeIntervalSince(a) * fraction }
      } else {
        duration = nil
      }
      if let a = leg.from.elevation, let b = leg.to.elevation {
        ascent = ascent.map { $0 + max(0, b - a) * fraction }
        descent = descent.map { $0 + max(0, a - b) * fraction }
      } else {
        ascent = nil
        descent = nil
      }
    }
  }

  let route: GPXRoute
  let total: Split
  let splits: [Split]
  let curves: Int?
  let elevations: ClosedRange<Double>?

  init(route: GPXRoute) {
    self.route = route
    var total = Split(id: 0, length: route.length)
    // A small malicious file can describe billions of kilometres. Never allocate
    // or iterate over an unbounded distance.
    let count = route.length <= 10_000_000 ? Int(ceil(route.length / 1_000)) : 0
    var splits = (0..<count).map { i in
      Split(id: i + 1, length: min(1_000, route.length - Double(i) * 1_000))
    }
    var low = Double.infinity
    var high = -Double.infinity
    for leg in route.legs {
      total.add(leg, fraction: 1)
      if let a = leg.from.elevation, let b = leg.to.elevation {
        low = min(low, a, b)
        high = max(high, a, b)
      }
      guard count > 0 else { continue }
      let first = min(count - 1, Int(leg.start / 1_000))
      let last = min(count - 1, Int(leg.end / 1_000))
      for i in first...last {
        let start = Double(i) * 1_000
        let overlap = min(leg.end, start + 1_000) - max(leg.start, start)
        if overlap > 0 { splits[i].add(leg, fraction: overlap / (leg.end - leg.start)) }
      }
    }
    self.total = total
    self.splits = splits
    elevations = low.isFinite ? low...high : nil
    curves = Self.curveCount(route.legs)
  }

  /// Group nearby bends of the same sign. Ignore short GPS jitter and never
  /// count across recording gaps or widely separated waypoints.
  private static func curveCount(_ legs: [GPXRoute.Leg]) -> Int? {
    var anchor = legs[0].from
    var heading: Double?
    var accumulated = 0.0
    var count = 0
    var measured = false
    for leg in legs {
      if leg.startsSegment {
        anchor = leg.from
        heading = nil
        accumulated = 0
      }
      let sample = anchor.leg(to: leg.to)
      if sample.meters < 15 { continue }
      anchor = leg.to
      if sample.meters > 100 {
        heading = nil
        accumulated = 0
        continue
      }
      defer { heading = sample.bearing }
      guard let prior = heading else { continue }
      measured = true
      let change = (sample.bearing - prior).remainder(dividingBy: 360)
      if abs(change) < 3 {
        accumulated = 0
      } else {
        if accumulated.sign != change.sign { accumulated = 0 }
        if abs(accumulated) < 30 && abs(accumulated + change) >= 30 { count += 1 }
        accumulated += change
      }
    }
    return measured ? count : nil
  }
}
