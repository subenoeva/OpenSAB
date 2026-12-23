import Foundation
import SABProtocol
import SABReceipt

extension SimulationDriver {
  private func wait(_ done: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(22))
    while !done() {
      precondition(ContinuousClock.now < end, "Timeout in \(bike.scenario), phase \(session.phase)")
      try await Task.sleep(for: .milliseconds(5))
    }
  }

  static func check(_ scenario: SimulatedBTU.Scenario) async throws -> [GATTOperation] {
    let bike = SimulatedBTU()
    bike.scenario = scenario
    let driver = SimulationDriver(bike: bike)
    let session = driver.session
    driver.start()
    defer { driver.stop() }
    switch scenario {
    case .noKey, .short, .rejected, .badCRC, .invalid:
      try await driver.wait { session.phase == .failed }
      precondition(session.failure?.operation == .authenticate && driver.operations.isEmpty)
    case .busy, .noReceipt, .stalled, .denied, .noSubscription:
      try await driver.wait { session.phase == .failed }
      let expected: (SessionError, OperationKind, Int32) =
        switch scenario {
        case .busy: (.operationTimeout, .writeAssignment, 0)
        case .noReceipt: (.missingReply, .requestMode, 27)
        case .stalled: (.missingReply, .writeAssignment, 26)
        case .denied: (.rejected, .writeAssignment, 26)
        default: (.transport, .subscribeControl, 0)
        }
      precondition(session.failure?.reason == expected.0)
      precondition(
        session.failure?.operation == expected.1 && session.acceptedAssignments == expected.2)
    case .silent:
      // Use actual monotonic timers, including the 5 + 10 second opening window.
      try await driver.wait { session.hint == .retryAvailable }
      precondition(driver.hints == [.automatic, .steeringPad, .retryAvailable])
      precondition(!session.granted && session.pending == nil)
      driver.retry()
      driver.retry()
      try await driver.wait { session.phase == .waiting }
      bike.input(.grant)
      try await driver.wait { session.confirmedPage == "Test A" }
      precondition(session.hint == nil)
    case .pagePending:
      try await driver.wait { session.sentPage == "Test A" }
      precondition(session.confirmedPage == nil)
      bike.input(.honda)
      precondition(session.phase == .hondaMenu && session.deadline == nil)
    case .normal, .early, .retry:
      try await driver.wait { session.confirmedPage == "Test A" }
      bike.input(.next)
      try await driver.wait { session.confirmedPage == "Test B" }
      bike.input(.honda)
      precondition(session.phase == .hondaMenu && session.confirmedPage == nil)
      bike.input(.grant)
      try await driver.wait { session.confirmedPage == "Test A" }
    }
    precondition(session.pending == nil && session.deadline == nil && session.prompt == nil)
    if session.phase == .failed { precondition(bike.receive == nil) }
    return driver.operations
  }

  static func checkLifecycle() async throws {
    let bike = SimulatedBTU()
    let first = SimulationDriver(bike: bike)
    first.start()
    try await first.wait { first.session.confirmedPage == "Test A" }
    let oldCallback = bike.receive
    // No yield between the press and revocation. The queued page must never reach the peer.
    bike.input(.next)
    bike.input(.honda)
    precondition(first.cancelled == 1 && first.session.inHondaMenu)
    bike.interrupt(.lost)
    precondition(first.session.phase == .lost && bike.receive == nil)

    let second = SimulationDriver(bike: bike, reconnecting: first.session)
    second.start()
    try await second.wait { second.session.phase == .hondaMenu }
    oldCallback?(.notification(.input, [9]))
    precondition(second.operations.count == 31 && !second.session.granted)
    bike.input(.grant)
    try await second.wait { second.session.confirmedPage == "Test A" }
    bike.input(.next)
    bike.interrupt(.lost)

    let third = SimulationDriver(bike: bike, reconnecting: second.session)
    third.start()
    try await third.wait { third.session.confirmedPage == "Test A" }
    precondition(third.operations.count == 33 && third.session.acceptedAssignments == 27)
    third.stop()
    precondition(bike.receive == nil && third.session.reconnected(writeLimit: 244) == nil)

    // Disconnect before setup has finished, then cancel while waiting for a grant.
    let setup = SimulationDriver(bike: bike)
    setup.start()
    bike.interrupt(.lost)
    precondition(setup.session.phase == .lost && setup.operations.isEmpty)
    bike.scenario = .silent
    let pending = SimulationDriver(bike: bike, reconnecting: setup.session)
    pending.start()
    try await pending.wait { pending.session.phase == .waiting }
    let callback = bike.receive
    pending.stop()
    callback?(.notification(.input, [9]))
    precondition(pending.session.phase == .stopped && pending.session.deadline == nil)
    precondition(pending.session.prompt == nil && pending.operations.count == 32)

    // An unsolicited transport error must also detach the receiver between operations.
    let interrupted = SimulationDriver(bike: bike)
    interrupted.start()
    try await interrupted.wait { interrupted.session.phase == .waiting }
    bike.interrupt(.gatt)
    precondition(interrupted.linkError == .gatt && bike.receive == nil)
    precondition(interrupted.session.deadline == nil && interrupted.session.prompt == nil)
    bike.scenario = .normal
    let restarted = SimulationDriver(bike: bike)
    restarted.start()
    try await restarted.wait { restarted.session.confirmedPage == "Test A" }
    restarted.stop()
  }
}
