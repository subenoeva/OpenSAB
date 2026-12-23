import Foundation
import zlib

enum BackupError: String, Error, LocalizedError {
  case password = "Passwort falsch oder Sicherung beschädigt."
  case protection = "Sicherung konnte nicht verschlüsselt werden."
  case invalid = "Diese Datei ist keine gültige OpenSAB-iOS-Sicherung der Version 1, 2 oder 3."
  case tooLarge = "Maximal 100 Fahrten und insgesamt 32 MB pro Sicherung."
  case collision =
    "Eine vorhandene Fahrt hat dieselbe Kennung, aber einen anderen Inhalt."
  case orphan = "Es gibt lokale Pläne oder Fortschritte ohne zugehörige Fahrt. Import abgebrochen, damit sie keiner anderen Fahrt zugeordnet werden."
  case unreadable = "Eine Fahrt ist nicht lesbar. Bitte prüfe das Fahrtenbuch."
  case plan = "Ein lokaler Tourplan unterscheidet sich oder ist nicht lesbar. Deaktiviere die Tourpläne, um nur Fahrten zu ergänzen."
  case profiles = "Die Profilnamen oder Kennungen kollidieren, die Profildatei ist nicht lesbar oder es wären mehr als zwölf Profile."
  case garage = "Wartung nur in einer leeren Garage mit deaktivierten Erinnerungen wiederherstellen."
  case changed = "Die lokalen Dateien haben sich geändert. Bitte öffne die Vorschau erneut."
  var errorDescription: String? { rawValue }
}

/// One uncompressed, fixed-name ZIP entry. No extraction to user-supplied paths, no
/// external files, optional fields, decompression or third-party archive parser.
enum BackupZIP {
  static let limit = 32_000_000
  private static let name = Data("OpenSAB.json".utf8)
  private static let prefix = 30 + name.count
  private static let overhead = prefix + 46 + name.count + 22

  static func wrap(_ payload: Data) throws -> Data {
    guard !payload.isEmpty, payload.count + overhead <= limit else { throw BackupError.tooLarge }
    var zip = Data()
    func put<T: FixedWidthInteger>(_ n: T) {
      withUnsafeBytes(of: n.littleEndian) { zip.append(contentsOf: $0) }
    }
    let crc = payload.withUnsafeBytes { bytes in
      UInt32(
        truncatingIfNeeded: crc32(
          0, bytes.bindMemory(to: UInt8.self).baseAddress, UInt32(bytes.count)))
    }
    func fields() {
      put(UInt16(10))  // Version needed for storage
      put(UInt16(0))
      put(UInt16(0))  // flags, method
      put(UInt16(0))
      put(UInt16(33))  // midnight, 1980-01-01
      put(crc)
      put(UInt32(payload.count))
      put(UInt32(payload.count))
      put(UInt16(name.count))
      put(UInt16(0))
    }
    zip.reserveCapacity(payload.count + overhead)
    put(UInt32(0x0403_4b50))
    fields()
    zip.append(name)
    zip.append(payload)
    let offset = zip.count
    put(UInt32(0x0201_4b50))
    put(UInt16(20))
    fields()
    put(UInt16(0))
    put(UInt16(0))
    put(UInt16(0))
    put(UInt32(0))
    put(UInt32(0))
    zip.append(name)
    let directoryLength = zip.count - offset
    put(UInt32(0x0605_4b50))
    put(UInt16(0))
    put(UInt16(0))
    put(UInt16(1))
    put(UInt16(1))
    put(UInt32(directoryLength))
    put(UInt32(offset))
    put(UInt16(0))
    return zip
  }

  static func unwrap(_ zip: Data) throws -> Data {
    guard zip.count <= limit, zip.count > overhead else { throw BackupError.invalid }
    let payload = Data(zip.dropFirst(prefix).prefix(zip.count - overhead))
    // Compare the entire canonical structure including sizes, CRC and file name.
    guard try wrap(payload) == zip else { throw BackupError.invalid }
    return payload
  }
}

/// No link, reminder, recording or ledger identifiers. Never decode a complete
/// MaintenanceBike from the archive, including when its schema grows later on.
struct BackupBike: Codable, Sendable {
  let name: String
  let kilometers: Int
  let tasks: [MaintenanceTask]

  init(_ bike: MaintenanceBike) {
    name = bike.name
    kilometers = bike.kilometers
    tasks = bike.tasks.map { task in
      var task = task
      task.reminderID = nil
      return task
    }
  }

  func localBike() -> MaintenanceBike {
    MaintenanceBike(id: UUID(), name: name, kilometers: kilometers, tasks: tasks)
  }

  static func validate(_ records: [Self]) throws {
    guard (1...100).contains(records.count) else { throw BackupError.invalid }
    for (index, record) in records.enumerated() {
      guard record.name.utf8.count <= 512,
        record.name == record.name.trimmingCharacters(in: .whitespacesAndNewlines),
        record.name.rangeOfCharacter(from: .controlCharacters) == nil,
        !records.prefix(index).contains(where: {
          $0.name.localizedCaseInsensitiveCompare(record.name) == .orderedSame
        }), record.tasks.allSatisfy({ $0.reminderID == nil }), record.localBike().isValid
      else { throw BackupError.invalid }
    }
  }
}

struct LocalBackup: Codable, Sendable {
  struct Ride: Codable, Sendable {
    let id: UUID
    let json: Data
    var plan: TourPlan?
  }
  let version: Int
  let menu: String
  let rides: [Ride]
  var profiles: ClusterProfiles?
  var bikes: [BackupBike]?

  var planCount: Int { rides.count { $0.plan != nil } }

  func mergedProfiles(with saved: ClusterProfiles) throws -> ClusterProfiles {
    guard let profiles else { return saved }
    do { return try saved.addingMissing(profiles) } catch { throw BackupError.profiles }
  }
}

actor BackupStore {
  private let folder: URL
  private let files = FileManager.default
  init(folder: URL = AppData.support.appending(path: "OpenSAB-Rides")) {
    self.folder = folder
  }

  private func boundedRead(_ url: URL, max: Int) throws -> Data {
    var fresh = url
    fresh.removeAllCachedResourceValues()
    let values = try fresh.resourceValues(forKeys: [
      .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey,
    ])
    guard values.isRegularFile == true, values.isSymbolicLink != true else {
      throw BackupError.invalid
    }
    guard let size = values.fileSize, size > 0, size <= max else { throw BackupError.tooLarge }
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    var data = Data()
    data.reserveCapacity(size)
    while let chunk = try handle.read(upToCount: min(64 * 1024, max + 1 - data.count)),
      !chunk.isEmpty
    {
      data.append(chunk)
      guard data.count <= max else { throw BackupError.tooLarge }
    }
    guard !data.isEmpty else { throw BackupError.invalid }
    return data
  }

  private func canonical(_ data: Data) throws -> (json: Data, requiredVersion: Int, route: GPXRoute) {
    guard data.count <= 8_000_000 else { throw BackupError.tooLarge }
    let route = try GPXRoute(JSONDecoder().decode(GPXSource.self, from: data))
    let source = route.source
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
    // Older readers silently discard unknown fields, including intermediate privacy boundaries.
    let encoded = try encoder.encode(source)
    guard encoded.count <= 8_000_000 else { throw BackupError.tooLarge }
    return (encoded, source.markers != nil ? 3 : source.rideBreaks == nil ? 1 : 2, route)
  }

  func create(
    menu: String, includeRides: Bool, includePlans: Bool = false,
    profiles: ClusterProfiles? = nil, bikes: [BackupBike]? = nil, password: String? = nil
  ) throws -> Data {
    var rides: [LocalBackup.Ride] = []
    let profiles = profiles?.entries.isEmpty == true ? nil : profiles
    let bikes = bikes?.isEmpty == true ? nil : bikes
    try profiles?.validate()
    if let bikes { try BackupBike.validate(bikes) }
    var version = profiles != nil || bikes != nil ? 3 : 1
    var size = 0
    if includeRides && files.fileExists(atPath: folder.path) {
      for url in try files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) {
        try Task.checkCancellation()
        guard let id = UUID(uuidString: url.deletingPathExtension().lastPathComponent),
          url.lastPathComponent == id.uuidString + ".json"
        else { continue }
        guard rides.count < 100 else { throw BackupError.tooLarge }
        let sourceVersion = TourPlanStore.SourceVersion(url)
        guard var ride = try? canonical(boundedRead(url, max: 8_000_000)) else {
          throw BackupError.unreadable
        }
        version = max(version, ride.requiredVersion)
        size += ride.json.count
        guard size <= BackupZIP.limit else { throw BackupError.tooLarge }
        var plan: TourPlan?
        if includePlans {
          guard let sourceVersion else { throw BackupError.unreadable }
          ride.route.storedFile = url
          ride.route.storedVersion = sourceVersion
          plan = try TourPlanStore(route: ride.route, file: url).load()
          if plan != nil { version = 3 }
        }
        guard sourceVersion == TourPlanStore.SourceVersion(url) else { throw BackupError.changed }
        rides.append(.init(id: id, json: ride.json, plan: plan))
      }
    }
    let backup = LocalBackup(
      version: version, menu: CockpitLayout(stored: menu).stored, rides: rides,
      profiles: profiles, bikes: bikes)
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.withoutEscapingSlashes]
    let zip = try BackupZIP.wrap(encoder.encode(backup))
    guard let password else { return zip }
    return try BackupProtection.seal(zip, password: password)
  }

  func read(_ url: URL, password: String? = nil) throws -> LocalBackup {
    let accessed = url.startAccessingSecurityScopedResource()
    defer { if accessed { url.stopAccessingSecurityScopedResource() } }
    let file = try boundedRead(url, max: password == nil ? BackupZIP.limit : BackupProtection.maxBytes)
    let data = try password.map { try BackupProtection.open(file, password: $0) } ?? file
    let payload = try BackupZIP.unwrap(data)
    guard let backup = try? JSONDecoder().decode(LocalBackup.self, from: payload),
      (1...3).contains(backup.version), backup.menu.count <= 100,
      CockpitLayout(stored: backup.menu).stored == backup.menu,
      backup.rides.count <= 100, Set(backup.rides.map(\.id)).count == backup.rides.count
    else { throw BackupError.invalid }
    if let profiles = backup.profiles {
      guard !profiles.entries.isEmpty else { throw BackupError.invalid }
      try profiles.validate()
    }
    if let bikes = backup.bikes { try BackupBike.validate(bikes) }
    var requiredVersion = backup.profiles != nil || backup.bikes != nil ? 3 : 1
    let validated = try backup.rides.map { ride in
      let verified = try canonical(ride.json)
      requiredVersion = max(requiredVersion, verified.requiredVersion)
      if let plan = ride.plan {
        guard plan.isValid(on: verified.route) else { throw BackupError.invalid }
        requiredVersion = 3
      }
      return LocalBackup.Ride(id: ride.id, json: verified.json, plan: ride.plan)
    }
    guard backup.version == requiredVersion else { throw BackupError.invalid }
    return LocalBackup(version: requiredVersion, menu: backup.menu, rides: validated,
      profiles: backup.profiles, bikes: backup.bikes)
  }

  struct Preview: Sendable, Equatable {
    var rides = 0
    var plans = 0
  }

  private struct Changes {
    var summary = Preview()
    var sources: [(URL, TourPlanStore.SourceVersion?)] = []
    var writes: [URL] = []
  }

  private func checkOrphans(for url: URL) throws {
    guard !files.fileExists(atPath: url.appendingPathExtension("tourplan").path),
      !TourProgressStore.hasProgress(for: url) else { throw BackupError.orphan }
  }

  /// Inspect the local files twice, first for the preview and then for the
  /// commit. Staging is inside the destination volume so an atomic move keeps
  /// the file identity used by the local plan record.
  private func prepare(_ backup: LocalBackup, plans: Bool, staging: URL?) throws -> Changes {
    var result = Changes()
    for ride in backup.rides {
      try Task.checkCancellation()
      let url = folder.appending(path: ride.id.uuidString + ".json")
      let existing = TourPlanStore.SourceVersion(url)
      result.sources.append((url, existing))
      if files.fileExists(atPath: url.path) {
        guard existing != nil,
          try canonical(boundedRead(url, max: 8_000_000)).json == ride.json
        else { throw BackupError.collision }
      } else {
        try checkOrphans(for: url)
        result.summary.rides += 1
        result.writes.append(url)
        if let staging {
          try ride.json.write(to: staging.appending(path: url.lastPathComponent),
            options: [.atomic, .completeFileProtection])
        }
      }
      guard plans, let plan = ride.plan else { continue }
      let planURL = url.appendingPathExtension("tourplan")
      let source = existing == nil ? staging?.appending(path: url.lastPathComponent) : url
      if let source {
        var route = try GPXRoute(JSONDecoder().decode(GPXSource.self, from: ride.json))
        route.storedFile = source
        route.storedVersion = existing ?? TourPlanStore.SourceVersion(source)
        let store = TourPlanStore(route: route, file: source)
        if files.fileExists(atPath: planURL.path) {
          guard (try? store.load()) == plan else { throw BackupError.plan }
          continue
        }
        if let staging {
          try store.encoded(plan).write(to: staging.appending(path: planURL.lastPathComponent),
            options: [.atomic, .completeFileProtection])
        }
      }
      result.summary.plans += 1
      result.writes.append(planURL)
    }
    return result
  }

  func preview(_ backup: LocalBackup, plans: Bool) throws -> Preview {
    try prepare(backup, plans: plans, staging: nil).summary
  }

  @discardableResult
  func merge(_ backup: LocalBackup, plans: Bool = false, expected: Preview? = nil) throws -> Int {
    guard !backup.rides.isEmpty else { return 0 }
    var location = folder
    try files.createDirectory(at: location, withIntermediateDirectories: true)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try location.setResourceValues(values)
    let staging = folder.appending(path: ".restore-" + UUID().uuidString)
    try files.createDirectory(at: staging, withIntermediateDirectories: false)
    defer { try? files.removeItem(at: staging) }
    let changes = try prepare(backup, plans: plans, staging: staging)
    guard expected == nil || expected == changes.summary else { throw BackupError.changed }
    try Task.checkCancellation()
    try TourPlanStore.fileLock.withLock {
      for (url, version) in changes.sources {
        guard TourPlanStore.SourceVersion(url) == version else { throw BackupError.changed }
        if version == nil { try checkOrphans(for: url) }
      }
      var created: [URL] = []
      do {
        for url in changes.writes {
          try files.moveItem(at: staging.appending(path: url.lastPathComponent), to: url)
          created.append(url)
        }
      } catch {
        for url in created.reversed() { try? files.removeItem(at: url) }
        throw error
      }
    }
    return changes.summary.rides
  }
}
