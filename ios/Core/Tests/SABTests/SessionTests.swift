import Foundation
import SABProtocol
import Testing

@testable import SABSession

@MainActor struct SessionTests {
  let s = Session(simulation: true)
  let b = SimulatedBTU()
  func run(_ scenario: SimulatedBTU.Scenario = .normal) {
    b.scenario = scenario
    s.begin(b, profile: b.profile, vault: b.vault)
  }
  func wait(_ condition: () -> Bool, seconds: Int = 3) async throws {
    let until = ContinuousClock.now.advanced(by: .seconds(seconds))
    while !condition() && ContinuousClock.now < until {
      try await Task.sleep(for: .milliseconds(5))
    }
    try #require(condition(), "Phase \(s.phase.rawValue)")
  }
  @Test func fullCycle() async throws {
    run()
    try await wait { s.confirmed == "Test A" }
    #expect(s.phase == .running && s.verified)
    #expect(s.report.entries.contains { $0.code == 10 && $0.event == "Honda-Menü vor Freigabe" })
    let frames = b.operations.compactMap {
      if case .write(.control, let bytes) = $0 { return hex(bytes) }
      return nil
    }
    #expect(frames == ["0A01", "01020C0B4F70656E53414220694F5300020100000100065465737420410000"])
    #expect(s.count == 27 && s.series == "0536" && s.firmware == "10.01")
    #expect(
      b.operations.compactMap {
        if case .subscribe(let c) = $0 { return c }
        return nil
      } == [Channel.control, .input, .assignment])
    let packets = b.operations.compactMap {
      if case .write(.assignment, let bytes) = $0 { return bytes }
      return nil
    }
    #expect(try packets == Assignment.standard())
    for i in 1...10 {
      b.input(i % 2 == 1 ? .next : .previous)
      try await wait { s.confirmed == (i % 2 == 1 ? "Test B" : "Test A") }
    }
    #expect(s.report.inputs == 10)
    let json = String(decoding: try JSONEncoder().encode(s.report), as: UTF8.self)
    for excluded in [
      hex(Bytes(0..<16)), Channel.control.rawValue, "0536", "10.01", "modulus", "secret", "payload",
    ] {
      #expect(!json.contains(excluded))
    }
    b.input(.honda)
    b.input(.next)
    #expect(s.phase == .returned && s.confirmed == "–" && s.active && s.verified)
    s.stop()
    run(.early)
    try await wait { s.confirmed == "Test A" }
    #expect(
      !b.operations.contains {
        if case .write(.security, let p) = $0 { return p.count == 129 }
        return false
      })
    s.stop()
    #expect(s.phase == .stopped && !s.verified)
  }
  @Test(arguments: [
    SimulatedBTU.Scenario.noKey, .short, .badCRC, .rejected, .invalid, .noSubscription, .denied,
    .stalled, .noReceipt,
  ])
  func rejected(_ scenario: SimulatedBTU.Scenario) async throws {
    run(scenario)
    if scenario == .stalled {
      // The third assignment is the stalled one. The count survives transport cleanup.
      try await wait { s.count >= 2 }
    }
    if scenario == .noReceipt {
      // Session setup is independent of the two-second response deadline.
      try await wait { s.lastCommand == "Modus #1" }
    }
    try await wait { s.phase == .failed }
    #expect(!s.active && s.sent == "–" && s.report.reason != nil)
    if scenario == .noReceipt {
      #expect(s.report.reason == "Zeitüberschreitung · control #1")
    }
    if scenario == .stalled {
      #expect(s.report.reason == "Zeitüberschreitung · assignment #3")
    }
    if scenario == .denied || scenario == .stalled {
      #expect(s.count == 26)
      #expect(s.report.entries.contains { $0.event == "Abschluss gesendet" })
      #expect(!s.report.entries.contains { $0.phase == Session.Phase.mode.rawValue })
    }
    if [.noKey, .short, .badCRC, .rejected, .invalid].contains(scenario) {
      #expect(b.vault.value == nil)
      #expect(!s.report.entries.contains { $0.phase == Session.Phase.assignment.rawValue })
    }
  }
  @Test func retryThenDisconnect() async throws {
    run(.retry)
    try await wait { s.confirmed == "Test A" }
    for _ in 1...3 {
      b.interrupt(.lost)
      #expect(!s.active && s.confirmed == "–")
      s.connectingToDevice()
      run()
      try await wait { s.confirmed == "Test A" }
    }
    #expect(s.report.entries.filter { $0.event == LinkFailure.lost.rawValue }.count == 3)
    #expect(s.report.entries.map(\.ms) == s.report.entries.map(\.ms).sorted())
    b.interrupt(.bluetooth)
    #expect(s.report.reason == LinkFailure.bluetooth.rawValue)
  }
  @Test func noGrant() async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    #expect(s.sent == "–")
    b.input(.next)
    #expect(s.report.entries.contains { $0.event == "Eingang vor Displayfreigabe · NEXT" })
    s.expired()
    try await wait { s.phase == .grant }
    #expect(b.operations.filter { $0.channel == .control }.count == 3)
    s.expired()
    #expect(s.active && s.verified && s.report.inputs == 0 && s.count == 27)
    #expect(s.grantHint == .retryAvailable && s.sent == "–" && s.report.reason == nil)
    let before = b.operations.count
    b.input(.honda)
    s.expired()
    #expect(b.operations.count == before)
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    #expect(s.grantHint == nil)
    s.stop()
  }
  @Test func manualRetryIsSingleAndRequiresNewGrant() async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    s.retryDisplayRequest()
    #expect(s.phase == .grant && s.lastCommand == "Modus #1")
    s.expired()
    try await wait { s.phase == .grant }
    s.expired()
    let before = b.operations.count
    s.retryDisplayRequest()
    s.retryDisplayRequest()
    try await wait { s.phase == .grant }
    #expect(b.operations.count == before + 1 && s.lastCommand == "Modus #3")
    #expect(s.grantHint == nil && s.sent == "–")
    s.retryDisplayRequest()
    s.expired()
    #expect(s.grantHint == .retryAvailable && b.operations.count == before + 1)
    s.retryDisplayRequest()
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    #expect(!s.report.entries.contains { $0.event == "control #4" })
    #expect(s.lastCommand == "Text #5" && s.grantHint == nil)
    b.input(.honda)
    s.retryDisplayRequest()
    #expect(s.phase == .returned && b.operations.count == before + 3)
    s.stop()
  }
  @Test(arguments: [true, false])
  func retryCannotOutliveConnectionOrMissingReceipt(disconnect: Bool) async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    s.expired()
    try await wait { s.phase == .grant }
    s.expired()
    if disconnect {
      b.interrupt(.lost)
    } else {
      b.scenario = .noReceipt
      s.retryDisplayRequest()
      try await wait { s.lastCommand == "Modus #3" }
      s.expired()
    }
    s.retryDisplayRequest()
    #expect(!s.active && s.phase == .failed && s.grantHint == nil && b.operations.isEmpty)
  }
  @Test func hondaEchoBeforeReceipt() async throws {
    run(.noReceipt)
    try await wait { s.lastCommand == "Modus #1" }
    b.input(.honda)
    #expect(b.operations.filter { $0.channel == .control }.count == 2)  // Subscribe + request
    b.receive?(.notification(.control, [10, 1, 1]))
    try await wait { s.lastCommand == "Modus #2" }
    b.input(.honda)
    b.receive?(.notification(.control, [10, 2, 1]))
    #expect(s.phase == .grant && s.sent == "–")
    b.input(.honda)
    #expect(b.operations.filter { $0.channel == .control }.count == 3)
    b.input(.grant)
    try await wait { s.sent == "Test A" }
    b.receive?(.notification(.control, [1, 3, 1]))
    #expect(s.confirmed == "Test A" && s.report.inputs == 0)
    b.input(.honda)
    b.input(.honda)
    #expect(s.phase == .returned && b.operations.filter { $0.channel == .control }.count == 4)
    s.stop()
  }
  @Test func earlyGrantBeatsHondaEcho() async throws {
    run(.noReceipt)
    try await wait { s.lastCommand == "Modus #1" }
    b.input(.honda)
    b.input(.grant)
    #expect(s.sent == "–")
    b.receive?(.notification(.control, [10, 1, 1]))
    try await wait { s.sent == "Test A" }
    #expect(s.lastCommand == "Text #2" && s.grantHint == nil)
    s.stop()
  }
  @Test func grantDuringQueuedRetry() async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    s.expired()
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    #expect(!s.report.entries.contains { $0.event == "control #2" })
    #expect(s.lastCommand == "Text #3" && s.grantHint == nil)
    s.stop()
  }
  @Test func delayedGrantHint() async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    #expect(s.grantHint == nil)
    let before = b.operations.count
    try await wait({ s.grantHint == .automatic }, seconds: 4)
    #expect(s.sent == "–" && b.operations.count == before)
    let ack = try #require(s.report.entries.first { $0.event == "control #1" })
    let hint = try #require(s.report.entries.last)
    #expect(hint.ms - ack.ms >= 3000)
    s.expired()
    try await wait { s.phase == .grant }
    #expect(s.grantHint == .automatic && s.sent == "–")
    try await wait { s.grantHint == .steeringPad }
    #expect(s.sent == "–")
    b.input(.grant)
    #expect(s.grantHint == nil)
    try await wait { s.confirmed == "Test A" }
    b.input(.honda)
    #expect(s.grantHint == nil && s.phase == .returned)
    s.stop()
  }
  @Test func grantHintCancelledOnReconnect() async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    b.interrupt(.lost)
    s.connectingToDevice()
    run()
    try await wait { s.confirmed == "Test A" }
    try await Task.sleep(for: .milliseconds(3100))
    #expect(s.grantHint == nil)
    #expect(!s.report.entries.contains { $0.event.contains("3 s noch ausstehend") })
    s.stop()
  }
  @Test func initialHondaThenReturn() async throws {
    run(.silent)
    try await wait { s.phase == .grant }
    b.input(.honda)
    #expect(s.active && s.sent == "–")
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    b.input(.honda)
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    #expect(s.active && s.phase == .running)
    s.stop()
  }
  @Test func recordedMenuCycle() async throws {
    var disconnects = 0
    s.onEnd = { _ in disconnects += 1 }
    run(.silent)
    try await wait { s.phase == .grant }
    s.expired()
    try await wait { s.phase == .grant }
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    // Recorded order on the CB650R, without the pauses between button presses.
    var inputs: [Input] = [.next, .next, .next, .next, .previous, .previous, .next, .next]
    for _ in 0..<10 { inputs += [.previous, .next] }
    inputs += [.back, .menu, .previous, .previous, .previous]
    for input in inputs {
      let before = s.confirmed
      b.input(input)
      if input == .previous || input == .next {
        try await wait { s.confirmed == (before == "Test B" ? "Test A" : "Test B") }
      } else {
        #expect(s.confirmed == before && s.sent == before)
      }
    }
    #expect(s.report.inputs == 33 && s.lastCommand == "Text #34")
    let before = b.operations.count
    b.input(.honda)
    b.input(.honda)
    b.input(.next)
    s.expired()
    #expect(s.phase == .returned && s.active && s.verified && s.count == 27)
    #expect(s.report.inputs == 33 && s.report.reason == nil && b.operations.count == before)
    #expect(s.confirmed == "–" && s.sent == "–" && s.lastInput == "–")
    for _ in 0..<3 {
      b.input(.grant)
      b.input(.grant)
      try await wait { s.confirmed == "Test A" }
      b.input(.previous)
      try await wait { s.confirmed == "Test B" }
      b.input(.honda)
    }
    #expect(b.operations.count == before + 6 && disconnects == 0)
    #expect(
      b.operations.suffix(6).allSatisfy {
        if case .write(.control, let bytes) = $0 { return bytes.first == 1 }
        return false
      })
    s.stop()
    b.input(.grant)
    #expect(disconnects == 1 && !s.active)
  }
  @Test func returnBeforeReceipt() async throws {
    run(.pagePending)
    try await wait { s.sent == "Test A" }
    b.input(.honda)
    b.receive?(.notification(.control, [1, 2, 12]))
    s.expired()
    #expect(s.phase == .returned && s.verified)
    b.input(.grant)
    try await wait { s.sent == "Test A" }
    b.receive?(.notification(.control, [1, 2, 1]))
    #expect(s.confirmed == "–")
    b.receive?(.notification(.control, [1, 3, 1]))
    #expect(s.confirmed == "Test A")
    s.stop()
  }
  @Test func returnBeforeWriteCapacity() async throws {
    run()
    try await wait { s.confirmed == "Test A" }
    b.input(.next)
    b.input(.honda)
    try await Task.sleep(for: .milliseconds(20))
    #expect(s.phase == .returned && s.sent == "–")
    #expect(!s.report.entries.contains { $0.event == "Gesendet · Test B" })
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    s.stop()
  }
  @Test func reconnectWhileInHondaMenu() async throws {
    var paused = false
    s.onHondaMenuChange = { paused = $0 }
    run()
    try await wait { s.confirmed == "Test A" }
    b.input(.honda)
    b.interrupt(.lost)
    #expect(paused && !s.active)
    s.connectingToDevice()
    s.begin(b, profile: b.profile, vault: b.vault, resumeInHondaMenu: paused)
    try await wait { s.phase == .returned }
    #expect(s.verified && s.active && s.count == 27)
    #expect(s.report.entries.last?.code == nil)
    #expect(
      !b.operations.contains {
        if case .write(.control, _) = $0 { return true }
        return false
      })
    b.input(.grant)
    try await wait { s.confirmed == "Test A" }
    #expect(!paused)
    s.stop()
  }
  @Test func stale() async throws {
    run(.pagePending)
    try await wait { s.sent == "Test A" }
    let old = try #require(b.receive)
    b.input(.honda)
    run(.pagePending)
    try await wait { s.sent == "Test A" }
    let receipt = Event.notification(.control, [1, 4, 1])
    old(receipt)
    old(.notification(.input, [10]))
    b.receive?(.notification(.control, [10, 4, 1]))
    b.receive?(.notification(.control, [1, 3, 1]))
    #expect(s.active && s.confirmed == "–")
    b.receive?(receipt)
    #expect(s.confirmed == "Test A")
    s.stop()
  }
  @Test func diagnostics() async throws {
    s.begin(b, profile: b.profile, vault: b.vault, diagnostic: true)
    #expect(s.phase == .diagnosis && b.operations.isEmpty)
    s.stop()
    var p = b.profile
    p.properties[.assignment] = [.send]
    s.begin(b, profile: p, vault: b.vault)
    #expect(s.report.reason?.contains("Abo") == true)
    p = b.profile
    p.services.remove(.vehicle)
    s.begin(b, profile: p, vault: b.vault)
    #expect(s.report.reason?.contains("Vehicle Info") == true)
    p = b.profile
    p.withResponse = 128
    s.begin(b, profile: p, vault: b.vault)
    try await wait { !s.active }
    #expect(s.report.reason?.contains("128 Byte") == true)
    p = b.profile
    p.withoutResponse = 20
    s.begin(b, profile: p, vault: b.vault)
    try await wait { !s.active }
    #expect(s.report.reason?.contains("20 Byte") == true)
  }
  @Test func cancel() async throws {
    run()
    s.stop()
    try await Task.sleep(for: .milliseconds(100))
    #expect(s.phase == .stopped && b.vault.value == nil && b.operations.isEmpty)
  }
  @Test func blockedWrite() async throws {
    run(.busy)
    try await wait { s.phase == .assignment }
    try await wait({ !s.active }, seconds: 7)
    #expect(s.report.reason?.contains("Zeitüberschreitung") == true)
  }

  @Test func earlyDisconnect() {
    s.connectingToDevice()
    s.connectionFailed(.pairing)
    #expect(s.report.reason == LinkFailure.pairing.rawValue)
    s.connectingToDevice()
    s.cancelConnection()
    #expect(s.phase == .stopped && s.report.entries.count == 4)
    #expect(s.report.reason == "Manuell getrennt")
  }
  @Test func storedKeyRejected() async throws {
    run()
    try await wait { s.confirmed == "Test A" }
    s.stop()
    let saved = b.vault.value
    run(.rejected)
    try await wait { s.phase == .failed }
    let unchanged = saved != nil && b.vault.value == saved
    #expect(unchanged)
    #expect(!s.verified && s.count == 0)
  }
  @Test func inputsDuringWrite() async throws {
    run(.pagePending)
    try await wait { s.sent == "Test A" }
    b.input(.next)
    b.input(.previous)
    #expect(s.confirmed == "–" && s.sent == "Test A" && s.report.inputs == 2)
    b.receive?(.notification(.control, [1, 2, 12, 4]))
    #expect(!s.active && s.report.reason?.contains("Position 4") == true)
  }
  @Test func optionalFirmware() async throws {
    var p = b.profile
    p.services.remove(.firmware)
    p.properties.removeValue(forKey: .firmware)
    s.begin(b, profile: p, vault: b.vault)
    try await wait { s.confirmed == "Test A" }
    #expect(s.firmware == nil)
    #expect(!b.operations.contains(.read(.firmware)))
    s.stop()
  }
}
