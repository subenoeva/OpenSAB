import SABProtocol
import SABSession
import Testing

@testable import OpenSAB

/// Exercise both session engines without a radio or a real media player.
@MainActor struct MediaInputTests {
  private func wait(_ condition: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(5))
    while !condition(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(condition())
  }

  @Test(arguments: SessionEngine.allCases)
  func observesTransportBeforeDisplayGating(engine: SessionEngine) async throws {
    let session = engine.makeSession(simulation: false)
    let bike = SimulatedBTU()
    bike.scenario = .silent
    var observed: [Input] = []
    session.onFunctionNotification = { observed.append($0) }
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    bike.input(.mute)
    #expect(!session.verified && observed.isEmpty)

    // Capture the actual assignment writes acknowledged by the simulator.
    let deliver = try #require(bike.receive)
    var records: [Bytes] = []
    bike.receive = { event in
      if case .done(.write(.assignment, let bytes), _) = event { records.append(bytes) }
      deliver(event)
    }
    try await wait { session.phase == .grant }
    let standard = try Assignment.standard()
    #expect(records == standard)
    let hid: [Bytes] = [
      [1, 0, 1, 5, 1, 7, 0x80, 0],
      [1, 0, 2, 6, 1, 7, 0x81, 0],
    ]
    #expect(Array(records.prefix(2)) == hid)
    #expect(observed == [.honda])  // Initial subscription snapshot.
    let invalidSamples: [Bytes] = [[], [0], [11], [255], [5, 0], [0x80], [0x81]]
    for invalid in invalidSamples {
      bike.receive?(.notification(.input, invalid))
    }
    bike.receive?(.notification(.control, [5]))
    bike.receive?(.notification(.assignment, [6]))
    #expect(observed == [.honda])

    let keys: [Input] = [.previous, .next, .back, .select, .volumeUp, .volumeDown, .mute, .menu]
    for key in keys { bike.input(key) }
    #expect(observed == [.honda] + keys)
    #expect(session.phase == .grant && session.report.inputs == 0)
    bike.input(.grant)
    try await wait { session.mirrorPage != nil }
    bike.input(.volumeUp)
    bike.input(.volumeUp)
    bike.input(.volumeDown)
    bike.input(.honda)
    bike.input(.mute)
    #expect(
      observed == [.honda] + keys + [.grant, .volumeUp, .volumeUp, .volumeDown, .honda, .mute])
    #expect(session.phase == .returned && session.report.inputs == 3)
  }

  @Test(arguments: SessionEngine.allCases)
  func ignoresMirrorOldConnectionAndDiscoveryOnly(engine: SessionEngine) async throws {
    let session = engine.makeSession(simulation: false)
    let bike = SimulatedBTU()
    var observed: [Input] = []
    session.onFunctionNotification = { observed.append($0) }
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { session.mirrorPage != nil }
    let old = try #require(bike.receive)
    let page = try #require(session.mirrorPage)
    observed.removeAll()
    #expect(session.pressMirror(.next, on: page))
    try await wait { session.confirmed == "Test B" }
    #expect(observed.isEmpty)
    bike.input(.previous)
    #expect(observed == [.previous])
    bike.interrupt(.lost)
    old(.notification(.input, [5]))
    #expect(observed == [.previous])

    session.begin(bike, profile: bike.profile, vault: bike.vault)
    try await wait { session.mirrorPage != nil }
    observed.removeAll()
    old(.notification(.input, [5]))
    bike.input(.volumeDown)
    #expect(observed == [.volumeDown])
    session.begin(bike, profile: bike.profile, vault: bike.vault, diagnostic: true)
    bike.input(.volumeUp)
    #expect(session.phase == .diagnosis && observed == [.volumeDown])
  }

  @Test(arguments: SessionEngine.allCases)
  func stoppingInObserverDoesNotDispatchStaleInput(engine: SessionEngine) async throws {
    let session = engine.makeSession(simulation: false)
    let bike = SimulatedBTU()
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { session.mirrorPage != nil }
    session.onFunctionNotification = { [weak session] _ in session?.stop() }
    bike.input(.next)
    #expect(session.phase == .stopped && session.report.inputs == 0)
  }
}
