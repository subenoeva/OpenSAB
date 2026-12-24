import Foundation
import Testing

@testable import OpenSAB

struct BackupTests {
  @Test func canonicalZipAndDamage() throws {
    let payload = Data("123456789".utf8)
    let zip = try BackupZIP.wrap(payload)
    #expect(zip.starts(with: [80, 75, 3, 4]))
    #expect(Array(zip[14..<18]) == [0x26, 0x39, 0xf4, 0xcb])
    #expect(try BackupZIP.unwrap(zip) == payload)
    for offset in zip.indices {
      var broken = zip
      broken[offset] ^= 1
      #expect(throws: BackupError.invalid) { _ = try BackupZIP.unwrap(broken) }
    }
    #expect(throws: BackupError.invalid) { _ = try BackupZIP.unwrap(Data()) }
  }

  @Test func backupOptInMergeAndCollision() async throws {
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let source = root.appending(path: "source")
    let target = root.appending(path: "target")
    try FileManager.default.createDirectory(at: source, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: root) }
    let id = UUID()
    let filename = id.uuidString + ".json"
    let store = BackupStore(folder: source)
    let other = BackupStore(folder: target)
    let archive = root.appending(path: "export.zip")
    let original = GPXRoute.example.source
    let encoded = try JSONEncoder().encode(original)
    try encoded.write(to: source.appending(path: filename))
    try Data("private".utf8).write(to: source.appending(path: "other.json"))
    let menu = CockpitLayout(stored: "-music,volume").stored
    try await store.create(menu: menu, includeRides: false).write(to: archive)
    let settings = try await other.read(archive)
    #expect(settings.menu == menu && settings.rides.isEmpty)
    #expect(try await other.merge(settings) == 0)
    #expect(!FileManager.default.fileExists(atPath: target.path))
    try await store.create(menu: menu, includeRides: true).write(to: archive)
    let candidate = try await other.read(archive)
    #expect(candidate.rides.count == 1)
    #expect(try await other.merge(candidate) == 1)
    #expect(try await other.merge(candidate) == 0)
    let result = target.appending(path: filename)
    let restored = try JSONDecoder().decode(GPXSource.self, from: Data(contentsOf: result))
    #expect(restored.segments == original.segments)
    let conflict = GPXSource(name: "Anderer Name", segments: original.segments)
    let existing = try JSONEncoder().encode(conflict)
    try existing.write(to: result)
    await #expect(throws: BackupError.collision) { _ = try await other.merge(candidate) }
    #expect(try Data(contentsOf: result) == existing)
  }

  @Test func invalidManifest() async throws {
    let path = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: path) }
    let store = BackupStore(folder: path.deletingLastPathComponent())
    let menu = CockpitLayout().stored
    let ride = LocalBackup.Ride(id: UUID(), json: Data())
    for invalid in [
      LocalBackup(version: 2, menu: menu, rides: []),
      LocalBackup(version: 1, menu: "../../", rides: []),
      LocalBackup(version: 1, menu: menu, rides: [ride, ride]),
      LocalBackup(version: 1, menu: menu, rides: [ride]),
    ] {
      try BackupZIP.wrap(JSONEncoder().encode(invalid)).write(to: path)
      await #expect(throws: (any Error).self) { _ = try await store.read(path) }
    }
  }
}

extension BackupTests {
  @Test func restoredPlansBindToNewFilesAndRespectExistingDrafts() async throws {
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let source = root.appending(path: "source")
    let target = root.appending(path: "target")
    let archive = root.appending(path: "export.zip")
    let rides = RideStore(folder: source)
    let id = try await rides.saveRecording(GPXRoute.example.source)
    let route = try await rides.storedRoute(id)
    let plan = TourPlan(reversed: true, breaks: [
      .init(name: "Westufer", meters: route.length / 2, minutes: 30)
    ])
    try TourPlanStore(route: route, file: try #require(route.storedFile)).save(plan)
    let store = BackupStore(folder: source)
    try await store.create(menu: "", includeRides: true, includePlans: true).write(to: archive)
    let other = BackupStore(folder: target)
    let candidate = try await other.read(archive)
    #expect(candidate.planCount == 1 && candidate.version == 3)
    let pending = try await other.preview(candidate, plans: true)
    #expect(pending.rides == 1 && pending.plans == 1)
    #expect(!FileManager.default.fileExists(atPath: target.path))
    try FileManager.default.createDirectory(at: target, withIntermediateDirectories: false)
    for suffix in ["progress-out-gps", "tourplan"] {
      let orphan = target.appending(path: id.uuidString + ".json." + suffix)
      try Data([1]).write(to: orphan)
      await #expect(throws: BackupError.orphan) { try await other.merge(candidate) }
      #expect(try Data(contentsOf: orphan) == Data([1]))
      try FileManager.default.removeItem(at: orphan)
    }
    #expect(try await other.merge(candidate, plans: true, expected: pending) == 1)
    let restored = try await RideStore(folder: target).storedRoute(id)
    let destination = TourPlanStore(route: restored, file: try #require(restored.storedFile))
    #expect(try destination.load() == plan)
    #expect(try await other.preview(candidate, plans: true) == BackupStore.Preview())
    #expect(try await other.merge(candidate, plans: true) == 0)
    await #expect(throws: BackupError.changed) {
      try await other.merge(candidate, plans: true, expected: pending)
    }
    try destination.delete()
    let onlyPlan = try await other.preview(candidate, plans: true)
    #expect(onlyPlan.rides == 0 && onlyPlan.plans == 1)
    try await other.merge(candidate, plans: true)
    #expect(try destination.load() == plan)
    var local = plan
    local.breaks[0].minutes = 16
    try destination.save(local)
    await #expect(throws: BackupError.plan) { try await other.merge(candidate, plans: true) }
    #expect(try await other.merge(candidate, plans: false) == 0)
    #expect(try destination.load() == local)
  }

  @Test func versionsProtectOptionalMarkersAndPlans() async throws {
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let url = root.appending(path: "routes.zip")
    let store = BackupStore(folder: root)
    var source = GPXRoute.example.source
    source.markers = [.init(leg: 0, fraction: 0.5, turn: nil, label: "Hafen")]
    _ = try await RideStore(folder: root).saveRecording(source)
    try await store.create(menu: "", includeRides: true).write(to: url)
    let backup = try await store.read(url)
    #expect(backup.version == 3)
    let first = try #require(backup.rides.first)
    #expect(try JSONDecoder().decode(GPXSource.self, from: first.json).markers == source.markers)
    var damaged = first
    damaged.plan = TourPlan(speed: 999)
    for invalid in [
      LocalBackup(version: 1, menu: backup.menu, rides: backup.rides),
      LocalBackup(version: 3, menu: backup.menu, rides: [damaged]),
    ] {
      try BackupZIP.wrap(JSONEncoder().encode(invalid)).write(to: url)
      await #expect(throws: BackupError.invalid) { _ = try await store.read(url) }
    }
  }

  @Test func profileRestoreOnlyAddsMissingAndPreservesSavedChoices() async throws {
    let url = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: url) }
    let store = BackupStore()
    var included = ClusterProfiles()
    try included.add("Reise", layout: ClusterLayout(stored: "navigation"))
    try await store.create(menu: "", includeRides: false, profiles: included).write(to: url)
    let backup = try await store.read(url)
    #expect(backup.version == 3 && backup.rides.isEmpty)
    var local = ClusterProfiles()
    try local.add("Stadt", layout: ClusterLayout())
    let merged = try backup.mergedProfiles(with: local)
    #expect(merged.entries.map(\.name) == ["Stadt", "Reise"])
    #expect(try backup.mergedProfiles(with: merged) == merged)
    try local.add("reise", layout: ClusterLayout())
    #expect(throws: BackupError.profiles) { try backup.mergedProfiles(with: local) }
    try included.edit(try #require(included.entries.first?.id), name: "Tour")
    #expect(throws: BackupError.profiles) { try backup.mergedProfiles(with: included) }
  }

  @MainActor @Test func maintenanceRestoreUsesFreshIdentityAndEmptyGarageOnly() async throws {
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: root) }
    let garage = MaintenanceStore(file: root.appending(path: "bikes.json"))
    let ride = UUID()
    let reminder = UUID()
    let bike = MaintenanceBike(id: UUID(), name: "Test", kilometers: 800, tasks: [
      .init(kind: .oil, dueKM: 2_000, reminderID: reminder)
    ], remainingMeters: 400, creditedRides: [ride])
    let store = BackupStore()
    let archive = root.appending(path: "backup.zip")
    let bytes = try await store.create(menu: "", includeRides: false, bikes: [BackupBike(bike)])
    try bytes.write(to: archive)
    let text = String(decoding: bytes, as: UTF8.self)
    for id in [ride, reminder, bike.id] { #expect(!text.contains(id.uuidString)) }
    let backup = try await store.read(archive)
    let records = try #require(backup.bikes)
    #expect(throws: BackupError.invalid) { try garage.restoreEmptyGarage(records + records) }
    try garage.restoreEmptyGarage(records)
    let restored = try #require(garage.bikes.first)
    #expect(restored.id != bike.id && restored.kilometers == 800 && restored.creditedRides == nil)
    #expect(restored.tasks.first?.dueKM == 2_000 && restored.tasks.first?.reminderID == nil)
    #expect(throws: BackupError.garage) { try garage.restoreEmptyGarage(records) }
    #expect(garage.bikes == [restored])
  }
}
