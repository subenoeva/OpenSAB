import Foundation
import SABReceipt

struct FrameVector: Decodable {
  struct Caption: Decodable {
    let field: Field

    init(from decoder: Decoder) throws {
      var pair = try decoder.unkeyedContainer()
      field = try Field(pair.decode(String.self), pair.decode(UInt8.self))
    }
  }

  let kind, hex: String
  let id: UInt8
  let mask: Int?
  let headerBg, bodyBg, contentBg, bg: UInt8?
  let icon, left: Bytes?
  let icons: [Bytes]?
  let text, header, line1, line2: Caption?

  func frame() throws -> Frame {
    let title = header?.field ?? Field("")
    let first = line1?.field ?? Field("")
    let second = line2?.field ?? Field("")
    switch kind {
    case "requestSAB": return .request
    case "dismiss": return .dismiss
    case "indicators":
      guard let mask else { throw PacketError.field }
      return .indicators(mask)
    case "live":
      guard let headerBg, let bodyBg, let contentBg else { throw PacketError.field }
      return .live(headerBg, title, bodyBg, contentBg, first, second)
    case "menu":
      guard let headerBg, let bodyBg, let icons else { throw PacketError.field }
      return .menu(headerBg, title, bodyBg, icons, first, second)
    case "popup":
      guard let bg else { throw PacketError.field }
      return .popup(bg, icon ?? [], text?.field ?? Field(""), left ?? [])
    default: throw PacketError.command
    }
  }
}

extension KotlinByteArray {
  var bytes: Bytes { (0..<size).map { UInt8(bitPattern: get(index: $0)) } }
}

extension Field {
  fileprivate var caption: DisplayText { DisplayText(text: text, color: Int32(color)) }
}

private func symbol(_ slot: Bytes) throws -> DisplaySymbol? {
  if slot.isEmpty || slot == [0] { return nil }
  guard slot.count == 2, slot[0] != 0 else { throw PacketError.field }
  return DisplaySymbol(icon: Int32(slot[0]), tint: Int32(slot[1]))
}

private func action(_ slot: Bytes) throws -> DisplayAction? {
  if slot.isEmpty || slot == [0] { return nil }
  guard slot.count == 5, let arrow = try symbol(Array(slot.prefix(2))) else {
    throw PacketError.field
  }
  let content = slot[2] == 0 && slot[3] == 0 ? nil : try symbol(Array(slot[2...3]))
  return DisplayAction(arrow: arrow, content: content, background: Int32(slot[4]))
}

extension Frame {
  fileprivate func encodeShared(_ request: UInt8) throws -> Bytes {
    let encoder = DisplayEncoder.shared
    let id = Int32(request)
    switch self {
    case .request: return try encoder.request(id: id).bytes
    case .dismiss: return try encoder.dismiss(id: id).bytes
    case .indicators(let mask):
      guard let value = Int32(exactly: mask) else { throw PacketError.field }
      return try encoder.indicators(id: id, mask: value).bytes
    case .popup(let bg, let icon, let text, let left):
      return try encoder.popup(
        id: id, background: Int32(bg), symbol: symbol(icon), text: text.caption,
        left: action(left), right: nil
      ).bytes
    case .menu(let bg, let header, let body, let icons, let first, let second):
      let slots = try icons.map(symbol)
      guard slots.count == 5 else { throw PacketError.field }
      return try encoder.menu(
        id: id, headerBackground: Int32(bg), header: header.caption,
        bodyBackground: Int32(body), up: slots[0], down: slots[1], left: slots[2], right: slots[3],
        content: slots[4], first: first.caption, second: second.caption
      ).bytes
    case .live(let bg, let header, let body, let content, let first, let second):
      return try encoder.live(
        id: id, headerBackground: Int32(bg), header: header.caption,
        bodyBackground: Int32(body), left: nil, right: nil, contentBackground: Int32(content),
        content: nil, first: first.caption, second: second.caption
      ).bytes
    }
  }
}

private func compare(_ frame: Frame, _ id: UInt8, expected: String? = nil) throws {
  let swift = try frame.encode(id)
  let shared = try frame.encodeShared(id)
  let hex = swift.map { String(format: "%02X", $0) }.joined()
  guard swift == shared, expected == nil || hex == expected else {
    fatalError(
      "Frame mismatch for ID \(id): Swift \(hex), Kotlin \(shared), fixture \(String(describing: expected))"
    )
  }
}

func verifyFrames(_ vectors: [FrameVector]) throws {
  precondition(vectors.count >= 7)
  for v in vectors { try compare(v.frame(), v.id, expected: v.hex) }
  var generated = 0
  for id in UInt8(1)...UInt8.max {
    try compare(.request, id)
    try compare(.dismiss, id)
    try compare(.indicators(Int(id) - 128), id)
    let color = id % 19
    let text = Field(String(repeating: "a", count: Int(id) % 95) + "e\u{301}🎵日", color)
    let slots: [Bytes] = (0..<5).map { i in id & (1 << i) == 0 ? [0] : [UInt8(i + 1), color] }
    try compare(.menu(12, Field("Menü"), 1, slots, text, Field("Straße", 2)), id)
    try compare(.live(color, text, 1, 1, text, Field("🎵", 18)), id)
    let left: Bytes = id.isMultiple(of: 2) ? [1, 0, 44, 5, 6] : []
    try compare(.popup(1, [44, color], text, left), id)
    generated += 6
  }
  let policy = VehicleFramePolicy(series: "0536", firmware: "10.01", color: true)
  for page in ["Test A", "Test B"] {
    try compare(policy.page("OpenSAB iOS", page), 2)
    generated += 1
  }
  print("PASS frames • \(vectors.count) JSON vectors + \(generated) Swift comparisons")
  try verifyExtendedFrames()
}

private func verifyExtendedFrames() throws {
  let e = DisplayEncoder.shared
  let left = DisplayAction(arrow: DisplaySymbol(icon: 1, tint: 2), content: nil, background: 3)
  let right = DisplayAction(
    arrow: DisplaySymbol(icon: 2, tint: 4),
    content: DisplaySymbol(icon: 5, tint: 6), background: 7)
  let icon = DisplaySymbol(icon: 44, tint: 8)
  let a = DisplayText(text: "A", color: 0)
  let plain = try e.popup(
    id: 7, background: 1, symbol: DisplaySymbol(icon: 44), text: a, left: nil, right: nil)
  precondition(plain.bytes == [2, 7, 1, 44, 1, 65, 0])
  let popup = try e.popup(id: 7, background: 1, symbol: icon, text: a, left: left, right: right)
  precondition(popup.bytes == [2, 7, 1, 44, 8, 1, 65, 0, 1, 2, 0, 0, 3, 2, 4, 5, 6, 7])
  let live = try e.live(
    id: 5, headerBackground: 1, header: nil, bodyBackground: 2,
    left: left, right: right, contentBackground: 3, content: icon, first: nil, second: a)
  precondition(
    live.bytes == [1, 5, 1, 0, 2, 2, 1, 2, 0, 0, 3, 2, 4, 5, 6, 7, 3, 44, 8, 1, 65, 0, 0])
  func expectRejection(_ operation: () throws -> KotlinByteArray) {
    do {
      _ = try operation()
      fatalError("Expected KMP validation error")
    } catch { return }
  }
  expectRejection { try e.request(id: 0) }
  expectRejection { try e.dismiss(id: 256) }
  expectRejection {
    try e.popup(id: 1, background: 1, symbol: nil, text: a, left: nil, right: right)
  }
  expectRejection {
    try e.popup(id: 1, background: 19, symbol: nil, text: a, left: nil, right: nil)
  }
  expectRejection {
    try e.popup(
      id: 1, background: 1, symbol: DisplaySymbol(icon: 124, tint: 0), text: a, left: nil,
      right: nil)
  }
  print("PASS extended frames • 3 byte fixtures + 5 validation errors caught in Swift")
}
