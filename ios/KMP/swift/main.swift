import Foundation
import SABReceipt

// Compile alongside the unchanged Swift codec. Compare fields, never Kotlin Receipt.equals.
enum Parsed: Equatable {
  case receipt(command: Int, id: Int, status: Int, position: Int?, accepted: Bool, unknown: Bool)
  case invalid(String)
}

func packet(_ bytes: Bytes) -> KotlinByteArray {
  let payload = KotlinByteArray(size: Int32(bytes.count))
  for (i, byte) in bytes.enumerated() {
    payload.set(index: Int32(i), value: Int8(bitPattern: byte))
  }
  return payload
}

func kotlin(_ bytes: Bytes) -> Parsed {
  let result = ReceiptResult.companion.decode(payload: packet(bytes))
  guard let r = result.receipt, let raw = result.rawStatus, result.error == nil else {
    precondition(result.receipt == nil && result.rawStatus == nil, "Inconsistent error result")
    if result.error == .length { return .invalid("length") }
    if result.error == .command { return .invalid("command") }
    fatalError("Missing or unrecognized KMP error")
  }
  return .receipt(
    command: Int(r.commandId.value), id: Int(r.requestId), status: raw.intValue,
    position: r.errorPosition?.intValue, accepted: r.isSuccess, unknown: r.status == .unknown)
}

func swiftReference(_ bytes: [UInt8]) throws -> Parsed {
  do {
    let r = try Reply(bytes, assignment: false)
    return .receipt(
      command: Int(r.kind), id: Int(r.id), status: Int(r.status),
      position: r.position.map(Int.init), accepted: r.accepted, unknown: r.unknown)
  } catch let error as PacketError {
    return .invalid(error.rawValue)
  }
}

struct Fixtures: Decodable {
  struct Vector: Decodable {
    let hex: String
    let command, id, status, position: Int?
    let accepted: Bool?
    let error, normalized, event: String?

    var expected: Parsed {
      if let error { return .invalid(error) }
      guard let command, let id, let status, let accepted else { fatalError("Incomplete vector") }
      return .receipt(
        command: command, id: id, status: status, position: position, accepted: accepted,
        unknown: normalized == "UNKNOWN")
    }

    var bytes: [UInt8] {
      var text = hex[...]
      var bytes: [UInt8] = []
      while !text.isEmpty {
        guard text.count >= 2, let byte = UInt8(text.prefix(2), radix: 16) else {
          fatalError("Malformed vector: \(hex)")
        }
        bytes.append(byte)
        text = text.dropFirst(2)
      }
      return bytes
    }
  }
  let parseReceipt, parseFunction: [Vector]
  let encodeProjection: [FrameVector]
}

func check(_ bytes: [UInt8], expected: Parsed? = nil) throws {
  let reference = try swiftReference(bytes)
  let shared = kotlin(bytes)
  guard reference == shared, expected == nil || expected == reference else {
    fatalError(
      "Mismatch \(bytes): Swift \(reference), Kotlin \(shared), fixture \(String(describing: expected))"
    )
  }
}

let url = URL(fileURLWithPath: CommandLine.arguments[1])
let fixtures = try JSONDecoder().decode(Fixtures.self, from: Data(contentsOf: url))
let vectors = fixtures.parseReceipt
precondition(vectors.count >= 7)
for vector in vectors { try check(vector.bytes, expected: vector.expected) }

var comparisons = 0
for byte in UInt8.min...UInt8.max {
  try check([byte, 255, 0])
  comparisons += 1
  for command: UInt8 in [1, 2, 3, 10, 11] {
    try check([command, byte &+ 1, byte])
    try check([command, byte &+ 1, byte, byte &+ 2])
    comparisons += 2
  }
}
for size in [0, 1, 2, 5, 6, 244, 512] {
  try check([UInt8](repeating: 9, count: size), expected: .invalid("length"))
  comparisons += 1
}
print("PASS receipts • \(vectors.count) JSON vectors + \(comparisons) generated cases")
try verifyFrames(fixtures.encodeProjection)
try verifySessions(fixtures.parseFunction)
