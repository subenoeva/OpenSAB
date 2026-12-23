import Foundation
import Testing

@testable import OpenSAB

@MainActor
struct MaintenanceTests {
  private let file = URL.temporaryDirectory.appending(path: UUID().uuidString)
  private let bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 1200)

  private func day(_ year: Int, _ month: Int, _ day: Int) throws -> MaintenanceDay {
    let date = Calendar(identifier: .gregorian).date(
      from: DateComponents(year: year, month: month, day: day))
    return MaintenanceDay(try #require(date))
  }

  @Test func firstLimitWinsAndWarningsUseAndroidThresholds() throws {
    let oil = MaintenanceTask(kind: .oil, dueKM: 10000, dueDay: try day(2027, 4, 1), everyKM: 10000)
    let early = try day(2027, 3, 17)
    #expect(oil.status(at: 9499, on: early) == .scheduled)
    #expect(oil.status(at: 9500, on: early) == .soon)
    #expect(oil.status(at: 10000, on: early) == .due)
    let near = try day(2027, 3, 18)
    #expect(oil.status(at: 500, on: near) == .soon)
    let deadline = try day(2027, 4, 1)
    #expect(oil.status(at: 500, on: deadline) == .due)
    let chain = MaintenanceTask(kind: .chain, dueKM: 800, everyKM: 800)
    #expect(chain.status(at: 719) == .scheduled)
    #expect(chain.status(at: 720) == .soon)
    #expect(chain.status(at: 900) == .due)
  }

  @Test func completionReschedulesFromManualReadingAndActualCalendarDay() throws {
    let service = MaintenanceTask(
      kind: .oil, dueKM: 1000, dueDay: try day(2024, 1, 15), everyKM: 800, everyMonths: 1)
    let today = try day(2024, 1, 31)
    let next = service.completed(at: bike.kilometers, on: today)
    #expect(next.doneDay == today && next.doneKM == 1200)
    #expect(next.dueDay?.label == "29.02.2024")
    #expect(next.dueKM == 2000)
    #expect(next.status(at: 1200, on: today) == .scheduled)
  }

  @Test func oneTimeInspectionDoesNotGuessANextDate() throws {
    let appointment = try day(2027, 7, 1)
    let pending = MaintenanceTask(kind: .inspection, dueDay: appointment)
    let prior = try day(2027, 6, 1)
    #expect(pending.status(at: 100, on: prior) == .soon)
    let done = pending.completed(at: 123, on: appointment)
    #expect(done.isValid)
    #expect(done.status(at: 50000, on: appointment) == .done)
    #expect(done.dueDay == nil && done.dueKM == nil)
  }

  @Test func localOptInAndIndependentBikesSurviveRelaunchAndDelete() throws {
    defer { try? FileManager.default.removeItem(at: file) }
    let store = MaintenanceStore(file: file)
    #expect(!store.unreadable && store.bikes.isEmpty)
    #expect(!FileManager.default.fileExists(atPath: file.path()))
    var first = bike
    first.set(MaintenanceTask(kind: .tires, dueKM: 5000))
    let second = MaintenanceBike(id: UUID(), name: "Kawasaki", kilometers: 0)
    try store.save(first)
    try store.save(second)
    first.kilometers = 5100
    try store.save(first)
    let restored = MaintenanceStore(file: file)
    #expect(restored.bikes == [first, second])
    #expect(restored.bikes.first?.tasks.first?.status(at: first.kilometers) == .due)
    try restored.delete(first)
    #expect(MaintenanceStore(file: file).bikes == [second])
    try restored.delete(second)
    #expect(!FileManager.default.fileExists(atPath: file.path()))
  }

  @Test func invalidUpdatesKeepLastGoodReading() throws {
    defer { try? FileManager.default.removeItem(at: file) }
    let store = MaintenanceStore(file: file)
    var current = bike
    current.set(MaintenanceTask(kind: .chain, dueKM: 1000).completed(at: current.kilometers))
    try store.save(current)
    let duplicate = MaintenanceBike(id: UUID(), name: " honda ", kilometers: 1)
    #expect(throws: MaintenanceStore.Failure.duplicate) { try store.save(duplicate) }
    var wrong = current
    wrong.kilometers -= 1
    #expect(throws: MaintenanceStore.Failure.invalid) { try store.save(wrong) }
    #expect(!MaintenanceTask(kind: .oil, dueKM: 100, everyKM: 0).isValid)
    #expect(!MaintenanceTask(kind: .inspection, everyMonths: 1).isValid)
    #expect(!MaintenanceTask(kind: .tires, dueKM: -1).isValid)
    #expect(store.bikes == [current])
    #expect(MaintenanceStore(file: file).bikes == [current])
  }

  @Test func corruptDataCannotBeSilentlyOverwritten() throws {
    defer { try? FileManager.default.removeItem(at: file) }
    let bytes = Data("corrupt".utf8)
    try bytes.write(to: file)
    let store = MaintenanceStore(file: file)
    #expect(store.unreadable)
    #expect(throws: MaintenanceStore.Failure.unreadable) { try store.save(bike) }
    #expect(try Data(contentsOf: file) == bytes)
    try store.erase()
    #expect(!store.unreadable && store.bikes.isEmpty)
    try store.save(bike)
    #expect(store.bikes == [bike])
  }

  @Test func legacyFileCarriesFractionsAcrossLaunchAndNeverDoubleCounts() throws {
    defer { try? FileManager.default.removeItem(at: file) }
    let json = #"[{"id":"\#(bike.id.uuidString)","name":"Honda","kilometers":1200,"tasks":[]}]"#
    try Data(json.utf8).write(to: file)
    let store = MaintenanceStore(file: file)
    #expect(store.bikes == [bike])
    let first = UUID()
    try store.credit(ride: first, meters: 615.25, assigned: bike)
    let restored = MaintenanceStore(file: file)
    try restored.credit(ride: first, meters: 615.25, assigned: bike)
    let partial = try #require(restored.bikes.first)
    #expect(partial.remainingMeters == 615.25)
    try restored.credit(ride: UUID(), meters: 400.25, assigned: partial)
    var changed = try #require(restored.bikes.first)
    #expect(changed.kilometers == 1201 && changed.remainingMeters == 15.5)
    #expect(throws: MaintenanceStore.Failure.changed) { try restored.save(partial) }
    changed.kilometers = 1202
    try restored.save(changed)
    try restored.credit(ride: first, meters: 615.25, assigned: bike)
    #expect(restored.bikes.first?.remainingMeters == nil)
    #expect(restored.bikes.first?.creditedRides?.count == 2)
    #expect(restored.bikes.first?.kilometers == 1202)
  }

  @Test func invalidDistancesAndDeletedBikeLeaveReadingsUntouched() throws {
    defer { try? FileManager.default.removeItem(at: file) }
    let store = MaintenanceStore(file: file)
    try store.save(bike)
    for meters in [Double.nan, .infinity, -1, 0, Double.greatestFiniteMagnitude] {
      #expect(throws: MaintenanceStore.Failure.self) {
        try store.credit(ride: UUID(), meters: meters, assigned: bike)
      }
    }
    #expect(store.bikes == [bike])
    try store.delete(bike)
    #expect(throws: MaintenanceStore.Failure.changed) {
      try store.credit(ride: UUID(), meters: 1200, assigned: bike)
    }
    #expect(store.bikes.isEmpty)
  }
}
