import CryptoKit
import Foundation

/// One small bookmark per local file, direction and mode. Never store a user's
/// actual GPS fix, time, track name or road directions in a bookmark.
struct TourProgressStore: Sendable {
  private struct Mark: Codable {
    let geometry: Data
    let index: Int
    let meters: Double
  }

  private let file: URL
  private let geometry: Data
  private let source: TourPlanStore.SourceVersion?
  private let backed: Bool

  init(route: GPXRoute, file: URL) {
    self.file = file
    backed = route.storedFile == file
    source = route.storedVersion
    geometry = Self.fingerprint(route)
  }

  fileprivate static func fingerprint(
    _ route: GPXRoute, version: TourPlanStore.SourceVersion? = nil
  ) -> Data {
    // A replacement may reuse the same local filename. Verify every segment
    // and waypoint before accepting a bookmark, independently of the title.
    var bytes = Data()
    bytes.reserveCapacity(route.legs.count * 16)
    func append(_ value: UInt64) {
      withUnsafeBytes(of: value.littleEndian) { bytes.append(contentsOf: $0) }
    }
    // A plan belongs to one import. Even identical geometry must not revive
    // a plan if replacement was interrupted before the old file was removed.
    if let version {
      append(version.number)
      append(version.modified.timeIntervalSinceReferenceDate.bitPattern)
    }
    for segment in route.source.segments {
      append(UInt64(segment.count))
      for point in segment {
        append(point.lat.bitPattern)
        append(point.lon.bitPattern)
      }
    }
    return Data(SHA256.hash(data: bytes))
  }

  private static func url(for file: URL, reversed: Bool, live: Bool) -> URL {
    file.appendingPathExtension(
      "progress-\(reversed ? "back" : "out")-\(live ? "gps" : "practice")")
  }

  private static func locations(for file: URL) -> [URL] {
    [false, true].flatMap { reversed in
      [false, true].map { live in url(for: file, reversed: reversed, live: live) }
    }
  }

  var hasProgress: Bool { Self.hasProgress(for: file) }

  static func hasProgress(for file: URL) -> Bool {
    locations(for: file).contains { FileManager.default.fileExists(atPath: $0.path) }
  }

  private func withCurrentSource<T>(_ work: () throws -> T) throws -> T {
    guard backed else { return try work() }
    return try TourPlanStore.fileLock.withLock {
      guard let source, source == TourPlanStore.SourceVersion(file) else { throw GPXError.read }
      return try work()
    }
  }

  func removeAll() throws { try withCurrentSource { try Self.removeAll(for: file) } }

  static func removeAll(for file: URL) throws {
    for location in locations(for: file) { try remove(location) }
  }

  fileprivate static func remove(_ url: URL) throws {
    do {
      // Only remove an ordinary file. Never recursively delete a directory.
      let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
      guard values.isRegularFile == true, values.isSymbolicLink != true else {
        throw GPXError.delete
      }
      try FileManager.default.removeItem(at: url)
    } catch CocoaError.fileReadNoSuchFile {
    } catch CocoaError.fileNoSuchFile {}
  }

  func load(reversed: Bool, live: Bool, matcher: TrackMatcher) throws -> TrackMatch? {
    try withCurrentSource {
      let url = Self.url(for: file, reversed: reversed, live: live)
      do {
        let values = try url.resourceValues(forKeys: [
          .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey,
        ])
        guard values.isRegularFile == true, values.isSymbolicLink != true,
          let size = values.fileSize, size <= 1024
        else { throw GPXError.read }
        let mark = try JSONDecoder().decode(Mark.self, from: Data(contentsOf: url))
        guard mark.geometry == geometry else { return nil }
        guard let match = matcher.restored(at: mark.meters, index: mark.index) else {
          throw GPXError.read
        }
        return match
      } catch CocoaError.fileReadNoSuchFile {
        return nil
      } catch CocoaError.fileNoSuchFile {
        return nil
      }
    }
  }

  func save(_ match: TrackMatch?, reversed: Bool, live: Bool) throws {
    try withCurrentSource {
      let url = Self.url(for: file, reversed: reversed, live: live)
      guard let match else { return try Self.remove(url) }
      var folder = url.deletingLastPathComponent()
      try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try folder.setResourceValues(values)
      let mark = Mark(geometry: geometry, index: match.index, meters: match.meters)
      let data = try JSONEncoder().encode(mark)
      #if os(iOS)
        // The rider may explicitly keep guidance running while the phone is locked.
        try data.write(
          to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
      #else
        try data.write(to: url, options: .atomic)
      #endif
    }
  }
}

/// One optional, private plan per local route. A ZIP can carry its validated
/// contents by explicit opt-in, never its original file identity or GPS progress.
struct TourPlanStore: Sendable {
  struct SourceVersion: Sendable, Equatable {
    let number: UInt64
    let modified: Date

    init?(_ file: URL) {
      guard let info = try? FileManager.default.attributesOfItem(atPath: file.path),
        info[.type] as? FileAttributeType == .typeRegular,
        let number = info[.systemFileNumber] as? NSNumber,
        let modified = info[.modificationDate] as? Date
      else { return nil }
      self.number = number.uint64Value
      self.modified = modified
    }
  }

  private struct Record: Codable {
    let version: Int
    let geometry: Data
    let plan: TourPlan
  }

  // GPXStore actors may point at the same file. Serialize the version check
  // and plan writes with replacement/deletion, without locking GPX parsing.
  static let fileLock = NSLock()
  private static let limit = 32_768
  private let route: GPXRoute
  private let file: URL
  private let geometry: Data
  private let version: SourceVersion?
  private var location: URL { file.appendingPathExtension("tourplan") }

  init(route: GPXRoute, file: URL) {
    self.route = route
    self.file = file
    version = route.storedFile == file ? route.storedVersion : nil
    geometry = TourProgressStore.fingerprint(route, version: version)
  }

  private var isCurrent: Bool {
    version != nil && version == SourceVersion(file)
  }

  private func existingSize() throws -> Int? {
    do {
      let info = try location.resourceValues(forKeys: [
        .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey,
      ])
      guard info.isRegularFile == true, info.isSymbolicLink != true, let size = info.fileSize
      else { throw GPXError.read }
      return size
    } catch CocoaError.fileReadNoSuchFile { return nil }
    catch CocoaError.fileNoSuchFile { return nil }
  }

  func load() throws -> TourPlan? {
    try Self.fileLock.withLock {
      guard isCurrent, let size = try existingSize() else { return nil }
      guard (1...Self.limit).contains(size) else { throw GPXError.read }
      let handle = try FileHandle(forReadingFrom: location)
      defer { try? handle.close() }
      guard let data = try handle.read(upToCount: Self.limit + 1), data.count == size,
        let record = try? JSONDecoder().decode(Record.self, from: data), record.version == 1
      else { throw GPXError.read }
      guard record.geometry == geometry else { return nil }
      guard record.plan.isValid(on: route) else { throw GPXError.read }
      return record.plan
    }
  }

  /// Called before an ordinary save or for a staged, local restore. Bind the
  /// plan to the destination file version even when route geometry is identical.
  func encoded(_ plan: TourPlan) throws -> Data {
    guard isCurrent, plan.isValid(on: route) else { throw GPXError.store }
    let data = try JSONEncoder().encode(Record(version: 1, geometry: geometry, plan: plan))
    guard data.count <= Self.limit else { throw GPXError.store }
    return data
  }

  func save(_ plan: TourPlan) throws {
    let data = try encoded(plan)
    try Self.fileLock.withLock {
      guard isCurrent else { throw GPXError.store }
      _ = try existingSize()
      try data.write(to: location, options: [.atomic, .completeFileProtection])
    }
  }

  func delete() throws {
    try Self.fileLock.withLock {
      guard isCurrent else { throw GPXError.delete }
      try Self.remove(for: file)
    }
  }

  static func remove(for file: URL) throws {
    try TourProgressStore.remove(file.appendingPathExtension("tourplan"))
  }
}
