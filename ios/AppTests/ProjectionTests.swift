import Foundation
import SABProtocol
import SABSession
import Testing

@testable import OpenSAB

/// Core Bluetooth may complete a write inside perform() or wait for capacity.
/// Use the same native exchange as the existing simulator, then control every callback.
@MainActor private final class TestLink: Transport {
  let bike = SimulatedBTU()
  var receive: ((Event) -> Void)? {
    didSet { bike.receive = receive }
  }
  var operations: [GATTOperation] = []
  var bootstrapCount = 0
  var holdControl = false
  var pending: GATTOperation?
  var cancellations = 0
  var closed = false
  var controls: [Bytes] {
    operations.compactMap {
      if case .write(.control, let bytes) = $0 { return bytes }
      return nil
    }
  }

  func perform(_ op: GATTOperation) {
    #expect(!closed && pending == nil)
    switch op {
    case .read, .write(.security, _):
      bootstrapCount += 1
      bike.perform(op)
    case .subscribe:
      operations.append(op)
      receive?(.done(op, []))
    case .write(.assignment, let b):
      operations.append(op)
      receive?(.done(op, []))
      if b != [3] { receive?(.notification(.assignment, [b[0], b[1], b[2], 1])) }
    case .write(.control, _):
      if holdControl {
        pending = op
        return
      }
      operations.append(op)
      receive?(.done(op, []))
    default: Issue.record("Unexpected operation")
    }
  }
  func ack(_ status: UInt8 = 0) {
    guard let bytes = controls.last else {
      Issue.record("Missing control")
      return
    }
    receive?(.notification(.control, [bytes[0], bytes[1], status]))
  }
  func cancelPendingControl() {
    pending = nil
    cancellations += 1
  }
  func close() {
    closed = true
    pending = nil
    receive = nil
    bike.close()
  }
}

@MainActor struct ProjectionTests {
  private func wait(_ done: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(6))
    while !done(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(done())
  }

  @Test func selectionAndRestoration() throws {
    let defaults = try #require(UserDefaults(suiteName: UUID().uuidString))
    let policy = ReconnectPolicy(defaults)
    defer {
      policy.stop()
      defaults.removeObject(forKey: "chosen")
    }
    let id = UUID()
    policy.select(id, diagnostic: false, engine: .kmp)
    policy.setHondaMenu(true)
    let restored = ReconnectPolicy(defaults)
    #expect(restored.engine == .kmp && restored.inHondaMenu && restored.intended == id)
    policy.stop()
    #expect(restored.engine == .swift && restored.known == id && restored.intended == nil)
    policy.select(id, diagnostic: true, engine: .kmp)
    #expect(restored.intended == nil && restored.engine == .swift)
    policy.select(id, diagnostic: false)
    defaults.removeObject(forKey: "sessionEngine")
    #expect(restored.engine == .swift)
    let radio = BluetoothController()
    radio.chooseEngine(.kmp)
    #expect(radio.engine == .swift)
    radio.diagnostic = false
    radio.chooseEngine(.kmp)
    #expect(radio.engine == .kmp)
    radio.diagnostic = true
    #expect(radio.engine == .swift)
  }

  @Test func diagnosticAndAuthenticationGate() async throws {
    let s = SessionEngine.kmp.makeSession(simulation: false)
    let link = TestLink()
    s.begin(link, profile: link.bike.profile, vault: link.bike.vault, diagnostic: true)
    #expect(s.phase == .diagnosis && s.report.engine == "Dienstprüfung")
    #expect(link.operations.isEmpty && link.bootstrapCount == 0 && !s.verified)
    s.stop()
    for scenario in [SimulatedBTU.Scenario.noKey, .rejected, .badCRC] {
      let failed = TestLink()
      failed.bike.scenario = scenario
      s.begin(failed, profile: failed.bike.profile, vault: failed.bike.vault)
      try await wait { !s.active }
      #expect(s.phase == .failed && failed.closed && failed.operations.isEmpty)
    }
    let limited = TestLink()
    var profile = limited.bike.profile
    profile.withoutResponse = 1
    s.begin(limited, profile: profile, vault: limited.bike.vault)
    try await wait { !s.active }
    #expect(s.report.reason?.contains("Schreibgrenze") == true)
    #expect(
      limited.operations == [.subscribe(.control), .subscribe(.input), .subscribe(.assignment)])
  }

  @Test func simulatedFailureText() async throws {
    for engine in SessionEngine.allCases {
      for scenario in [SimulatedBTU.Scenario.noKey, .rejected] {
        let session = engine.makeSession(simulation: true)
        let bike = SimulatedBTU()
        bike.scenario = scenario
        session.begin(bike, profile: bike.profile, vault: bike.vault)
        try await wait { !session.active }
        #expect(session.report.reason?.hasPrefix("Simulation · ") == true)
      }
    }
  }

  @Test func immediateCompletionAndRevocation() async throws {
    let s = SessionEngine.kmp.makeSession(simulation: false)
    let link = TestLink()
    var menu: [Bool] = []
    s.onHondaMenuChange = { menu.append($0) }
    s.begin(link, profile: link.bike.profile, vault: link.bike.vault)
    defer { s.stop() }
    try await wait { s.phase == .mode }
    #expect(s.verified && s.count == 27 && link.operations.count == 32)
    #expect(link.controls == [[10, 1]])
    link.ack()
    #expect(s.phase == .grant && s.confirmed == "–" && link.controls.count == 1)
    link.bike.input(.grant)
    #expect(s.sent == "Test A" && s.confirmed == "–")
    link.receive?(.notification(.control, [1, 7, 0]))
    #expect(s.confirmed == "–")
    link.ack()
    #expect(s.confirmed == "Test A")
    link.holdControl = true
    link.bike.input(.next)
    #expect(s.lastCommand == "Text #2" && link.pending != nil)
    link.bike.input(.honda)
    #expect(link.pending == nil && link.cancellations == 1 && s.phase == .returned)
    #expect(s.confirmed == "–" && s.sent == "–" && s.lastInput == "–")
    link.holdControl = false
    link.bike.input(.grant)
    link.ack()
    #expect(s.confirmed == "Test A" && s.lastCommand == "Text #4")
    #expect(menu == [false, true, false])
    #expect(s.report.inputs == 1 && !s.report.simulation && s.report.engine == "KMP")
    let exported = try JSONDecoder().decode(Report.self, from: Export(s.report).data)
    #expect(exported.engine == "KMP" && exported.entries.contains { $0.event == "control #4" })
  }

  @Test func echoGrantAndRejection() async throws {
    let s = SessionEngine.kmp.makeSession(simulation: false)
    let link = TestLink()
    s.begin(link, profile: link.bike.profile, vault: link.bike.vault)
    try await wait { s.phase == .mode }
    link.bike.input(.honda)
    link.ack()
    #expect(link.controls.count == 2 && s.phase == .mode)
    link.bike.input(.grant)
    #expect(link.controls.count == 2)
    link.ack()
    #expect(s.sent == "Test A")
    link.ack(12)
    #expect(!s.active && s.phase == .failed && link.closed)
    #expect(s.report.reason?.contains("Code 12") == true)
    #expect(link.controls.count == 3)
  }

  @Test func stopAndDisconnectDuringSetup() async throws {
    let bike = SimulatedBTU()
    let demo = SimulationDriver(bike: bike)
    demo.start()
    demo.stop()
    #expect(demo.session.phase == .stopped && bike.receive == nil)
    let s = SessionEngine.kmp.makeSession(simulation: false)
    s.begin(bike, profile: bike.profile, vault: bike.vault)
    bike.interrupt(.bluetooth)
    #expect(!s.active && bike.receive == nil)
    s.connectingToDevice()
    s.begin(bike, profile: bike.profile, vault: bike.vault)
    try await wait { s.confirmed == "Test A" }
    s.stop()
  }

  @Test func reconnectAndLateCallback() async throws {
    let s = SessionEngine.kmp.makeSession(simulation: false)
    let bike = SimulatedBTU()
    var ended: [LinkFailure?] = []
    s.onEnd = { ended.append($0) }
    s.begin(bike, profile: bike.profile, vault: bike.vault)
    try await wait { s.confirmed == "Test A" }
    let late = try #require(bike.receive)
    bike.input(.next)
    try await wait { s.confirmed == "Test B" }
    bike.input(.honda)
    bike.interrupt(.lost)
    #expect(ended == [.lost] && !s.active && !s.verified)
    s.connectingToDevice()
    s.begin(bike, profile: bike.profile, vault: bike.vault, resumeInHondaMenu: true)
    try await wait { s.phase == .returned }
    late(.notification(.input, [9]))
    late(.failure(.gatt))
    #expect(s.phase == .returned && s.active && s.lastCommand == "–")
    bike.input(.grant)
    try await wait { s.confirmed == "Test A" }
    #expect(s.lastCommand == "Text #4" && s.report.inputs == 1)
    bike.input(.next)
    try await wait { s.confirmed == "Test B" }
    #expect(s.report.inputs == 2)
    s.stop()
    #expect(ended == [.lost, nil] && bike.receive == nil)
  }
}

@MainActor private final class PopupProbe: Projection {
  let name = "Test"
  func prepare(writeLimit: Int, resumeInHondaMenu: Bool) {}
  func start(
    series: String, firmware: String?, display: Bytes, output: @escaping (ProjectionAction) -> Void
  ) {
    output(.state(ProjectionState(phase: .running)))
    output(.send(.write(.control, [2, 1])))
  }
  func receive(_ event: Event) {}
  func retry() {}
  func end(_ cause: LinkFailure?, failed: Bool) {}
}

extension ProjectionTests {
  @Test func popupBlockedOnOtherTransports() async throws {
    for simulation in [true, false] {
      let link = TestLink()
      let session = Session(simulation: simulation, projection: PopupProbe())
      session.begin(link, profile: link.bike.profile, vault: link.bike.vault)
      try await wait { !session.active }
      #expect(session.phase == .failed && link.controls.isEmpty)
      #expect(session.report.reason?.contains("Unerwarteter Schreibauftrag") == true)
    }
  }
}
