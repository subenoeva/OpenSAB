import AVFAudio
import Foundation
import SABProtocol
import SABSession
import Testing

@testable import OpenSAB

struct MediaTraceTests {
  @Test(arguments: [-501, -500, -120, 0, 100, 500, 501])
  func window(_ offset: Int) {
    var trace = MediaTrace(source: .motorcycle, volume: 12)
    if offset < 0 { trace.volume(18, at: 1000 + offset) }
    trace.record(.volumeUp, at: 1000)
    if offset >= 0 { trace.volume(18, at: 1000 + offset) }
    trace.finish(.manual, at: 2000)
    #expect(trace.pairs.map(\.offsetMS) == (abs(offset) <= 500 ? [offset] : []))
  }

  @Test func separatesVolumeDirectionsFromOtherKeys() {
    var trace = MediaTrace(source: .motorcycle, volume: 12)
    for (index, key) in [Input.volumeUp, .volumeDown, .volumeDown, .volumeUp, .previous, .mute]
      .enumerated()
    {
      trace.record(key, at: index * 2000)
      trace.volume(index.isMultiple(of: 2) ? 18 : 12, at: index * 2000 + 100)
    }
    trace.finish(.manual, at: 12000)
    #expect(
      trace.pairs.map(\.direction) == [
        .matching, .matching, .opposite, .opposite, .otherKey, .otherKey,
      ])
  }

  @Test func boundariesAndAmbiguity() {
    var trace = MediaTrace(source: .motorcycle, volume: 12)
    trace.record(.next, at: 10)
    trace.mark(.hold, at: 20)
    trace.volume(18, at: 30)
    trace.record(.honda, at: 40)
    trace.record(.previous, at: 50)
    trace.record(.grant, at: 60)
    trace.volume(24, at: 70)
    trace.record(.volumeUp, at: 1000)
    trace.volume(30, at: 1010)
    trace.volume(36, at: 1020)
    trace.record(.volumeDown, at: 2000)
    trace.volume(30, at: 2100)
    trace.record(.volumeDown, at: 2200)
    trace.record(.volumeUp, at: 3000)
    trace.volume(36, at: 3100)
    trace.finish(.route, at: 3150)
    #expect(trace.buttons == 6 && trace.changes == 6)
    #expect(trace.entries.compactMap(\.repeatMS) == [200])
    #expect(trace.pairs.isEmpty)
    #expect(MediaTrace.example.pairs.map(\.offsetMS) == [85])
  }

  @Test func controlExcludesCoincidentKeysUntilNextMarker() {
    var trace = MediaTrace(source: .motorcycle, volume: 12)
    trace.mark(.control, at: 20)
    trace.record(.grant, at: 25)
    trace.record(.volumeUp, at: 40)
    trace.volume(18, at: 65)
    trace.mark(.brief, at: 2000)
    trace.record(.volumeDown, at: 2100)
    trace.volume(12, at: 2200)
    trace.finish(.manual, at: 3000)
    #expect(trace.pairs.map(\.offsetMS) == [100])
    #expect(trace.buttons == 2 && trace.changes == 2)
  }

  @MainActor @Test func backgroundAudioNotifications() async throws {
    let center = NotificationCenter()
    let monitor = MediaDiagnostics(notifications: center, route: { nil }, volume: { 0.2 })
    await monitor.start()
    await Task.detached {
      center.post(name: AVAudioSession.routeChangeNotification, object: nil)
    }.value
    for _ in 0..<100 where monitor.running { try await Task.sleep(for: .milliseconds(5)) }
    #expect(monitor.trace?.end == .route)
    monitor.clear()
    await monitor.start()
    await Task.detached {
      center.post(name: AVAudioSession.mediaServicesWereLostNotification, object: nil)
    }.value
    for _ in 0..<100 where monitor.running { try await Task.sleep(for: .milliseconds(5)) }
    #expect(monitor.trace?.end == .interrupted)
  }

  @Test func boundedAndImmutable() {
    var trace = MediaTrace(source: .phone, volume: 30)
    trace.record(.select, at: 1)
    for value in [-1, 101, 30] { trace.volume(value, at: 10) }
    trace.volume(50, at: -1)
    #expect(trace.entries.count == 1)
    for i in 1...300 { trace.volume(i % 2, at: i) }
    trace.finish(.manual, at: 900)
    #expect(trace.entries.count == 256 && trace.durationMS == 255 && trace.end == .limit)
    var timed = MediaTrace(source: .motorcycle, volume: 30)
    timed.record(.volumeUp, at: 120000)
    timed.volume(58, at: 10)
    #expect(timed.end == .timeout && timed.buttons == 0 && timed.level == 30)
  }

  @MainActor private final class Fixture {
    var time: TimeInterval = 10
    var route: HelmetRoute? = HelmetRoute(kind: .bluetooth, name: "private-name", id: "private-id")
    var volume: Float = 0.21
    func make() -> MediaDiagnostics {
      MediaDiagnostics(now: { self.time }, route: { self.route }, volume: { self.volume })
    }
  }

  @MainActor @Test func cancellationDuringActivation() async throws {
    var paused: CheckedContinuation<Void, Never>?
    var released = 0
    let monitor = MediaDiagnostics(
      volume: { 0.4 },
      acquireAudio: {
        await withCheckedContinuation { paused = $0 }
        return { released += 1 }
      })
    let start = Task { await monitor.start() }
    let timeout = ContinuousClock.now.advanced(by: .seconds(3))
    while paused == nil && ContinuousClock.now < timeout { await Task.yield() }
    let resume = try #require(paused)
    #expect(monitor.starting && !monitor.running)
    monitor.example()
    monitor.stop(.inactive)
    resume.resume()
    await start.value
    #expect(!monitor.starting && monitor.trace == nil && released == 1)
  }

  @MainActor @Test func audioOnlyDuringExplicitCapture() async {
    var acquired = 0
    var released = 0
    let monitor = MediaDiagnostics(
      route: { nil }, volume: { 0.3 },
      acquireAudio: {
        acquired += 1
        return { released += 1 }
      })
    monitor.example()
    await monitor.start()
    monitor.clear()
    await monitor.start(session: Session(simulation: true))
    #expect(acquired == 0)
    await monitor.start()
    await monitor.start()
    #expect(acquired == 1 && released == 0)
    monitor.stop(.inactive)
    monitor.stop()
    #expect(released == 1)
    monitor.clear()
    await monitor.start()
    for _ in 0..<MediaTrace.limit { monitor.mark(.control) }
    #expect(acquired == 2 && released == 2 && monitor.trace?.end == .limit)
    let invalid = MediaDiagnostics(volume: { .nan }, acquireAudio: { { released += 1 } })
    await invalid.start()
    #expect(invalid.trace == nil && released == 3)
    let denied = MediaDiagnostics(volume: { 0.5 }, acquireAudio: { throw CancellationError() })
    await denied.start()
    #expect(denied.trace == nil)
  }

  @MainActor @Test func phoneLifecycleAndPrivacy() async throws {
    let f = Fixture()
    let monitor = f.make()
    await monitor.start(session: Session(simulation: true))
    #expect(monitor.trace == nil)
    await monitor.start()
    monitor.disconnected()
    monitor.clear()
    monitor.example()
    f.time += 1
    monitor.mark(.control)
    f.volume = 0.273
    monitor.sample()
    monitor.sample()
    #expect(monitor.trace?.level == 27 && monitor.trace?.changes == 1)
    f.time += 1
    f.volume = 0.9
    f.route = HelmetRoute(kind: .bluetooth, name: "private-name", id: "other")
    monitor.sample()
    await monitor.start()
    let trace = try #require(monitor.trace)
    #expect(trace.end == .route && trace.level == 27 && trace.durationMS == 2000)
    let bytes = try Export(trace).data
    let json = String(decoding: bytes, as: UTF8.self)
    #expect(
      !json.contains("private") && !json.contains("other") && json.contains("Bluetooth-Audio"))
    let value = try #require(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
    #expect(value["source"] as? String == "phone" && value["engine"] == nil)
    monitor.clear()
    await monitor.start()
    f.time += 120
    monitor.sample()
    #expect(monitor.trace?.end == .timeout)
    monitor.clear()
    await monitor.start()
    monitor.stop(.inactive)
    #expect(monitor.trace?.end == .inactive)
  }

  @MainActor @Test(arguments: SessionEngine.allCases)
  func integration(engine: SessionEngine) async throws {
    let f = Fixture()
    let monitor = f.make()
    let session = engine.makeSession(simulation: false)
    let bike = SimulatedBTU()
    session.onEnd = { _ in monitor.disconnected() }
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    let deadline = ContinuousClock.now.advanced(by: .seconds(5))
    while session.mirrorPage == nil && ContinuousClock.now < deadline {
      try await Task.sleep(for: .milliseconds(5))
    }
    try #require(session.mirrorPage != nil)
    // A reconnect can reuse the same Session during asynchronous audio activation.
    var paused: CheckedContinuation<Void, Never>?
    var restored = false
    let pending = MediaDiagnostics(
      volume: { 0.4 },
      acquireAudio: {
        await withCheckedContinuation { paused = $0 }
        return { restored = true }
      })
    let start = Task { await pending.start(session: session, engine: engine) }
    let timeout = ContinuousClock.now.advanced(by: .seconds(3))
    while paused == nil && ContinuousClock.now < timeout { await Task.yield() }
    let resume = try #require(paused)
    pending.disconnected()
    resume.resume()
    await start.value
    #expect(pending.trace == nil && restored && session.onFunctionNotification == nil)
    await monitor.start(session: session, engine: engine)
    let stale = try #require(session.onFunctionNotification)
    f.time += 1
    bike.input(.volumeUp)
    f.time += 0.112
    f.volume = 0.27
    monitor.sample()
    bike.interrupt(.lost)
    let trace = try #require(monitor.trace)
    #expect(trace.end == .disconnected && trace.engine == engine.rawValue)
    #expect(trace.entries.compactMap(\.code) == [5])
    #expect(trace.pairs.map(\.offsetMS) == [112])
    #expect(session.onFunctionNotification == nil)
    monitor.clear()
    await monitor.start()
    stale(.next)
    #expect(monitor.trace?.entries.count == 1)
    monitor.stop()
  }
}
