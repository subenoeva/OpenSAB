import Foundation

public typealias Bytes = [UInt8]
public enum PacketError: String, Error { case length, record, command, field }

public enum Assignment {
  case function(UInt8, UInt8)
  case hid(UInt8, UInt8, UInt8, UInt8)
  case color(UInt8, Bytes)
  case end

  public func encode(_ id: UInt16) throws -> Bytes {
    let pair = [UInt8(id >> 8), UInt8(truncatingIfNeeded: id)]
    switch self {
    case .function(let f, let mode): return [1] + pair + [f, mode]
    case .hid(let f, let page, let usage, let trailer):
      return [1] + pair + [f, 1, page, usage, trailer]
    case .color(let c, let rgb):
      guard rgb.count == 3 else { throw PacketError.field }
      return [2] + pair + [c] + rgb
    case .end: return [3]
    }
  }

  public static func standard() throws -> [Bytes] {
    let colors: [UInt32] = [
      0xD64747, 0x38A843, 0x309A87, 0x247365, 0x0B2722, 0x7846A3,
      0x57327A, 0x271637, 0x457AB1, 0x345C86, 0x121F2C, 0xD8842B, 0xAA6927, 0x4C280A,
      0x717171, 0x4B4B4B, 0x272727,
    ]
    var records: [Assignment] = [.hid(5, 7, 128, 0), .hid(6, 7, 129, 0)]
    records += Bytes([1, 2, 3, 4, 7, 8, 9, 10]).map { .function($0, 2) }
    for (i, c) in colors.enumerated() {
      records.append(
        .color(
          UInt8(i + 2),
          [UInt8(c >> 16), UInt8(truncatingIfNeeded: c >> 8), UInt8(truncatingIfNeeded: c)]))
    }
    return try (records + [.end]).enumerated().map { try $1.encode(UInt16($0 + 1)) }
  }
}

public struct RequestIDs {
  private var last: UInt8 = 0
  public init() {}
  public mutating func next() -> UInt8 {
    last = last == 255 ? 1 : last + 1
    return last
  }
}

public struct Field {
  public let text: String
  public let color: UInt8
  public init(_ text: String, _ color: UInt8 = 0) {
    self.text = text
    self.color = color
  }
  public func tlv(popup: Bool = false) -> Bytes {
    var bytes = Bytes()
    for scalar in text.precomposedStringWithCanonicalMapping.unicodeScalars {
      let code = scalar.utf8
      guard bytes.count + code.count <= (popup ? 90 : 30) else { break }
      bytes += code
    }
    return bytes.isEmpty ? [0] : [UInt8(bytes.count)] + bytes + [color]
  }
}

public enum Frame {
  case request
  case indicators(Int)
  case dismiss
  case popup(UInt8, Bytes, Field, Bytes)
  case menu(UInt8, Field, UInt8, [Bytes], Field, Field)
  case live(UInt8, Field, UInt8, UInt8, Field, Field)

  private func icon(_ slot: Bytes, length: Int = 2) throws -> Bytes {
    if slot.isEmpty || slot == [0] { return [0] }
    guard slot.count == length, slot[0] != 0 else { throw PacketError.field }
    return slot
  }

  public func encode(_ id: UInt8) throws -> Bytes {
    guard id != 0 else { throw PacketError.field }
    switch self {
    case .request: return [10, id]
    case .indicators(let mask): return [3, id, mask < 0 ? 255 : 0, UInt8(truncatingIfNeeded: mask)]
    case .dismiss: return [2, id, 0, 0, 0]
    case .popup(let bg, let symbol, let text, let left):
      var b = try [2, id, bg] + icon(symbol) + text.tlv(popup: true)
      if !left.isEmpty && left != [0] { b += try icon(left, length: 5) + [0] }
      return b
    case .menu(let bg, let header, let body, let slots, let first, let second):
      guard slots.count == 5 else { throw PacketError.field }
      var b = [1, id, bg] + header.tlv() + [1, body]
      for slot in slots { b += try icon(slot) }
      return b + first.tlv() + second.tlv()
    case .live(let bg, let header, let body, let content, let first, let second):
      var b = [1, id, bg] + header.tlv()
      b += [2, body, 0, 0, content, 0]
      return b + first.tlv() + second.tlv()
    }
  }
}

public struct VehicleFramePolicy {
  public let measured: Bool
  public init(series: String, firmware: String?, color: Bool) {
    measured = series == "0536" && firmware == "10.01" && color
  }
  public func page(_ title: String, _ first: String, _ second: String = "") -> Frame {
    func clean(_ s: String) -> Field {
      Field(String(s.filter { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == " ") }))
    }
    let a = clean(first)
    let b = clean(second)
    return .live(
      measured ? 12 : 1, clean(title), 1, 1, a.text.isEmpty ? b : a, a.text.isEmpty ? Field("") : b)
  }
}

public struct Reply {
  public let kind: UInt8
  public let id: UInt16
  public let status: UInt8
  public let position: UInt8?
  public let accepted: Bool
  public let unknown: Bool
  public init(_ b: Bytes, assignment: Bool) throws {
    let n = assignment ? 4 : 3
    guard b.count == n || b.count == n + 1 else { throw PacketError.length }
    kind = b[0]
    if assignment {
      guard kind == 1 || kind == 2 else { throw PacketError.record }
      id = UInt16(b[1]) << 8 | UInt16(b[2])
    } else {
      guard [1, 2, 3, 10, 11].contains(kind) else { throw PacketError.command }
      id = UInt16(b[1])
    }
    status = b[n - 1]
    position = b.count == n ? nil : b[n]
    accepted = status == 1 || status == (assignment ? 13 : 0)
    unknown = !accepted && ![11, 12, 13].contains(status)
  }
}

public enum Input: UInt8, Sendable {
  case previous = 1
  case next, back, select, volumeUp, volumeDown, mute, menu, grant, honda
  public init?(_ bytes: Bytes) {
    guard bytes.count == 1 else { return nil }
    self.init(rawValue: bytes[0])
  }
  public var name: String {
    [
      "", "PREVIOUS", "NEXT", "BACK", "SELECT", "VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE", "MENU",
      "SAB_MODE", "HU_MODE",
    ][Int(rawValue)]
  }
}
