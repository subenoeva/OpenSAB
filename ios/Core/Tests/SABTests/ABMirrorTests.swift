import SABProtocol
import Testing

@testable import SABSession

@MainActor struct ABMirrorTests {
  private func wait(_ condition: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(5))
    while !condition(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(condition())
  }

  @Test func onlyTwoInputsAndExistingABFramesAreAllowed() async throws {
    let session = Session(simulation: true)
    let bike = SimulatedBTU()
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { session.mirrorPage != nil }
    let first = try #require(session.mirrorPage)
    let start = bike.operations.count
    #expect(first.title == "Test A")
    #expect(ABMirrorPage(title: "Test C") == nil)
    let fake = try #require(ABMirrorPage(title: "Test A"))
    #expect(!session.pressMirror(.next, on: fake))
    for input in [Input.select, .back, .volumeUp, .volumeDown, .menu, .mute, .grant, .honda] {
      #expect(!session.pressMirror(input, on: first))
    }
    #expect(bike.operations.count == start && session.report.inputs == 0)
    #expect(session.pressMirror(.next, on: first))
    #expect(session.mirrorPage == nil && !session.pressMirror(.previous, on: first))
    try await wait { session.mirrorPage?.title == "Test B" }
    let second = try #require(session.mirrorPage)
    #expect(!session.pressMirror(.next, on: first))
    #expect(session.pressMirror(.previous, on: second))
    try await wait { session.mirrorPage?.title == "Test A" }
    #expect(!session.pressMirror(.next, on: first))
    #expect(session.report.inputs == 2 && session.lastInput == "Spiegel · PREVIOUS")
    let policy = VehicleFramePolicy(series: session.series, firmware: session.firmware, color: true)
    let b = try policy.page("OpenSAB iOS", "Test B").encode(3)
    let a = try policy.page("OpenSAB iOS", "Test A").encode(4)
    #expect(Array(bike.operations.dropFirst(start)) == [.write(.control, b), .write(.control, a)])
  }

  @Test func pendingPageAndRevocationInvalidateMirror() async throws {
    let session = Session(simulation: false)
    let bike = SimulatedBTU()
    bike.scenario = .pagePending
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { session.sent == "Test A" }
    #expect(session.mirrorPage == nil)
    bike.receive?(.notification(.control, [1, 3, 0]))
    #expect(session.mirrorPage == nil)
    bike.receive?(.notification(.control, [1, 2, 0]))
    let token = try #require(session.mirrorPage)
    bike.input(.next)
    #expect(!session.pressMirror(.next, on: token))
    try await wait { session.sent == "Test B" }
    #expect(!session.pressMirror(.next, on: token))
    bike.input(.honda)
    bike.receive?(.notification(.control, [1, 3, 0]))
    #expect(session.mirrorPage == nil && !session.pressMirror(.previous, on: token))
    bike.input(.grant)
    try await wait { session.lastCommand == "Text #4" }
    bike.receive?(.notification(.control, [1, 4, 12]))
    #expect(!session.active && session.mirrorPage == nil)
  }
}
