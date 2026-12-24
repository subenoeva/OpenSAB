import Foundation
import Testing

@testable import OpenSAB

@MainActor struct RideStatisticsTests {
  private func sample(_ stamp: TimeInterval) -> [GPXPoint] {
    [
      GPXPoint(lat: 0, lon: 0, elevation: 3, time: Date(timeIntervalSince1970: stamp)),
      GPXPoint(lat: 0, lon: 0.01, elevation: 9, time: Date(timeIntervalSince1970: stamp + 15)),
    ]
  }

  private func entry(_ source: GPXSource) throws -> RideStore.Entry {
    RideStore.Entry(id: UUID(), route: try GPXRoute(source), imported: .now)
  }

  @Test func offlineSamplesCoverTwoYears() {
    let report = RideStatistics(entries: RideStatistics.samples, bikes: [])
    #expect(report.summary(year: 2025).count == 6)
    #expect(report.summary(year: 2026).count == 6)
    #expect(report.summary(year: 2026, month: 8).count == 1)
  }

  @Test func singleRideWinsOverMergedCopiesAndReimports() throws {
    let source = GPXSource(name: "Probe", segments: [sample(0), sample(2000)])
    let original = try entry(source)
    let duplicate = try entry(source)
    let aggregate = try entry(.init(name: "Kopie", segments: source.segments, rideBreaks: [1]))
    let nextYear = try entry(.init(name: "Weiter", segments: [sample(31_536_000)]))
    let bike = MaintenanceBike(
      id: UUID(), name: "Honda", kilometers: 0, creditedRides: [original.id])
    let metrics = RideStatistics(
      entries: [aggregate, duplicate, nextYear, original], bikes: [bike],
      timeZone: try #require(TimeZone(secondsFromGMT: 0)))
    #expect(metrics.skipped == 1)
    #expect(metrics.duplicates == 1)
    #expect(metrics.summary().duration == 45)
    #expect(metrics.summary(year: 1970, month: 1).count == 1)
    #expect(metrics.summary(year: 1971, bike: bike.id).count == 0)
    #expect(metrics.summary(month: 2).count == 0)
    #expect(metrics.summary(bike: bike.id).rides.first?.id == original.id)
    #expect(metrics.summary().longest?.id == original.id)
    #expect(metrics.summary().climb?.data.ascent == 12)
  }

  @Test func skipUndatedOrOverlappingTracks() throws {
    var incomplete = sample(10)
    incomplete[1].time = nil
    let invalid = try entry(.init(name: "Alt", segments: [incomplete]))
    let overlap = try entry(.init(name: "Doppelt", segments: [sample(0), sample(10)]))
    #expect(RideStatistics(entries: [invalid, overlap], bikes: []).skipped == 2)
  }

  @Test func retrospectiveLabelsPreserveOdometerAndExistingReceipts() throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appending(path: "bike.json")
    let store = MaintenanceStore(file: file)
    let first = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 12)
    let second = MaintenanceBike(id: UUID(), name: "Zwei", kilometers: 3)
    let ride = UUID()
    try store.save(first)
    try store.save(second)
    try store.assignStatistics(ride, to: first.id)
    try store.assignStatistics(ride, to: second.id)
    #expect(store.bikes[0].statisticsRides?.contains(ride) == false)
    #expect(store.bikes[1].statisticsRides == [ride])
    #expect(store.bikes.map(\.kilometers) == [12, 3])
    #expect(store.bikes.allSatisfy { $0.creditedRides == nil })
    try store.assignStatistics(ride, to: nil)
    try store.credit(ride: ride, meters: 1200, assigned: first)
    #expect(throws: MaintenanceStore.Failure.self) {
      try store.assignStatistics(ride, to: second.id)
    }
    #expect(store.credited(to: ride)?.kilometers == 13)
  }

  @Test func costsUseIntegerCentsAndHistorySurvivesReload() throws {
    #expect(try ServiceRecord.cost("125,50") == 12550)
    #expect(try ServiceRecord.cost("1.2") == 120)
    #expect(try ServiceRecord.cost("") == nil)
    for invalid in ["-3", "1.200", "0.001", "0.", "9999999", "2,50 €", "1,23.4"] {
      #expect(throws: ServiceRecord.Issue.self) { try ServiceRecord.cost(invalid) }
    }
    let file = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: file) }
    let store = MaintenanceStore(file: file)
    var bike = MaintenanceBike(id: UUID(), name: "Honda", kilometers: 139)
    try store.save(bike)
    store.reload()
    #expect(store.bikes.first?.history == nil)
    let task = MaintenanceTask(kind: .oil, dueKM: 139, everyKM: 200).completed(at: 139)
    var record = try #require(ServiceRecord(task: task))
    record.reference = "Werkstatt"
    record.cents = 5000
    bike.history = [record]
    bike.set(task)
    try store.save(bike)
    store.reload()
    #expect(store.bikes.first?.history == [record])
    #expect(store.bikes.first?.tasks.first?.dueKM == 339)
  }
}
