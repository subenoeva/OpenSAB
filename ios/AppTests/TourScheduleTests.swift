import Foundation
import Testing

@testable import OpenSAB

@MainActor struct TourScheduleTests {
  @Test func displayGrantWaitsForDiagnosticsAndOnlySwitchesOnce() {
    let router = HubRouter()
    router.visible(.overview, false)
    router.displayChanged(granted: true, covered: false, enabled: true)
    #expect(router.area == .overview)
    router.displayChanged(granted: true, covered: true, enabled: true)
    #expect(router.area == .overview)
    router.diagnosticsClosed(granted: true, enabled: true)
    #expect(router.area == .ride)
    router.area = .overview
    router.diagnosticsClosed(granted: true, enabled: true)
    #expect(router.area == .overview)
    router.displayChanged(granted: true, covered: true, enabled: true)
    router.diagnosticsClosed(granted: false, enabled: true)
    #expect(router.area == .overview)
  }

  @Test func shortcutsRespectOpenDetails() throws {
    let router = HubRouter()
    try router.open(.tours)
    router.visible(.tours, true)
    router.visible(.overview, false)
    router.visible(.tours, false)
    #expect(throws: HubRouter.RoutingError.self) { try router.open(.garage) }
    #expect(router.area == .tours)
    router.visible(.tours, true)
    try router.open(.garage)
    #expect(router.area == .garage)
  }

  @Test func watchStatusExpiresAndOmitsNames() throws {
    let model = GPXGuidance(route: try straight())
    model.prepareSchedule(plan())
    model.demo()
    model.begin(try #require(model.choices.first))
    let state = try #require(TourAttributes.ContentState.snapshot(model))
    let now = Date()
    let wrist = state.wrist(model, at: now)
    #expect(wrist.halt != nil && wrist.minutes != nil && wrist.usable(at: now))
    #expect(!wrist.usable(at: now.addingTimeInterval(90)))
    #expect(!wrist.usable(at: now.addingTimeInterval(-1)))
    let data = try JSONEncoder().encode(wrist)
    #expect(try JSONDecoder().decode(WristSnapshot.self, from: data) == wrist)
    let text = String(decoding: data, as: UTF8.self)
    for name in ["Wald", "Ufer", "Probe"] { #expect(!text.contains(name)) }
    model.detour()
    let reroute = try #require(TourAttributes.ContentState.snapshot(model)).wrist(model, at: now)
    #expect(reroute.mode == .rejoin && reroute.halt == nil && reroute.minutes == nil)
  }

  private func straight() throws -> GPXRoute {
    try GPXRoute(
      .init(
        name: "Probe",
        segments: [
          [
            GPXPoint(lat: 0, lon: 0), GPXPoint(lat: 0, lon: 0.02),
          ]
        ]))
  }

  private func plan() -> TourPlan {
    TourPlan(
      departure: Date(timeIntervalSince1970: 0), speed: 40, pauses: 15,
      breaks: [
        .init(name: "Wald", meters: 1200, minutes: 25),
        .init(name: "Ufer", meters: 200, minutes: 5),
      ])
  }

  @Test func jumpUsesRemainingDistanceAndUpcomingDwellOnly() throws {
    let route = try straight()
    let model = GPXGuidance(route: route)
    model.prepareSchedule(plan())
    #expect(model.estimate == nil)
    model.demo()
    model.begin(try #require(model.choices.first))
    let snapshot = try #require(model.estimate)
    #expect(snapshot.next?.name == "Wald")
    #expect(snapshot.approaching)
    let ahead = try #require(snapshot.ahead)
    #expect(abs(ahead - (1200 - 0.35 * route.length)) < 0.01)
    let expected = 0.65 * (route.length * 3.6 / 40 + 900) + 25 * 60
    let now = Date(timeIntervalSince1970: 1_798_000_000)
    let arrival = try #require(snapshot.arrival(at: now))
    #expect(abs(arrival.timeIntervalSince(now) - expected) < 0.01)
    #expect(model.hint?.text.contains("Wald") == false)
    #expect(LiveTour.clusterCue(model) == nil)
    model.simulate(model.at(1200).point)
    let passed = try #require(model.estimate)
    #expect(passed.next == nil && !passed.approaching)
    let remaining = try #require(passed.remaining)
    #expect(abs(remaining - (route.length - 1200) * (3.6 / 40 + 900 / route.length)) < 0.01)
    model.simulate(model.at(route.length).point)
    #expect(model.state?.phase == .arrived && model.estimate == nil)
  }

  @Test func offTrackAndRejoinNeverProjectFutureStopsFromWrongPosition() throws {
    let model = GPXGuidance(route: try straight())
    model.prepareSchedule(plan())
    model.demo()
    model.begin(model.at(0))
    #expect(model.joining && model.estimate == nil)
    model.simulate(model.at(0).point)
    #expect(model.estimate?.next?.name == "Ufer")
    model.detour()
    #expect(model.state?.phase == .offTrack && model.estimate == nil)
    model.simulate(model.at(500).point)
    #expect(model.estimate?.next?.name == "Wald")
    #expect(model.estimate?.approaching == false)
    model.chooseAgain()
    #expect(model.estimate == nil)
    model.setReversed(true)
    model.simulate(model.at(0).point)
    model.begin(model.at(0))
    #expect(model.estimate?.next?.name == "Wald")
    #expect(model.schedule?.stops.last?.name == "Ufer")
    model.stop()
    #expect(model.estimate == nil)
  }

  @Test func gapSuppressesTimeAndDoesNotMoveBoundaryStopToWrongSegment() throws {
    let a = GPXPoint(lat: 0, lon: 0)
    let b = GPXPoint(lat: 0, lon: 0.01)
    let c = GPXPoint(lat: 5, lon: 5)
    let d = GPXPoint(lat: 5, lon: 5.01)
    let route = try GPXRoute(.init(name: "Lücke", segments: [[a, b], [c, d]]))
    let edge = route.legs[0].end
    let plan = TourPlan(breaks: [.init(name: "Fähre", meters: edge, minutes: 15)])
    let model = GPXGuidance(route: route)
    model.prepareSchedule(plan)
    model.simulate(model.at(edge - 50).point)
    model.begin(model.at(edge - 50))
    let before = try #require(model.estimate)
    #expect(before.remaining == nil && before.next == nil)
    model.simulate(c)
    #expect(model.estimate?.remaining != nil)
    model.chooseAgain()
    model.setReversed(true)
    let marker = try #require(model.schedule?.stops.first)
    #expect(model.at(marker.meters).point.leg(to: c).meters < 0.01)
    let start = model.at(marker.meters - 100)
    model.simulate(start.point)
    model.begin(start)
    #expect(model.estimate?.approaching == true)
    #expect(model.estimate?.remaining == nil)
  }

  @Test func savedPlanAndProgressResumeWithoutRecountingPassedStops() async throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appending(path: "track.json")
    let store = GPXStore(file: file)
    let straightRoute = try straight()
    try await store.save(straightRoute)
    let route = try #require(try await store.load())
    let plans = TourPlanStore(route: route, file: file)
    var saved = plan()
    saved.reversed = true
    try plans.save(saved)
    let model = GPXGuidance(route: route)
    model.prepareSchedule()
    #expect(model.reversed)
    model.demo()
    model.begin(try #require(model.choices.first))
    model.simulate(model.at(1500).point)
    model.stop()
    let next = GPXGuidance(route: route)
    next.prepareSchedule()
    next.demo()
    next.continueTour()
    #expect(next.estimate == nil)
    next.simulate(try #require(next.target?.point))
    #expect(next.estimate?.next?.name == "Ufer")
    #expect((next.estimate?.remaining ?? .infinity) < 900)
    var draft = plan()
    draft.breaks.removeAll()
    let override = GPXGuidance(route: route)
    override.prepareSchedule(draft)
    #expect(!override.reversed && override.schedule?.stops.isEmpty == true)
    #expect(try plans.load() == saved)
  }

  @Test func invalidPlanFailsClosedWhileGuidanceKeepsWorking() throws {
    let model = GPXGuidance(route: try straight())
    var invalid = plan()
    invalid.breaks[0].meters = .nan
    model.prepareSchedule(invalid)
    #expect(model.planIssue != nil && model.schedule == nil)
    model.demo()
    model.begin(try #require(model.choices.first))
    #expect(model.cue != nil && model.estimate == nil)
  }

  @Test func gpsExpiryAndPauseClearPlanWithoutLeakingNames() throws {
    let gps = TourScheduleGPS()
    let model = GPXGuidance(route: try straight(), gps: gps, now: { gps.time })
    model.prepareSchedule(plan())
    model.useGPS()
    gps.fix(model.at(50).point)
    model.begin(model.at(50))
    #expect(model.estimate?.next?.name == "Ufer")
    #expect(LiveTour.clusterCue(model)?.contains("Ufer") == false)
    model.expire()
    #expect(model.estimate == nil)
    gps.fix(model.at(100).point)
    #expect(model.estimate?.next?.name == "Ufer")
    model.pause()
    #expect(model.estimate == nil)
    model.resume()
    #expect(model.estimate == nil)
    gps.fix(model.at(350).point)
    #expect(model.estimate?.next?.name == "Wald")
    model.stop()
  }
}

@MainActor private final class TourScheduleGPS: RecordingGPS {
  var permission = RecordingPermission.allowed
  var handler: ((RecordingEvent) -> Void)?
  var time = Date(timeIntervalSince1970: 1_800_000_000)
  func request() {}
  func start() {}
  func stop() {}
  func fix(_ location: GPXPoint) {
    time.addTimeInterval(1)
    var point = location
    point.time = time
    handler?(.point(point, accuracy: 3))
  }
}
