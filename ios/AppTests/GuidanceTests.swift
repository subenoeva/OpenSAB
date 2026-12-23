import Foundation
import Testing

@testable import OpenSAB

@MainActor struct GuidanceTests {
  @MainActor private final class GPS: RecordingGPS {
    var permission = RecordingPermission.allowed
    var handler: ((RecordingEvent) -> Void)?
    var requests = 0
    var starts = 0
    var stops = 0
    var date = Date(timeIntervalSince1970: 1_800_000_000)
    func request() { requests += 1 }
    func start() { starts += 1 }
    func stop() { stops += 1 }
    func fix(_ location: GPXPoint, age: Double = 0, accuracy: Double = 4) {
      date.addTimeInterval(1)
      var point = location
      point.time = date.addingTimeInterval(-age)
      handler?(.point(point, accuracy: accuracy))
    }
  }

  @MainActor private final class Router: RoadRouting {
    var calls = 0
    var fail = false
    var suspended = false
    var pending: CheckedContinuation<Void, Never>?
    func calculate(from: GPXPoint, to: GPXPoint) async throws -> RoadApproach {
      calls += 1
      if suspended { await withCheckedContinuation { pending = $0 } }
      if fail { throw GPXError.noPath }
      return try RoadApproach(
        points: [from, to],
        steps: [
          .init(meters: 0, text: "Start"), .init(meters: 100, text: "Weiter zur Musterstraße"),
        ])
    }
  }

  private let gps = GPS()
  private let router = Router()
  private let a = GPXPoint(lat: 0, lon: 0)
  private let b = GPXPoint(lat: 0, lon: 0.02)
  private let away = GPXPoint(lat: 0.005, lon: 0.01)

  private func start() throws -> GPXGuidance {
    let route = try GPXRoute(.init(name: "Probe", segments: [[a, b]]))
    let model = GPXGuidance(route: route, gps: gps, router: router, now: { gps.date })
    model.useGPS()
    return model
  }

  private func until(_ condition: () -> Bool) async throws {
    for _ in 0..<200 {
      if condition() { return }
      try await Task.sleep(for: .milliseconds(5))
    }
    try #require(condition())
  }

  @Test func demoIsLocalAndResumes() throws {
    let model = GPXGuidance(route: RideAnalysis.example.route, gps: gps, router: router)
    model.demo()
    let entry = try #require(model.choices.first)
    #expect(abs(entry.meters - model.route.length * 0.35) < 1)
    model.begin(entry)
    #expect(model.state?.phase == .onTrack)
    model.detour()
    #expect(model.state?.phase == .offTrack)
    #expect(!model.joining)
    model.directions()
    model.simulate(try #require(model.target?.point))
    #expect(model.state?.phase == .onTrack)
    #expect(router.calls == 0 && gps.starts == 0 && gps.requests == 0)
  }

  @Test func gpsQualityAndLifecycle() throws {
    gps.permission = .unknown
    let model = try start()
    #expect(gps.requests == 1 && gps.starts == 0)
    gps.permission = .allowed
    gps.handler?(.permissionChanged)
    gps.handler?(.permissionChanged)
    #expect(gps.starts == 1)
    gps.fix(away, age: 16)
    gps.fix(away, accuracy: 85)
    gps.fix(away, age: -10)
    #expect(model.position == nil)
    gps.fix(a)
    model.begin(model.at(0))
    gps.fix(away, age: 2)
    #expect(model.state?.phase == .onTrack)
    model.expire()
    #expect(model.position == nil && model.cue == nil)
    gps.fix(b)
    #expect(model.state?.phase == .arrived)
    #expect(gps.stops == 1 && gps.handler == nil)
    model.chooseAgain()
    #expect(gps.starts == 2 && model.position == nil)
    gps.permission = .denied
    gps.handler?(.permissionChanged)
    #expect(!model.live && model.signal != nil && gps.handler == nil)
  }

  @Test func directionsAreExplicitAndRemovedOnEntry() async throws {
    let model = try start()
    gps.fix(away)
    let entry = try #require(model.choices.first)
    model.begin(entry)
    #expect(model.joining && router.calls == 0)
    model.directions()
    try await until { !model.routing }
    #expect(model.cue == "Start" && router.calls == 1)
    gps.fix(.init(lat: 0.0041, lon: 0.01))
    #expect(model.cue == "Weiter zur Musterstraße")
    let clusterText = LiveTour.clusterCue(model)
    #expect(clusterText?.contains("Luftlinie") == true)
    #expect(clusterText?.contains("Musterstraße") == false)
    gps.fix(entry.point)
    #expect(model.road == nil && model.target == nil && !model.joining)
    gps.fix(away)
    #expect(model.state?.phase == .offTrack && router.calls == 1)
    model.directions()
    try await until { !model.routing }
    #expect(model.road != nil)
    gps.fix(b)
    #expect(model.state?.phase == .arrived && model.road == nil)
  }

  @Test func weatherRefreshFollowsActiveConsentedNavigationOnly() async throws {
    let route = try GPXRoute(.init(name: "Probe", segments: [[a, b]]))
    let fixture = Data(
      #"{"hourly":{"time":[1800000000,1800003600],"temperature_2m":[16,18],"is_day":[1,1],"weather_code":[3,3],"precipitation_probability":[30,45]}}"#.utf8)
    let model = GPXGuidance(
      route: route, gps: gps, router: router, now: { gps.date },
      weatherClient: WeatherClient { _ in (fixture, 200) })
    defer { model.stop() }
    model.setForeground(true)
    model.useGPS()
    gps.fix(a)
    model.begin(model.at(0))
    let weather = model.routeWeather
    #expect(weather.requested == nil)
    model.requestWeather()
    try await until { !weather.busy }
    let initial = try #require(weather.requested)
    #expect(!weather.samples.isEmpty)
    weather.setAutomatic(true)
    gps.date.addTimeInterval(1798)
    gps.fix(model.at(100).point)
    #expect(weather.requested == initial)
    gps.fix(model.at(120).point)
    try await until { !weather.busy }
    #expect(weather.requested == initial.addingTimeInterval(1800))
    model.setForeground(false)
    #expect(!weather.automatic)
    gps.date.addTimeInterval(1800)
    gps.fix(model.at(200).point)
    #expect(weather.requested == initial.addingTimeInterval(1800))
    model.expire()
    #expect(weather.samples.isEmpty && weather.requested == nil)
  }

  @Test(arguments: [true, false])
  func deviationOnlyRetriesOnceWithCurrentForegroundPermission(active: Bool) async throws {
    let model = try start()
    model.setForeground(true)
    gps.fix(away)
    model.begin(try #require(model.choices.first))
    model.directions()
    try await until { !model.routing }
    model.allowRetry(true)
    try #require(model.retryApproach)
    model.setForeground(active)
    gps.fix(.init(lat: 0.005, lon: 0.013))
    try await until { !model.routing }
    #expect(!model.retryApproach)
    #expect(router.calls == (active ? 2 : 1))
    gps.fix(.init(lat: 0.005, lon: 0.017))
    try await until { !model.routing }
    #expect(router.calls == (active ? 2 : 1))
    model.stop()
  }

  @Test func staleResponseAfterRejoinIsIgnored() async throws {
    let model = try start()
    gps.fix(a)
    model.begin(model.at(0))
    gps.fix(away)
    router.suspended = true
    model.directions()
    try await until { router.pending != nil }
    gps.fix(try #require(model.target?.point))
    router.pending?.resume()
    try await Task.sleep(for: .milliseconds(20))
    #expect(!model.routing && model.road == nil && model.error == nil)
    #expect(model.state?.phase == .onTrack)
  }

  @Test func routeFailureAndLossOfFixNeverReplaceTrack() async throws {
    let model = try start()
    gps.fix(away)
    model.begin(model.at(0))
    router.fail = true
    model.directions()
    try await until { !model.routing }
    #expect(model.error != nil && model.road == nil && model.target?.point == a)
    router.fail = false
    model.directions()
    try await until { !model.routing }
    #expect(model.road != nil && model.error == nil)
    model.expire()
    model.directions()
    #expect(model.road == nil && !model.routing && model.cue == nil)
    model.stop()
    #expect(model.state == nil && model.position == nil && !model.live)
  }

  @Test func navigationPauseKeepsEntryAndStopsGPS() throws {
    let model = try start()
    gps.fix(away)
    model.begin(model.at(700))
    model.pause()
    #expect(model.position == nil && model.paused && gps.stops == 1 && gps.handler == nil)
    #expect(model.cue == nil && model.target?.meters == 700)
    model.resume()
    #expect(model.cue == nil && gps.starts == 2)
    gps.fix(model.at(700).point)
    #expect(model.state?.phase == .onTrack && !model.paused)
  }

  @Test func upcomingStepReplacesOldCommand() throws {
    var road = try RoadApproach(
      points: [a, b],
      steps: [
        .init(meters: 0, text: "Rechts"), .init(meters: 300, text: "Links"),
      ])
    let point = road.matcher.match(at: 220).point
    let approach = road.follow(point, accuracy: 5)
    #expect(approach)
    #expect(road.next?.text == "Links")
    #expect(abs((road.upcoming ?? 0) - 80) < 1)
    let passed = road.follow(road.matcher.match(at: 360).point, accuracy: 5)
    #expect(passed)
    #expect(road.next == nil)
  }

  @Test func parkingOffsetDoesNotInventInstructions() throws {
    var road = try RoadApproach(points: [a, b], steps: [.init(meters: 0, text: "Los")])
    let valid = road.follow(GPXPoint(lat: 0.0004, lon: 0), accuracy: 5)
    #expect(valid && road.distanceToStart != nil && road.next == nil)
    let joined = road.follow(a, accuracy: 5)
    #expect(joined && road.distanceToStart == nil && road.next?.text == "Los")
    let lost = road.follow(GPXPoint(lat: 0.0006, lon: 0), accuracy: 5)
    #expect(!lost)
  }

  @Test func locationFailureClearsPendingInstructions() throws {
    let model = try start()
    gps.fix(away)
    model.begin(model.at(0))
    gps.handler?(.failed)
    #expect(!model.live && model.position == nil && model.start == nil && model.cue == nil)
    #expect(gps.handler == nil && model.signal != nil)
    model.demo()
    #expect(model.signal == nil && model.position != nil && !model.live)
  }

  @Test func northboundDetour() throws {
    let route = try GPXRoute(.init(name: "Nord", segments: [[a, GPXPoint(lat: 0.01, lon: 0)]]))
    let model = GPXGuidance(route: route)
    model.demo()
    model.begin(try #require(model.choices.first))
    model.detour()
    #expect(model.state?.phase == .offTrack)
  }

  @Test func noTurnAcrossSegmentGap() throws {
    let route = try GPXRoute(
      .init(name: "Lücke", segments: [[a, GPXPoint(lat: 0, lon: 0.002)], [away, b]]))
    let model = GPXGuidance(route: route)
    model.simulate(a)
    model.begin(model.at(0))
    #expect(model.cue?.contains("Lücke") == true)
  }

  @Test func reversePreservesGapsAndHeightsWithoutInventingRideTimes() throws {
    let first = GPXPoint(lat: 0, lon: 0, elevation: 52, time: gps.date)
    let last = GPXPoint(lat: 1.001, lon: 1, elevation: 171, time: gps.date.addingTimeInterval(60))
    let route = try GPXRoute(
      .init(
        name: "Zwei Teile",
        segments: [
          [first, b], [GPXPoint(lat: 1, lon: 1), last],
        ]))
    let model = GPXGuidance(route: route, gps: gps)
    let stale = model.at(0)
    model.setReversed(true)
    #expect(model.route.isSegmented && model.route.legs.count == 2)
    #expect(abs(model.route.length - route.length) < 0.001)
    #expect(model.route.legs.first?.from.elevation == 171)
    #expect(model.route.legs.last?.to.elevation == 52)
    #expect(model.route.source.segments.joined().allSatisfy { $0.time == nil })
    model.simulate(last)
    model.begin(stale)
    #expect(model.start == nil)
    model.begin(model.at(0))
    #expect(model.cue?.contains("Lücke") == true)
    model.setReversed(false)
    #expect(model.reversed)
    model.chooseAgain()
    model.setReversed(false)
    #expect(!model.reversed && model.route.legs.first?.from == first)
    #expect(gps.starts == 0)
  }

  @Test func exactBoundaryBookmarkRetainsSideAndRejectsChangedGeometry() throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appending(path: "route.json")
    let route = try GPXRoute(.init(name: "Privat", segments: [[a, b], [away, a]]))
    let marks = TourProgressStore(route: route, file: file)
    let matcher = TrackMatcher(route: route)
    let boundary = route.legs[0].end
    let before = try #require(matcher.restored(at: boundary, index: 0))
    try marks.save(before, reversed: false, live: true)
    let restored = try #require(try marks.load(reversed: false, live: true, matcher: matcher))
    #expect(restored.point == b && restored.index == 0)
    #expect(matcher.match(at: boundary).point == away)
    #expect(matcher.restored(at: boundary, index: Int.max) == nil)
    #expect(matcher.restored(at: .nan, index: 0) == nil)
    #expect(matcher.restored(at: boundary + 10, index: 0) == nil)
    let replacement = try GPXRoute(.init(name: "Privat", segments: [[a, b, away, a]]))
    let changed = TourProgressStore(route: replacement, file: file)
    #expect(
      try changed.load(reversed: false, live: true, matcher: TrackMatcher(route: replacement))
        == nil)
    let url = try #require(
      try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil).first
    )
    let data = try Data(contentsOf: url)
    let record = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
    #expect(Set(record.keys) == ["geometry", "index", "meters"])
    try Data(repeating: 0, count: 1025).write(to: url)
    #expect(throws: GPXError.read) { try marks.load(reversed: false, live: true, matcher: matcher) }
    try marks.save(nil, reversed: false, live: true)
    #expect(try marks.load(reversed: false, live: true, matcher: matcher) == nil)
  }

  @Test func simulationProgressIsSpecificToFileDirectionAndMode() async throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let rides = RideStore(folder: folder)
    let source = GPXSource(name: "Privat", segments: [[a, b]])
    let id = try await rides.saveRecording(source)
    let duplicate = try await rides.saveRecording(source)
    let route = try await rides.load(id).route
    let model = GPXGuidance(route: route, gps: gps, router: router)
    model.demo()
    model.begin(try #require(model.choices.first))
    model.simulate(model.at(1_100).point)
    model.simulate(model.at(1_121).point)
    model.detour()
    model.stop()
    let copy = GPXGuidance(route: try await rides.load(duplicate).route)
    copy.demo()
    #expect(copy.saved == nil)
    let next = GPXGuidance(route: try await rides.load(id).route, gps: gps, router: router)
    next.demo()
    #expect(abs((next.saved?.meters ?? 0) - 1_121) < 0.1)
    next.setReversed(true)
    #expect(next.saved == nil)
    next.begin(try #require(next.choices.first))
    next.chooseAgain()
    #expect(next.saved != nil)
    next.forgetProgress()
    #expect(next.saved == nil)
    next.setReversed(false)
    next.continueTour()
    #expect(next.joining && abs((next.target?.meters ?? 0) - 1_121) < 0.1)
    next.simulate(try #require(next.target?.point))
    #expect(next.state?.phase == .onTrack && router.calls == 0 && gps.starts == 0)
    next.useGPS()
    #expect(next.saved == nil)
    next.stop()
    #expect(try await rides.list().count == 2)
    try await rides.delete(id)
    try await rides.delete(duplicate)
    #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path).isEmpty)
  }

  @Test func gpsResumePinsConfirmedPointUntilExplicitRoadRequestAndArrival() async throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = GPXStore(file: folder.appending(path: "route.json"))
    let track = try GPXRoute(.init(name: "Privat", segments: [[a, b]]))
    try await store.save(track)
    let route = try #require(try await store.load())
    let model = GPXGuidance(route: route, gps: gps, router: router, now: { gps.date })
    var changed = false
    model.onGuidanceChange = { changed = true }
    model.useGPS()
    #expect(!model.background)
    gps.fix(a)
    model.begin(model.at(0))
    model.background = true
    changed = false
    gps.fix(model.at(610).point)
    #expect(changed)
    gps.fix(model.at(621).point)
    model.pause()
    #expect(abs((model.saved?.meters ?? 0) - 621) < 0.1)
    model.stop()
    #expect(!model.background)
    model.useGPS()
    gps.fix(away)
    model.begin(model.at(1_500))
    model.background = true
    model.chooseAgain()
    #expect(!model.background)
    model.continueTour()
    #expect(model.joining && abs((model.target?.meters ?? 0) - 621) < 0.1)
    #expect(router.calls == 0)
    model.directions()
    try await until { !model.routing }
    #expect(router.calls == 1 && model.road?.points.last == model.target?.point)
    gps.fix(try #require(model.target?.point))
    #expect(model.state?.phase == .onTrack && !model.joining)
    gps.fix(b)
    #expect(model.state?.phase == .arrived && model.saved == nil)
    model.demo()
    model.begin(try #require(model.choices.first))
    model.stop()
    try await store.save(track)
    model.demo()
    #expect(model.saved == nil)
  }

  @Test func canClearAllProgressWithoutGPSPermission() throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appending(path: "demo")
    let route = GPXRoute.example
    let marks = TourProgressStore(route: route, file: file)
    let reversed = try route.reversedForGuidance()
    try marks.save(TrackMatcher(route: reversed).match(at: 300), reversed: true, live: true)
    try marks.save(TrackMatcher(route: route).match(at: 400), reversed: false, live: false)
    gps.permission = .denied
    let model = GPXGuidance(route: route, gps: gps, progressFile: file)
    model.refreshProgressStatus()
    #expect(model.hasProgress)
    model.forgetAllProgress()
    #expect(!model.hasProgress && !marks.hasProgress)
    #expect(gps.requests == 0 && gps.starts == 0)
  }
}

#if OPENSAB_MAP_CHECKS && targetEnvironment(simulator)
  // Run only on request, with fixed public landmarks rather than a phone location.
  @MainActor struct RoutingIntegrationTests {
    @Test(.timeLimit(.minutes(1))) func appleRoadRoute() async throws {
      let road = try await AppleRoadRouting().calculate(
        from: GPXPoint(lat: 53.5529, lon: 10.0064),
        to: GPXPoint(lat: 53.5451, lon: 9.9669))
      #expect(road.points.count > 2)
      #expect(road.route.length > 2000)
      #expect(!road.steps.isEmpty)
      #expect(road.steps.map(\.meters) == road.steps.map(\.meters).sorted())
    }
  }
#endif
