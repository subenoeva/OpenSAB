import Foundation
import SABReceipt

// Drive the release framework from a synchronous adapter. Each operation is a capability
// for exactly one completion. Simulated native work never touches Bluetooth or Keychain.
extension SabSession {
  fileprivate func operation(_ kind: OperationKind) -> SessionOperation {
    guard let pending, pending.kind == kind else {
      fatalError("Expected \(kind), got \(String(describing: pending?.kind)) in \(phase)")
    }
    return pending
  }

  fileprivate func start() throws {
    authenticated(operation: operation(.authenticate))
    profileRead(
      operation: operation(.readProfile), series: "0536", firmware: "10.01", display: packet([7]))
    for kind: OperationKind in [.subscribeControl, .subscribeInput, .subscribeAssignment] {
      completed(operation: operation(kind))
    }
    let expected = try Assignment.standard()
    precondition(expected.count == 28)
    for bytes in expected {
      let end = bytes == [3]
      let write = operation(end ? .endAssignment : .writeAssignment)
      precondition(write.payload?.bytes == bytes)
      completed(operation: write)
      if !end {
        precondition(deadline?.delayMillis == 300)
        reply(channel: .assignment, payload: packet(Array(bytes.prefix(3)) + [1]))
      }
    }
    precondition(acceptedAssignments == 27)
  }

  fileprivate func request(_ id: UInt8, echo: Bool = false) throws {
    let op = operation(.requestMode)
    let expected = try Frame.request.encode(id)
    precondition(op.payload?.bytes == expected)
    completed(operation: op)
    if echo { _ = input(payload: packet([10])) }
    reply(channel: .control, payload: packet(expected + [1]))
    precondition(!granted && sentPage == nil)
  }

  fileprivate func checkPage(_ page: String, _ id: UInt8) throws {
    let op = operation(.writePage)
    let policy = VehicleFramePolicy(series: "0536", firmware: "10.01", color: true)
    let bytes = try policy.page("OpenSAB iOS", page).encode(id)
    precondition(granted && op.payload?.bytes == bytes)
    completed(operation: op)
    precondition(sentPage == page && deadline?.delayMillis == 2000)
    reply(channel: .control, payload: packet([1, id, 1]))
    precondition(confirmedPage == page && pending == nil && deadline == nil)
  }

  fileprivate func open(_ firstID: UInt8) throws {
    try start()
    try request(firstID)
    _ = input(payload: packet([9]))
    try checkPage("Test A", firstID + 1)
  }

  fileprivate func buttons(_ sequence: [UInt8], startingAfter lastID: UInt8, endingAt endID: UInt8)
    throws
  {
    var id = lastID
    var expected = "Test A"
    let count = inputCount
    for byte in sequence {
      let outcome = input(payload: packet([byte]))
      precondition(outcome == .delivered && lastButton?.value == Int32(byte))
      if [1, 2].contains(byte) {
        expected = expected == "Test A" ? "Test B" : "Test A"
        id += 1
        try checkPage(expected, id)
      } else {
        precondition(pending == nil && confirmedPage == expected)
      }
    }
    precondition(id == endID && inputCount == count + Int32(sequence.count))
  }
}

private func fresh() -> SabSession {
  SabSession(diagnostic: false, writeLimit: 244, resumeInHondaMenu: false)
}

func verifySessions(_ vectors: [Fixtures.Vector]) throws {
  precondition(vectors.count == 14)
  for vector in vectors {
    let input = Input(vector.bytes)
    precondition(input?.name == vector.event)
    let result = InputDecoder.shared.decode(payload: packet(vector.bytes))
    precondition(result?.value == input.map { Int32($0.rawValue) })
  }
  for byte in UInt8.min...UInt8.max {
    for bytes in [[byte], [byte, 1]] {
      let result = InputDecoder.shared.decode(payload: packet(bytes))
      precondition(result?.value == Input(bytes).map { Int32($0.rawValue) })
    }
  }
  print("PASS inputs • \(vectors.count) JSON vectors + 512 Swift comparisons")

  // Build 2, 33 presses through Text #34. Only the button sequence is replayed.
  let old = fresh()
  try old.start()
  try old.request(1)
  old.elapsed(timer: old.deadline!)
  try old.request(2)
  _ = old.input(payload: packet([9]))
  try old.checkPage("Test A", 3)
  try old.buttons(
    [
      2, 2, 2, 2, 1, 1, 2, 2, 1, 2, 1, 2, 1, 2, 1, 2, 1, 2, 1, 2, 1, 2, 1, 2, 1, 2, 1, 2, 3, 8, 1,
      1, 1,
    ],
    startingAfter: 3, endingAt: 34)
  _ = old.input(payload: packet([10]))
  precondition(old.phase == .hondaMenu && old.pending == nil)

  // Build 3, 17 page changes before returning to Honda, 15 after re-entry.
  let menu = fresh()
  try menu.open(1)
  try menu.buttons(
    [1, 2, 1, 2, 2, 1, 2, 1, 1, 2, 2, 1, 1, 1, 1, 2, 2, 8], startingAfter: 2, endingAt: 19)
  _ = menu.input(payload: packet([10]))
  precondition(menu.phase == .hondaMenu && menu.pending == nil)
  _ = menu.input(payload: packet([9]))
  try menu.checkPage("Test A", 20)
  try menu.buttons(
    [2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 2, 7], startingAfter: 20, endingAt: 35)
  _ = menu.input(payload: packet([10]))
  menu.linkLost()
  let paused = menu.reconnected(writeLimit: 244)!
  try paused.start()
  precondition(paused.phase == .hondaMenu && paused.pending == nil)

  // Second Build 3 capture, reconnect in the phone menu, ID #6, no retained grant.
  let first = fresh()
  try first.open(1)
  try first.buttons([2, 1, 2], startingAfter: 2, endingAt: 5)
  first.linkLost()
  let second = first.reconnected(writeLimit: 244)!
  try second.open(6)
  second.linkLost()
  second.stop()
  precondition(second.reconnected(writeLimit: 244) == nil)

  // Build 4, HU before ACK, one echo, final retry, prompt, then actual 09.
  let slow = fresh()
  try slow.start()
  try slow.request(1, echo: true)
  try slow.request(2)
  slow.elapsed(timer: slow.prompt!)
  precondition(slow.hint == .automatic && slow.deadline?.delayMillis == 5000)
  slow.elapsed(timer: slow.deadline!)
  try slow.request(3)
  slow.elapsed(timer: slow.prompt!)
  precondition(slow.hint == .steeringPad && slow.deadline?.delayMillis == 10000)
  _ = slow.input(payload: packet([9]))
  try slow.checkPage("Test A", 4)

  // Build 6 synthetic failure case. An unsent manual retry loses to a real grant.
  let manual = fresh()
  try manual.start()
  try manual.request(1)
  manual.elapsed(timer: manual.deadline!)
  try manual.request(2)
  manual.elapsed(timer: manual.deadline!)
  precondition(manual.hint == .retryAvailable)
  manual.retry()
  let stale = manual.operation(.requestMode)
  _ = manual.input(payload: packet([9]))
  manual.completed(operation: stale)
  try manual.checkPage("Test A", 4)
  let token = manual.confirmation
  precondition(manual.mirror(button: .next, page: token) == .delivered)
  try manual.checkPage("Test B", 5)
  precondition(manual.mirror(button: .next, page: token) == .ignored)
  precondition(manual.pending == nil)
  print("PASS sessions • 4 recorded sequences + manual retry • 70 button presses")
}
