import Foundation
import Testing

@testable import OpenSAB

@MainActor struct RecordingTests {
  @MainActor private final class GPS: RecordingGPS {
    var date = Date(timeIntervalSince1970: 1_800_000_000)
    var permission = RecordingPermission.allowed
    var handler: ((RecordingEvent) -> Void)?
    var requests = 0
    var starts = 0
    var stops = 0

    func request() { requests += 1 }
    func start() { starts += 1 }
    func stop() { stops += 1 }

    func point(_ lat: Double, age: Double = 0, accuracy: Double = 4, after: Double = 2) {
      date.addTimeInterval(after)
      handler?(
        .point(
          GPXPoint(lat: lat, lon: 9, elevation: 22, time: date.addingTimeInterval(-age)),
          accuracy: accuracy))
    }

    func ride() {
      point(49)
      point(49.0005)
    }
  }

  @MainActor private final class Fixture {
    let gps = GPS()
    let suite = UUID().uuidString
    let preferences: UserDefaults
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let maintenanceFile = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let store: RideStore
    let model: RecordingModel

    init(grace: TimeInterval = 30, staleAfter: Duration = .seconds(15), automatic: Bool = false) {
      preferences = UserDefaults(suiteName: suite)!
      if automatic { preferences.set(true, forKey: RecordingModel.preference) }
      store = RideStore(folder: folder)
      model = RecordingModel(
        gps: gps, preferences: preferences, store: store,
        maintenance: MaintenanceStore(file: maintenanceFile),
        now: { [gps] in gps.date }, grace: grace, staleAfter: staleAfter)
      model.foregroundChanged(true)
    }

    func cleanup() {
      model.discard()
      preferences.removePersistentDomain(forName: suite)
      try? FileManager.default.removeItem(at: folder)
      try? FileManager.default.removeItem(at: maintenanceFile)
    }

    func wait(_ condition: () -> Bool) async throws {
      let end = ContinuousClock.now.advanced(by: .seconds(3))
      while !condition(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
      try #require(condition())
    }
  }

  @Test func noPermissionRequestsOnLaunchAndCancelledIntentIsForgotten() {
    let f = Fixture()
    defer { f.cleanup() }
    f.gps.permission = .unknown
    f.model.connectionChanged(true)
    f.model.foregroundChanged(true)
    #expect(!f.model.active && !f.model.automatic)
    #expect(f.gps.requests == 0 && f.gps.starts == 0)
    f.model.start()
    #expect(f.gps.requests == 1 && f.model.pending)
    f.model.cancelRequest()
    f.gps.permission = .allowed
    f.gps.handler?(.permissionChanged)
    #expect(!f.model.active && !f.model.pending)
    #expect(f.gps.starts == 0)
  }

  @Test func deniedOrReducedPermissionNeverStarts() {
    let f = Fixture()
    defer { f.cleanup() }
    f.gps.permission = .denied
    f.model.start()
    #expect(f.model.message != nil)
    f.gps.permission = .imprecise
    f.model.setAutomatic(true)
    #expect(!f.model.automatic && !f.model.pending)
    #expect(f.gps.requests == 0 && f.gps.starts == 0)
  }

  @Test func automaticAuthorizationOptInAndRevocation() {
    let f = Fixture()
    defer { f.cleanup() }
    f.gps.permission = .unknown
    f.model.setAutomatic(true)
    #expect(f.gps.requests == 1 && !f.model.automatic)
    f.gps.permission = .allowed
    f.gps.handler?(.permissionChanged)
    #expect(f.preferences.bool(forKey: RecordingModel.preference))
    #expect(!f.model.active)
    f.model.connectionChanged(true)
    f.model.connectionChanged(true)
    #expect(f.gps.starts == 1 && f.model.automaticRide)
    f.gps.permission = .denied
    f.gps.handler?(.permissionChanged)
    #expect(f.gps.stops == 1 && f.model.phase == .paused)
    #expect(!f.preferences.bool(forKey: RecordingModel.preference))
  }

  @Test func manualRideSkipsPausesPersistsAndDeletes() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    f.model.start()
    f.gps.ride()
    f.model.connectionChanged(true)
    f.model.connectionChanged(false)
    #expect(f.model.phase == .recording)
    f.model.pause()
    f.gps.point(49.0006)
    #expect(f.model.count == 2 && f.gps.stops == 1)
    f.model.resume()
    f.gps.point(49.0007, age: 3)
    f.gps.point(50)
    f.gps.point(50.0005)
    #expect(f.model.count == 4)
    f.model.finish()
    f.model.finish()
    try await f.wait { !f.model.active }
    let id = try #require(f.model.savedID)
    let entries = try await f.store.list()
    #expect(entries.map(\.id) == [id])
    let route = try await f.store.load(id).route
    #expect(route.name.hasPrefix("GPS · Manuell"))
    #expect(route.source.segments.count == 2)
    #expect((110...112).contains(route.length))
    #expect(route.legs.first?.from.elevation == 22)
    #expect(route.legs.first?.from.time != nil)
    try await f.store.delete(id)
    #expect(try await f.store.list().isEmpty)
  }

  @Test func badFixesAndIdleTimer() async throws {
    let f = Fixture(staleAfter: .milliseconds(25))
    defer { f.cleanup() }
    f.model.start()
    f.gps.point(49, accuracy: 80)
    f.gps.point(49, age: -10)
    f.gps.point(.nan)
    #expect(f.model.count == 0)
    f.gps.point(49)
    f.gps.point(49.000001)
    f.gps.point(49.0005, age: 5)
    f.gps.point(50)
    #expect(f.model.count == 1 && f.model.accuracy == 4)
    try await f.wait { f.model.accuracy == nil }
    #expect(f.model.status == "Warte auf GPS")
    f.gps.date.addTimeInterval(45)
    f.gps.point(49.1, age: 16)
    #expect(f.model.count == 1)
    f.gps.point(49.0005)
    #expect(f.model.meters == 0)
    f.gps.handler?(.unavailable)
    #expect(f.model.accuracy == nil)
    f.gps.handler?(.failed)
    #expect(f.model.phase == .paused && f.gps.stops == 1)
    f.model.finish()
    #expect(f.model.phase == .idle && f.model.savedID == nil)
    #expect(try await f.store.list().isEmpty)
  }

  @Test func continuousFixesAtTrafficLightPreserveNextTenMetersWithoutSavingJitter() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    f.model.start()
    f.gps.point(49)
    for _ in 0..<8 { f.gps.point(49.00001, after: 5) }
    #expect(f.model.count == 1 && f.model.meters == 0)
    f.gps.point(49.00009, after: 5)
    #expect((9.9...10.1).contains(f.model.meters))
    f.model.finish()
    try await f.wait { !f.model.active }
    let id = try #require(f.model.savedID)
    let route = try await f.store.load(id).route
    #expect(route.source.segments.count == 1)
    #expect(route.source.segments.first?.map(\.lat) == [49, 49.00009])
  }

  @Test func idleFixesRejectOutOfOrderAndImpossibleMovement() {
    let f = Fixture()
    defer { f.cleanup() }
    f.model.start()
    f.gps.point(49)
    for _ in 0..<8 { f.gps.point(49.00001, after: 5) }
    f.gps.point(49.00009, age: 3)
    f.gps.point(49.005)
    #expect(f.model.count == 1 && f.model.meters == 0)
    f.gps.point(49.00009)
    #expect((9.9...10.1).contains(f.model.meters))
  }

  @Test func invalidFixesCannotBridgeARealSignalGap() {
    let f = Fixture()
    defer { f.cleanup() }
    f.model.start()
    f.gps.point(49)
    for _ in 0..<8 { f.gps.point(49.00001, accuracy: 80, after: 5) }
    f.gps.point(49.00009)
    #expect(f.model.count == 2 && f.model.meters == 0)
    f.gps.point(49.00018)
    #expect((9.9...10.1).contains(f.model.meters))
  }

  @Test func reconnectMakesSeparateSegmentsAndTimeoutSaves() async throws {
    let f = Fixture(grace: 0.1, automatic: true)
    defer { f.cleanup() }
    f.model.connectionChanged(true)
    f.gps.ride()
    f.model.connectionChanged(false)
    #expect(f.model.phase == .reconnecting && f.gps.stops == 1)
    f.model.connectionChanged(true)
    f.gps.point(50)
    f.gps.point(50.0005)
    #expect(f.model.phase == .recording && f.gps.starts == 2)
    f.model.connectionChanged(false)
    try await f.wait { !f.model.active }
    let id = try #require(f.model.savedID)
    let route = try await f.store.load(id).route
    #expect(route.name.hasPrefix("GPS · Automatik"))
    #expect(route.source.segments.count == 2)
    #expect((110...112).contains(route.length))
    #expect(f.model.automatic)
  }

  @Test func reactivationAfterSuspendedDeadlineStartsFresh() async throws {
    let f = Fixture(automatic: true)
    defer { f.cleanup() }
    f.model.foregroundChanged(false)
    f.model.connectionChanged(true)
    #expect(!f.model.active && f.gps.starts == 0)
    f.model.foregroundChanged(true)
    f.gps.ride()
    f.model.foregroundChanged(false)
    f.model.connectionChanged(false)
    f.gps.date.addTimeInterval(35)
    f.model.connectionChanged(true)
    try await f.wait { f.model.savedID != nil }
    #expect(f.gps.starts == 1)
    f.model.foregroundChanged(true)
    #expect(f.gps.starts == 2 && f.model.count == 0 && f.model.automaticRide)
  }

  @Test func manualPauseAndOptOutAreRespectedAfterReconnect() async throws {
    let f = Fixture(automatic: true)
    defer { f.cleanup() }
    f.model.connectionChanged(true)
    f.gps.ride()
    f.model.pause()
    f.model.connectionChanged(false)
    f.model.connectionChanged(true)
    #expect(f.model.phase == .paused && f.gps.starts == 1)
    f.model.resume()
    f.model.setAutomatic(false)
    #expect(f.model.phase == .paused && f.gps.stops == 2)
    f.model.discard()
    f.model.connectionChanged(false)
    f.model.connectionChanged(true)
    #expect(!f.model.active && f.model.count == 0 && f.model.meters == 0)
    #expect(try await f.store.list().isEmpty)
  }

  @Test func failedSaveKeepsDraftAndRetrySucceeds() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    try Data().write(to: f.folder)
    let bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 55)
    try f.model.maintenance.save(bike)
    f.model.assign(bike.id)
    f.model.start()
    f.gps.ride()
    f.model.finish()
    try await f.wait { f.model.phase == .saveFailed }
    #expect(f.model.count == 2 && f.model.savedID == nil)
    #expect(f.model.maintenance.bikes == [bike])
    try FileManager.default.removeItem(at: f.folder)
    f.model.finish()
    try await f.wait { !f.model.active }
    #expect(try await f.store.list().count == 1)
    #expect(f.model.maintenance.bikes.first?.creditedRides?.count == 1)
  }

  @Test func explicitAssignmentOnlyCreditsNextRideAndDoesNotLeakIntoRoute() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    let bike = MaintenanceBike(id: UUID(), name: "Private Honda", kilometers: 500)
    try f.model.maintenance.save(bike)
    f.model.assign(bike.id)
    f.model.start()
    f.model.assign(nil)
    f.gps.ride()
    f.model.finish()
    try await f.wait { !f.model.active }
    let id = try #require(f.model.savedID)
    let data = try Data(contentsOf: f.folder.appending(path: id.uuidString + ".json"))
    let json = String(decoding: data, as: UTF8.self)
    #expect(!json.contains(bike.name) && !json.contains(bike.id.uuidString))
    #expect(f.model.assigned == nil)
    let updated = try #require(f.model.maintenance.bikes.first)
    #expect(updated.creditedRides == [id])
    #expect((55...56).contains(updated.remainingMeters ?? 0))
    f.model.start()
    f.gps.ride()
    f.model.finish()
    try await f.wait { !f.model.active }
    try await f.store.delete(id)
    #expect(f.model.maintenance.bikes == [updated])
  }

  @Test func maintenanceWriteFailureRetriesOnlyTheCredit() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    let bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 500)
    try f.model.maintenance.save(bike)
    f.model.assign(bike.id)
    f.model.start()
    f.gps.ride()
    // Keep the ride directory writable, blocking only the independent maintenance write.
    let original = try Data(contentsOf: f.maintenanceFile)
    try FileManager.default.removeItem(at: f.maintenanceFile)
    try FileManager.default.createDirectory(
      at: f.maintenanceFile, withIntermediateDirectories: false)
    f.model.finish()
    try await f.wait { !f.model.active }
    let id = try #require(f.model.savedID)
    #expect(f.model.creditError != nil)
    #expect(f.model.maintenance.bikes == [bike])
    try FileManager.default.removeItem(at: f.maintenanceFile)
    try original.write(to: f.maintenanceFile)
    f.model.foregroundChanged(true)
    f.model.retryCredit()
    #expect(f.model.creditError == nil)
    #expect(f.model.maintenance.bikes.first?.creditedRides == [id])
    #expect(try await f.store.list().count == 1)
  }

  @Test func changedBikeNeverGetsGuessedAndPendingCreditDoesNotReplaceNewRide() async throws {
    let f = Fixture()
    defer { f.cleanup() }
    var bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 500)
    try f.model.maintenance.save(bike)
    f.model.assign(bike.id)
    f.model.start()
    f.gps.ride()
    bike.kilometers += 1
    try f.model.maintenance.save(bike)
    f.model.finish()
    try await f.wait { !f.model.active }
    #expect(f.model.creditError != nil)
    f.model.retryCredit()
    #expect(f.model.maintenance.bikes == [bike])
    #expect(try await f.store.list().count == 1)
    f.model.assign(bike.id)
    #expect(f.model.assigned == nil)
    f.model.dismissCredit()
    f.model.assign(bike.id)
    f.model.start()
    f.model.discard()
    #expect(f.model.assigned == nil && f.model.creditError == nil)
    #expect(f.model.maintenance.bikes == [bike])
  }
}
