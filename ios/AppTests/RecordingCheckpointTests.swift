import Foundation
import Testing

@testable import OpenSAB

@MainActor struct RecordingCheckpointTests {
  @MainActor private final class GPS: RecordingGPS {
    var date = Date(timeIntervalSince1970: 1_800_000_000)
    var permission = RecordingPermission.allowed
    var handler: ((RecordingEvent) -> Void)?
    var starts = 0
    var requests = 0
    func start() { starts += 1 }
    func stop() {}
    func request() { requests += 1 }
    func point(_ lat: Double) {
      date.addTimeInterval(2)
      handler?(.point(.init(lat: lat, lon: 9, elevation: 22, time: date), accuracy: 3))
    }
  }

  @MainActor private final class Fixture {
    let gps = GPS()
    let suite = UUID().uuidString
    let preferences: UserDefaults
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let folder: URL
    let store: RideStore
    let maintenance: MaintenanceStore
    var parts: URL { folder.appending(path: ".recording") }

    init() {
      preferences = UserDefaults(suiteName: suite)!
      folder = root.appending(path: "rides")
      store = RideStore(folder: folder)
      maintenance = MaintenanceStore(file: root.appending(path: "maintenance.json"))
    }

    func launch() -> RecordingModel {
      let model = RecordingModel(
        gps: gps, preferences: preferences, store: store,
        maintenance: maintenance, now: { [gps] in gps.date })
      model.foregroundChanged(true)
      return model
    }

    func cleanup() {
      preferences.removePersistentDomain(forName: suite)
      try? FileManager.default.removeItem(at: root)
    }

    func wait(_ condition: () -> Bool) async throws {
      let deadline = ContinuousClock.now.advanced(by: .seconds(5))
      while !condition() && ContinuousClock.now < deadline {
        try await Task.sleep(for: .milliseconds(5))
      }
      try #require(condition())
    }

    func interrupted() {
      let model = launch()
      withExtendedLifetime(model) {
        model.start()
        gps.point(49)
        gps.point(49.0005)
      }
    }
  }

  @Test func restoredAutomaticRideNeedsManualResumeAndNeverBridgesGap() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    let bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 55)
    try f.maintenance.save(bike)
    var first: RecordingModel? = f.launch()
    first?.assign(bike.id)
    first?.setAutomatic(true)
    first?.connectionChanged(true)
    f.gps.point(49)
    f.gps.point(49.0005)
    f.gps.point(49.001)
    first?.foregroundChanged(false)
    first = nil
    #expect(try await f.store.list().isEmpty)
    #expect(f.gps.starts == 1)
    let model = f.launch()
    model.connectionChanged(true)
    try await f.wait { model.phase == .paused }
    #expect(model.restored && model.count == 3 && model.automaticRide)
    #expect(model.assigned?.id == bike.id)
    #expect((110...112).contains(model.meters))
    model.connectionChanged(false)
    model.connectionChanged(true)
    #expect(f.gps.starts == 1 && f.gps.requests == 0)
    model.resume()
    #expect(f.gps.starts == 2 && !model.restored)
    f.gps.point(51)
    f.gps.point(51.0005)
    model.finish()
    try await f.wait { !model.active }
    let id = try #require(model.savedID)
    let saved = try await f.store.load(id)
    #expect(saved.route.source.segments.count == 2)
    #expect((166...168).contains(saved.route.length))
    #expect(f.maintenance.bikes.first?.creditedRides == [id])
    #expect(!f.store.checkpoint.needsRecovery)
  }

  @Test func discardAfterTerminationNeedsNoLocationOrCredit() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    f.interrupted()
    f.gps.permission = .denied
    let model = f.launch()
    try await f.wait { model.restored }
    #expect(model.count == 2)
    model.discard()
    #expect(!model.active && !f.store.checkpoint.needsRecovery)
    #expect(try await f.store.list().isEmpty)
    #expect(f.gps.requests == 0 && f.gps.starts == 1)
    #expect(f.launch().phase == .idle)
  }

  @Test(arguments: [true, false])
  func terminationAfterSavingDeduplicatesRideAndMaintenance(alreadyCredited: Bool) async throws {
    let f = Fixture()
    defer { f.cleanup() }
    let bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 500)
    try f.maintenance.save(bike)
    var first: RecordingModel? = f.launch()
    first?.assign(bike.id)
    first?.start()
    f.gps.point(49)
    f.gps.point(49.0005)
    #expect(first?.count == 2)
    first = nil
    let draft = try #require(try f.store.checkpoint.load())
    let source = GPXSource(
      name: "Gespeichert", segments: RecordingCheckpoint.Sample.segments(draft.samples))
    let receipt = try await f.store.saveRecording(source, id: draft.id)
    do {
      try await f.store.delete(receipt)
      Issue.record("Offene Speicherung darf nicht wieder als Entwurf auftauchen")
    } catch { #expect(error as? GPXError == .delete) }
    if alreadyCredited {
      try f.maintenance.credit(ride: receipt, meters: draft.meters, assigned: bike)
    }
    let model = f.launch()
    try await f.wait { !model.active }
    #expect(model.savedID == receipt && model.count == 0)
    #expect(!f.store.checkpoint.needsRecovery)
    #expect(try await f.store.list().map(\.id) == [receipt])
    #expect(f.maintenance.bikes.first?.creditedRides == [receipt])
    #expect((55...56).contains(f.maintenance.bikes.first?.remainingMeters ?? 0))
    #expect(f.gps.starts == 1)
    try await f.store.delete(receipt)
    #expect(try await f.store.list().isEmpty)
  }

  @Test func singlePointRequiresExplicitDiscardOrNewSegment() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    var first: RecordingModel? = f.launch()
    first?.start()
    f.gps.point(49)
    #expect(first?.count == 1)
    first = nil
    let model = f.launch()
    try await f.wait { model.restored }
    model.finish()
    #expect(model.restored && model.count == 1 && f.store.checkpoint.needsRecovery)
    model.resume()
    f.gps.point(50)
    f.gps.point(50.0005)
    model.finish()
    try await f.wait { !model.active }
    let id = try #require(model.savedID)
    let route = try await f.store.load(id).route
    #expect((55...56).contains(route.length))
    #expect(route.legs.first?.from.lat == 50)
  }

  @Test func verifiedConnectionDuringCleanupOfEmptyDraftStartsOptedInRecorder() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    try FileManager.default.createDirectory(at: f.parts, withIntermediateDirectories: true)
    f.preferences.set(true, forKey: RecordingModel.preference)
    let model = f.launch()
    #expect(model.phase == .recovering)
    model.connectionChanged(true)
    try await f.wait { model.phase == .recording }
    #expect(model.count == 0 && f.gps.starts == 1 && model.automaticRide)
    model.discard()
  }

  @Test func corruptedCheckpointBlocksAutomaticOverwriteButCanBeDiscarded() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    f.interrupted()
    f.preferences.set(true, forKey: RecordingModel.preference)
    let file = f.parts.appending(path: "0.part")
    let info = try f.parts.resourceValues(forKeys: [.isExcludedFromBackupKey])
    #expect(info.isExcludedFromBackup == true)
    #if os(iOS) && !targetEnvironment(simulator)
      let protection =
        try FileManager.default.attributesOfItem(atPath: file.path)[.protectionKey]
        as? FileProtectionType
      #expect(protection == .completeUntilFirstUserAuthentication)
    #endif
    let bad = Data(repeating: 65, count: 40_000)
    try bad.write(to: file)
    let model = f.launch()
    model.connectionChanged(true)
    try await f.wait { model.phase == .recoveryFailed }
    model.start()
    model.finish()
    #expect(f.gps.starts == 1 && f.gps.requests == 0)
    #expect(try Data(contentsOf: file) == bad)
    model.discard()
    #expect(!model.active && !f.store.checkpoint.needsRecovery)
    #expect(try await f.store.list().isEmpty)
  }

  @Test func unrelatedRideWithSameIdentifierIsNeverReplacedOrCredited() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    f.interrupted()
    let draft = try #require(try f.store.checkpoint.load())
    let other = GPXSource(
      name: "Andere Fahrt",
      segments: [
        [
          GPXPoint(lat: 50, lon: 9), GPXPoint(lat: 50.1, lon: 9),
        ]
      ])
    _ = try await f.store.saveRecording(other, id: draft.id)
    let model = f.launch()
    try await f.wait { model.phase == .recoveryFailed }
    model.discard()
    #expect(try await f.store.load(draft.id).route.name == "Andere Fahrt")
    let source = GPXSource(
      name: "Neue Fahrt", segments: RecordingCheckpoint.Sample.segments(draft.samples))
    do {
      _ = try await f.store.saveRecording(source, id: draft.id)
      Issue.record("Bestehende Fahrt überschrieben")
    } catch {
      #expect(error as? GPXError == .store)
    }
  }

  @Test func longRideOnlyRewritesOpenPageAndMissingPageFailsClosed() throws {
    let f = Fixture()
    defer { f.cleanup() }
    let id = UUID()
    let start = f.gps.date
    let capacity = RecordingCheckpoint.capacity
    var samples: [RecordingCheckpoint.Sample] = []
    for i in 0..<(capacity * 3 + 1) {
      samples.append(
        .init(
          point: .init(
            lat: 49 + Double(i) / 10_000, lon: 9,
            time: start.addingTimeInterval(Double(i))), startsSegment: i == 0 || i == capacity + 2))
    }
    try f.store.checkpoint.save(
      id: id, start: start, automatic: true, assigned: nil,
      samples: Array(samples.prefix(capacity)), since: 0)
    let page = f.parts.appending(path: "0.part")
    let stamp = Date(timeIntervalSince1970: 1_500_000_000)
    try FileManager.default.setAttributes([.modificationDate: stamp], ofItemAtPath: page.path)
    try f.store.checkpoint.save(
      id: id, start: start, automatic: false, assigned: nil,
      samples: samples, since: capacity)
    #expect(
      try page.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        == stamp)
    let draft = try #require(try f.store.checkpoint.load())
    #expect(draft.samples.count == samples.count && !draft.automatic)
    #expect(RecordingCheckpoint.Sample.segments(draft.samples).count == 2)
    try FileManager.default.removeItem(at: f.parts.appending(path: "1.part"))
    #expect(throws: (any Error).self) { try f.store.checkpoint.load() }
  }
}
