import SABProtocol
import SABSession
import Testing

@testable import OpenSAB

/// Exercise the production session factories with an in-memory transport only.
@MainActor struct ABMirrorProjectionTests {
  private func wait(_ condition: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(5))
    while !condition(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(condition())
  }

  @Test(arguments: SessionEngine.allCases, [false, true])
  func mirrorRequiresFreshReceipt(engine: SessionEngine, simulation: Bool) async throws {
    let session = engine.makeSession(simulation: simulation)
    let bike = SimulatedBTU()
    bike.scenario = .silent
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { session.phase == .grant }
    #expect(session.mirrorPage == nil)
    bike.scenario = .pagePending
    bike.input(.grant)
    try await wait { session.sent == "Test A" }
    #expect(session.mirrorPage == nil)
    bike.receive?(.notification(.control, [2, 2, 0]))
    bike.receive?(.notification(.control, [1, 3, 0]))
    #expect(session.mirrorPage == nil)
    bike.receive?(.notification(.control, [1, 2, 0]))
    let first = try #require(session.mirrorPage)
    #expect(first.title == "Test A")
    for input in [Input.grant, .honda, .select, .back, .volumeUp, .volumeDown, .menu, .mute] {
      #expect(!session.pressMirror(input, on: first))
    }
    #expect(session.report.inputs == 0)
    #expect(session.pressMirror(.next, on: first))
    #expect(!session.pressMirror(.previous, on: first) && session.mirrorPage == nil)
    try await wait { session.sent == "Test B" }
    #expect(session.confirmed == "Test A" && session.mirrorPage == nil)
    #expect(!session.pressMirror(.next, on: first))
    bike.receive?(.notification(.control, [1, 3, 1]))
    let second = try #require(session.mirrorPage)
    #expect(second.title == "Test B" && session.lastInput == "Spiegel · NEXT")
    #expect(!session.pressMirror(.previous, on: first))
    #expect(session.pressMirror(.previous, on: second))
    try await wait { session.lastCommand == "Text #4" }
    bike.receive?(.notification(.control, [1, 4, 0]))
    #expect(session.report.inputs == 2 && session.mirrorPage?.title == "Test A")
    #expect(!session.pressMirror(.next, on: first))
    let third = try #require(session.mirrorPage)
    bike.input(.honda)
    #expect(session.mirrorPage == nil && !session.pressMirror(.next, on: third))
    bike.input(.grant)
    try await wait { session.lastCommand == "Text #5" }
    bike.receive?(.notification(.control, [1, 5, 0]))
    #expect(session.mirrorPage?.title == "Test A" && !session.pressMirror(.next, on: third))
  }

  @Test(arguments: SessionEngine.allCases)
  func pageBelongsOnlyToCurrentSession(engine: SessionEngine) async throws {
    let session = engine.makeSession(simulation: false)
    let bike = SimulatedBTU()
    let other = engine.makeSession(simulation: true)
    let peer = SimulatedBTU()
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    other.begin(peer, profile: peer.profile, vault: peer.vault)
    defer {
      session.stop()
      other.stop()
    }
    try await wait { session.mirrorPage != nil && other.mirrorPage != nil }
    let old = try #require(session.mirrorPage)
    let foreign = try #require(other.mirrorPage)
    #expect(!session.pressMirror(.next, on: foreign))
    #expect(!other.pressMirror(.next, on: old))
    bike.interrupt(.lost)
    #expect(session.mirrorPage == nil && !session.pressMirror(.next, on: old))
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    try await wait { session.mirrorPage?.title == old.title }
    #expect(!session.pressMirror(.next, on: old))
    let new = try #require(session.mirrorPage)
    bike.input(.next)
    #expect(!session.pressMirror(.next, on: new))
    try await wait { session.mirrorPage?.title == "Test B" }
    let page = try #require(session.mirrorPage)
    session.stop()
    #expect(!session.pressMirror(.previous, on: page))
    session.begin(bike, profile: bike.profile, vault: bike.vault, diagnostic: true)
    #expect(session.mirrorPage == nil && !session.pressMirror(.next, on: page))
  }
}
