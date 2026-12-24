import Foundation

/// A draft lives in the same private sandbox as its ride log, never in the
/// list of completed rides. A fix extends only the last, bounded page.
struct RecordingCheckpoint: Sendable {
  struct Sample: Codable, Sendable {
    let point: GPXPoint
    let startsSegment: Bool

    static func segments(_ samples: [Self]) -> [[GPXPoint]] {
      var result: [[GPXPoint]] = []
      for sample in samples {
        if sample.startsSegment { result.append([]) }
        result[result.count - 1].append(sample.point)
      }
      return result
    }
  }

  struct Draft: Sendable {
    let id: UUID
    let start: Date
    let automatic: Bool
    let assigned: MaintenanceBike?
    let samples: [Sample]
    let meters: Double
  }

  private struct Page: Codable {
    let version: Int
    let id: UUID
    let number: Int
    let start: Date
    let automatic: Bool
    let assigned: MaintenanceBike?
    let samples: [Sample]
  }

  static let capacity = 64
  private let directory: URL
  private let discarded: URL

  init(folder: URL) {
    directory = folder.appending(path: ".recording")
    discarded = folder.appending(path: ".recording-discarded")
  }

  private func hasDirectory(_ url: URL) throws -> Bool {
    do {
      var fresh = url
      fresh.removeAllCachedResourceValues()
      let info = try fresh.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
      guard info.isDirectory == true, info.isSymbolicLink != true else { throw GPXError.read }
      return true
    } catch CocoaError.fileReadNoSuchFile {
      return false
    } catch CocoaError.fileNoSuchFile {
      return false
    }
  }

  var needsRecovery: Bool {
    // Don't overwrite inaccessible data when protected files are unavailable.
    (try? (hasDirectory(directory) || hasDirectory(discarded))) ?? true
  }

  private func page(_ number: Int) -> URL {
    directory.appending(path: "\(number).part")
  }

  private func readPage(_ number: Int) throws -> Page {
    let url = page(number)
    let info = try url.resourceValues(forKeys: [
      .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey,
    ])
    guard info.isRegularFile == true, info.isSymbolicLink != true,
      let size = info.fileSize, size <= 32_768
    else { throw GPXError.read }
    return try JSONDecoder().decode(Page.self, from: Data(contentsOf: url))
  }

  func contains(_ id: UUID) throws -> Bool {
    guard try hasDirectory(directory) else { return false }
    do { return try readPage(0).id == id } catch CocoaError.fileReadNoSuchFile {
      return false
    } catch CocoaError.fileNoSuchFile { return false }
  }

  func save(
    id: UUID, start: Date, automatic: Bool, assigned: MaintenanceBike?, samples: [Sample],
    since previousCount: Int
  ) throws {
    guard !samples.isEmpty, samples.count <= GPXReader.maxPoints,
      (0...samples.count).contains(previousCount)
    else { throw GPXError.store }
    guard samples.count != previousCount else { return }
    if previousCount == 0 {
      var folder = directory
      if try !hasDirectory(folder) {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      }
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try folder.setResourceValues(values)
    }
    for number in (previousCount / Self.capacity)...((samples.count - 1) / Self.capacity) {
      let lower = number * Self.capacity
      let upper = min(samples.count, lower + Self.capacity)
      // Only the fields compared by MaintenanceStore.credit are necessary.
      let bike =
        number == 0
        ? assigned.map {
          MaintenanceBike(
            id: $0.id, name: $0.name, kilometers: $0.kilometers,
            remainingMeters: $0.remainingMeters)
        } : nil
      let part = Page(
        version: 1, id: id, number: number, start: start, automatic: automatic,
        assigned: bike, samples: Array(samples[lower..<upper]))
      let data = try JSONEncoder().encode(part)
      guard data.count <= 32_768 else { throw GPXError.store }
      #if os(iOS)
        try data.write(
          to: page(number), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
      #else
        try data.write(to: page(number), options: .atomic)
      #endif
    }
  }

  func load() throws -> Draft? {
    try removeDiscarded()
    guard try hasDirectory(directory) else { return nil }
    let parts = try FileManager.default.contentsOfDirectory(
      at: directory,
      includingPropertiesForKeys: nil
    ).filter { $0.pathExtension == "part" }
    guard !parts.isEmpty else { return nil }
    guard parts.count <= (GPXReader.maxPoints + Self.capacity - 1) / Self.capacity else {
      throw GPXError.size
    }
    var samples: [Sample] = []
    var first: Page?
    var automatic = false
    var meters = 0.0
    for number in 0..<parts.count {
      let part = try readPage(number)
      if number == 0 { first = part }
      guard part.version == 1, part.number == number, part.id == first?.id,
        part.start == first?.start, part.assigned?.isValid != false,
        (1...Self.capacity).contains(part.samples.count),
        number == parts.count - 1 || part.samples.count == Self.capacity,
        samples.count + part.samples.count <= GPXReader.maxPoints
      else { throw GPXError.read }
      automatic = part.automatic
      for sample in part.samples {
        guard sample.point.isValid, let time = sample.point.time, time >= part.start else {
          throw GPXError.read
        }
        if !sample.startsSegment {
          guard let previous = samples.last?.point, let lastTime = previous.time, lastTime < time
          else { throw GPXError.read }
          meters += previous.leg(to: sample.point).meters
        }
        samples.append(sample)
      }
    }
    guard let first else { throw GPXError.read }
    return Draft(
      id: first.id, start: first.start, automatic: automatic, assigned: first.assigned,
      samples: samples, meters: meters)
  }

  private func removeDiscarded() throws {
    if try hasDirectory(discarded) { try FileManager.default.removeItem(at: discarded) }
  }

  func remove() throws {
    try removeDiscarded()
    guard try hasDirectory(directory) else { return }
    // A kill during deletion cannot turn a half-deleted draft back into a ride.
    try FileManager.default.moveItem(at: directory, to: discarded)
    try removeDiscarded()
  }
}
