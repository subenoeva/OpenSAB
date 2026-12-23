import Foundation
import Testing

@testable import OpenSAB

@MainActor
struct MaintenanceReminderTests {
  @MainActor private final class FakeCenter: MaintenanceNotificationCenter {
    var granted = true
    var requests = 0
    var checks = 0
    var scheduled = ["other.notification": Date.distantFuture]
    var additions = 0
    var fails = false
    var whileScheduling: (() -> Void)?

    func request() async throws -> Bool {
      requests += 1
      return granted
    }

    func permitted() async -> Bool {
      checks += 1
      return granted
    }

    func schedule(id: String, date: Date) async throws {
      additions += 1
      if fails { throw CocoaError(.fileWriteUnknown) }
      whileScheduling?()
      scheduled[id] = date
    }

    func remove(ids: [String]) {
      for id in ids { scheduled[id] = nil }
    }

    var dates: [Date] { scheduled.filter { $0.key != "other.notification" }.values.sorted() }
  }

  @MainActor private final class Fixture {
    let center = FakeCenter()
    let suite = UUID().uuidString
    var now = Date(timeIntervalSince1970: 1_700_000_000)
    var bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 800)
    lazy var defaults = UserDefaults(suiteName: suite)!
    lazy var reminders = makeReminders()

    init() {
      bike.set(MaintenanceTask(kind: .chain, dueKM: 800, everyKM: 800))
    }

    func makeReminders() -> MaintenanceReminders {
      MaintenanceReminders(
        defaults: defaults, center: center,
        bikes: { [unowned self] in [bike] }, now: { [unowned self] in now })
    }

    func cleanup() { defaults.removePersistentDomain(forName: suite) }
  }

  @Test func assignedKilometersOnlyNotifyAfterDisconnectAndDelay() async throws {
    let test = Fixture()
    let file = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer {
      test.cleanup()
      try? FileManager.default.removeItem(at: file)
    }
    test.bike.kilometers = 799
    let store = MaintenanceStore(file: file)
    try store.save(test.bike)
    await test.reminders.setEnabled(true)
    await test.reminders.waitForUpdates()
    #expect(test.center.dates.isEmpty)
    test.reminders.connectionChanged(true)
    try store.credit(ride: UUID(), meters: 1050, assigned: test.bike)
    test.bike = try #require(store.bikes.first)
    test.reminders.reload()
    await test.reminders.waitForUpdates()
    #expect(test.center.dates.isEmpty)
    test.reminders.connectionChanged(false)
    await test.reminders.waitForUpdates()
    #expect(test.center.dates == [test.now.addingTimeInterval(3 * 3600)])
  }

  @Test func noPermissionPromptBeforeOptInAndNoAutomaticRetry() async {
    let test = Fixture()
    defer { test.cleanup() }
    let planner = test.reminders
    planner.connectionChanged(false)
    planner.reload()
    await planner.waitForUpdates()
    #expect(test.center.requests == 0 && test.center.checks == 0)
    #expect(!planner.enabled)
    test.center.granted = false
    await planner.setEnabled(true)
    #expect(!planner.enabled && planner.error != nil)
    planner.reload()
    await planner.waitForUpdates()
    #expect(test.center.requests == 1 && test.center.dates.isEmpty)
  }

  @Test func mileageCrossingAndReschedulingFromDisconnect() async throws {
    let test = Fixture()
    defer { test.cleanup() }
    test.bike.kilometers = 799
    let planner = test.reminders
    await planner.setEnabled(true)
    await planner.waitForUpdates()
    #expect(test.center.dates.isEmpty)
    test.bike.kilometers = 800
    planner.reload()
    await planner.waitForUpdates()
    #expect(test.center.dates == [test.now.addingTimeInterval(10800)])
    planner.connectionChanged(true)
    #expect(test.center.dates.isEmpty)
    test.now.addTimeInterval(7200)
    planner.reload()
    await planner.waitForUpdates()
    #expect(test.center.dates.isEmpty)
    planner.connectionChanged(false)
    await planner.waitForUpdates()
    #expect(test.center.dates == [test.now.addingTimeInterval(10800)])
    let chain = try #require(test.bike.tasks.first)
    test.bike.set(chain.completed(at: 800))
    planner.reload()
    await planner.waitForUpdates()
    #expect(test.center.dates.isEmpty)
    #expect(test.center.scheduled["other.notification"] != nil)
  }

  @Test func appointmentAtNineAndRemovalAreScoped() async throws {
    let test = Fixture()
    defer { test.cleanup() }
    let planner = test.reminders
    let future = MaintenanceDay(test.now.addingTimeInterval(10 * 86400))
    test.bike.set(MaintenanceTask(kind: .inspection, dueDay: future))
    await planner.setEnabled(true)
    await planner.waitForUpdates()
    #expect(test.center.dates.count == 2)
    let date = try #require(test.center.dates.last)
    #expect(MaintenanceDay(date) == future)
    #expect(Calendar(identifier: .gregorian).component(.hour, from: date) == 9)
    test.bike.tasks.removeAll { $0.kind == .chain }
    planner.reload()
    await planner.waitForUpdates()
    #expect(test.center.dates == [date])
    await planner.setEnabled(false)
    #expect(test.center.scheduled == ["other.notification": Date.distantFuture])
    #expect(!test.makeReminders().enabled)
  }

  @Test func openingAppDoesNotPostponeOrRepeatReminderAndRevocationClearsIt() async {
    let test = Fixture()
    defer { test.cleanup() }
    await test.reminders.setEnabled(true)
    await test.reminders.waitForUpdates()
    let restored = test.makeReminders()
    #expect(restored.enabled)
    test.now.addTimeInterval(3600)
    restored.connectionChanged(false)
    await restored.waitForUpdates()
    #expect(test.center.additions == 1)
    test.now.addTimeInterval(7201)
    restored.reload()
    await restored.waitForUpdates()
    #expect(test.center.additions == 1)
    test.center.granted = false
    restored.reload()
    await restored.waitForUpdates()
    #expect(!restored.enabled && restored.error != nil)
    #expect(test.center.dates.isEmpty)
  }

  @Test func lateRequestCannotSurviveConnection() async {
    let test = Fixture()
    defer { test.cleanup() }
    let planner = test.reminders
    test.center.whileScheduling = { [weak planner] in planner?.connectionChanged(true) }
    await planner.setEnabled(true)
    await planner.waitForUpdates()
    #expect(test.center.additions == 1 && test.center.dates.isEmpty)
    #expect(test.center.scheduled["other.notification"] != nil)
  }

  @Test func activationOnBikeAndRecoveryFromFailedScheduling() async {
    let test = Fixture()
    defer { test.cleanup() }
    let planner = test.reminders
    planner.connectionChanged(true)
    await planner.setEnabled(true)
    await planner.waitForUpdates()
    #expect(test.center.additions == 0)
    test.center.fails = true
    planner.connectionChanged(false)
    await planner.waitForUpdates()
    #expect(planner.error != nil && test.center.dates.isEmpty)
    test.center.fails = false
    planner.reload()
    await planner.waitForUpdates()
    #expect(planner.error == nil && test.center.dates.count == 1)
  }
}
