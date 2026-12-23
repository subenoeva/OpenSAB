import Foundation
import SABProtocol
import SABReceipt

// Only Swift drives SimulatedBTU. The shadow session cannot write anything.
@MainActor
private final class Comparison: Transport {
  let native = Session(simulation: true)
  let shadow = SabSession(diagnostic: false, writeLimit: 244, resumeInHondaMenu: false)
  let simulator = SimulatedBTU()
  var receive: ((Event) -> Void)?
  private var sent: SessionOperation?
  private var checked: [GATTOperation] = []

  private func packet(_ bytes: Bytes) -> KotlinByteArray {
    let data = KotlinByteArray(size: Int32(bytes.count))
    for (i, byte) in bytes.enumerated() {
      data.set(index: Int32(i), value: Int8(bitPattern: byte))
    }
    return data
  }

  func perform(_ operation: GATTOperation) {
    switch operation {
    case .read(.series):
      precondition(native.verified && shadow.pending?.kind == .authenticate)
      shadow.authenticated(operation: shadow.pending!)
    case .read, .write(.security, _): break
    default:
      if operation == .subscribe(.control) {
        shadow.profileRead(
          operation: shadow.pending!, series: native.series, firmware: native.firmware,
          display: packet(native.display))
      }
      guard let pending = shadow.pending else {
        fatalError("Missing KMP operation for \(operation.channel)")
      }
      let payload = pending.payload.map { array in
        (0..<array.size).map { UInt8(bitPattern: array.get(index: $0)) }
      }
      let expected: GATTOperation
      switch pending.kind {
      case .subscribeControl: expected = .subscribe(.control)
      case .subscribeInput: expected = .subscribe(.input)
      case .subscribeAssignment: expected = .subscribe(.assignment)
      case .writeAssignment, .endAssignment: expected = .write(.assignment, payload!)
      case .requestMode, .writePage: expected = .write(.control, payload!)
      default: fatalError("Unexpected KMP operation \(pending.kind)")
      }
      precondition(expected == operation && sent == nil, "Diverged at \(pending.kind)")
      checked.append(operation)
      sent = pending
    }
    simulator.perform(operation)
  }

  private func received(_ event: Event) {
    switch event {
    case .done:
      if let sent {
        self.sent = nil
        shadow.completed(operation: sent)
      }
    case .notification(.input, let bytes):
      _ = shadow.input(payload: packet(bytes))
    case .notification(let channel, let bytes):
      precondition(channel == .assignment || channel == .control)
      shadow.reply(channel: channel == .control ? .control : .assignment, payload: packet(bytes))
    case .failure:
      if let op = shadow.pending { shadow.operationFailed(operation: op) }
    }
    receive?(event)
    // Both sides have armed their reply timers. Avoid racing Swift's 300 ms deadline
    // with an async poll on a loaded simulator.
    if simulator.scenario == .stalled, case .done(.write(.assignment, let bytes), _) = event,
      bytes.starts(with: [1, 0, 3])
    {
      precondition(native.count == 2 && shadow.deadline?.delayMillis == 300)
      shadow.elapsed(timer: shadow.deadline!)
      native.expired()
    }
  }

  func cancelPendingControl() {
    simulator.cancelPendingControl()
    sent = nil
  }

  func close() { simulator.close() }

  private func wait(until done: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(8))
    while !done() {
      precondition(ContinuousClock.now < end, "Timeout in \(simulator.scenario)")
      try await Task.sleep(for: .milliseconds(5))
    }
  }

  func run(_ scenario: SimulatedBTU.Scenario) async throws -> [GATTOperation] {
    simulator.scenario = scenario
    simulator.receive = { [weak self] in self?.received($0) }
    native.begin(self, profile: simulator.profile, vault: simulator.vault)
    defer {
      native.stop()
      shadow.stop()
    }
    switch scenario {
    case .rejected, .short, .noKey, .badCRC, .invalid:
      try await wait { native.phase == .failed }
      precondition(checked.isEmpty && shadow.pending?.kind == .authenticate)
      shadow.operationFailed(operation: shadow.pending!)
    case .busy, .noReceipt, .stalled, .denied, .noSubscription:
      try await wait { native.phase == .failed }
      if scenario == .busy || scenario == .noReceipt {
        precondition(shadow.deadline?.delayMillis == (scenario == .busy ? 5000 : 2000))
        shadow.elapsed(timer: shadow.deadline!)
      }
      let expected: SessionError =
        switch scenario {
        case .busy: .operationTimeout
        case .denied: .rejected
        case .noSubscription: .transport
        default: .missingReply
        }
      precondition(shadow.failure?.reason == expected)
    case .silent:
      try await wait { native.phase == .grant }
      for delay: Int32 in [5000, 10000] {
        precondition(shadow.deadline?.delayMillis == delay)
        shadow.elapsed(timer: shadow.deadline!)
        native.expired()
        try await wait { native.phase == .grant }
      }
      precondition(shadow.hint == .retryAvailable && native.grantHint == .retryAvailable)
      shadow.retry()
      native.retryDisplayRequest()
      try await wait { native.phase == .grant }
      simulator.input(.grant)
      try await wait { native.confirmed == "Test A" }
      precondition(shadow.confirmedPage == native.confirmed)
    case .pagePending:
      try await wait { native.sent == "Test A" }
      precondition(shadow.sentPage == native.sent && shadow.confirmedPage == nil)
      simulator.input(.honda)
      precondition(native.phase == .returned && shadow.phase == .hondaMenu)
    case .normal, .early, .retry:
      try await wait { native.confirmed == "Test A" }
      simulator.input(.next)
      try await wait { native.confirmed == "Test B" }
      precondition(shadow.confirmedPage == native.confirmed)
      simulator.input(.honda)
      precondition(native.phase == .returned && shadow.phase == .hondaMenu)
      simulator.input(.grant)
      try await wait { native.confirmed == "Test A" }
      precondition(shadow.confirmedPage == native.confirmed)
    }
    precondition((native.phase == .failed) == (shadow.phase == .failed))
    precondition(native.count == Int(shadow.acceptedAssignments) && shadow.pending == nil)
    return checked
  }
}

enum SimulationChecks {
  @MainActor static func run() async throws -> String {
    var count = 0
    for scenario in SimulatedBTU.Scenario.allCases {
      let reference = try await Comparison().run(scenario)
      let actual = try await SimulationDriver.check(scenario)
      precondition(reference == actual, "Operation trace mismatch in \(scenario)")
      count += actual.count
      print("PASS \(scenario) • \(actual.count) operations")
    }
    try await SimulationDriver.checkLifecycle()
    return
      "PASS Swift/KMP • \(SimulatedBTU.Scenario.allCases.count) scenarios • \(count) operations • lifecycle"
  }
}

#if targetEnvironment(simulator)
  @main
  struct SimulatorMain {
    @MainActor static func main() async throws {
      print(try await SimulationChecks.run())
    }
  }
#endif
