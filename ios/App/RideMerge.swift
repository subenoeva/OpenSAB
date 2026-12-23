import Foundation

/// A short-lived preview. The persisted GPX contains neither original file IDs
/// nor a list of the names of the source rides.
struct RideMerge: Sendable {
  enum Failure: String, LocalizedError {
    case selection = "Wähle mindestens zwei verschiedene Fahrten."
    case limit = "Eine Tour kann insgesamt bis zu zehn Teilfahrten enthalten."
    case name = "Gib einen Namen mit bis zu 96 Zeichen ohne Steuerzeichen ein."
    case changed = "Eine Fahrt hat sich geändert. Bitte öffne die Vorschau erneut."
    case missing = "Eine Fahrt ist nicht mehr lesbar. Bitte prüfe die Auswahl."
    var errorDescription: String? { rawValue }
  }

  struct Part: Identifiable, Equatable, Sendable {
    let id: UUID
    let name: String
    let length: Double
    let gap: Double?
    let overlaps: Bool
    let segments: Int
  }

  let id = UUID()
  let route: GPXRoute
  let parts: [Part]

  static func checkedName(_ text: String) throws -> String {
    let name = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !name.isEmpty, name.unicodeScalars.count <= 96,
      name.rangeOfCharacter(from: .controlCharacters) == nil
    else { throw Failure.name }
    return name
  }
}

extension RideStore {
  func previewMerge(_ ids: [UUID], name: String) async throws -> RideMerge {
    guard ids.count <= GPXSource.maximumRides else { throw RideMerge.Failure.limit }
    guard ids.count >= 2, Set(ids).count == ids.count else { throw RideMerge.Failure.selection }
    let title = try RideMerge.checkedName(name)
    var segments: [[GPXPoint]] = []
    var breaks: [Int] = []
    var count = 0
    var parts: [RideMerge.Part] = []
    for id in ids {
      try Task.checkCancellation()
      let route: GPXRoute
      do {
        route = try await storedRoute(id)
      } catch is CancellationError {
        throw CancellationError()
      } catch {
        throw RideMerge.Failure.missing
      }
      let source = route.source
      count += route.legs.count + source.segments.count
      guard count <= GPXReader.maxPoints else { throw GPXError.pointLimit }
      let first = route.legs[0].from
      let previous = segments.last?.last
      let overlap: Bool
      if let end = previous?.time, let start = first.time {
        overlap = start < end
      } else {
        overlap = false
      }
      parts.append(
        .init(
          id: id, name: source.name, length: route.length,
          gap: previous?.leg(to: first).meters, overlaps: overlap, segments: source.segments.count))
      // Preserve every original break, even if the two boundary fixes coincide.
      if !segments.isEmpty { breaks.append(segments.count) }
      for index in source.rideBreaks ?? [] { breaks.append(segments.count + index) }
      guard breaks.count < GPXSource.maximumRides else { throw RideMerge.Failure.limit }
      segments.append(contentsOf: source.segments)
    }
    try Task.checkCancellation()
    let route = try GPXRoute(GPXSource(name: title, segments: segments, rideBreaks: breaks))
    return RideMerge(route: route, parts: parts)
  }

  func saveMerge(_ preview: RideMerge) async throws -> Entry {
    // Re-read and compare before committing. A restore or deletion while the
    // sheet was open must not resurrect stale positions from the preview.
    let now = try await previewMerge(preview.parts.map(\.id), name: preview.route.name)
    guard preview.route.source == now.route.source, preview.parts == now.parts else {
      throw RideMerge.Failure.changed
    }
    try Task.checkCancellation()
    let id = try await saveRecording(now.route.source, id: preview.id)
    return Entry(id: id, route: now.route, imported: .now)
  }
}
