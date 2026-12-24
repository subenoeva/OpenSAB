import Foundation
import SABProtocol
import Testing

private final class Resource {}
private typealias Row = [String: Any]

private func encode(_ r: Row) throws -> Bytes {
  func byte(_ key: String) -> UInt8 { r[key] as! UInt8 }
  func field(_ key: String) -> Field {
    guard let pair = r[key] as? [Any] else { return Field("") }
    return Field(pair[0] as! String, pair[1] as! UInt8)
  }
  let id = (r["id"] as? UInt16) ?? 0
  let frame: Frame
  switch r["kind"] as! String {
  case "end": return try Assignment.end.encode(0)
  case "function": return try Assignment.function(byte("func"), byte("mode")).encode(id)
  case "hid":
    return try Assignment.hid(byte("func"), byte("page"), byte("usage"), byte("trailer")).encode(id)
  case "color": return try Assignment.color(byte("color"), r["rgb"] as! Bytes).encode(id)
  case "requestSAB": frame = .request
  case "indicators": frame = .indicators(r["mask"] as! Int)
  case "dismiss": frame = .dismiss
  case "live":
    frame = .live(
      byte("headerBg"), field("header"), byte("bodyBg"), byte("contentBg"), field("line1"),
      field("line2"))
  case "popup":
    frame = .popup(byte("bg"), r["icon"] as? Bytes ?? [], field("text"), r["left"] as? Bytes ?? [])
  case "menu":
    frame = .menu(
      byte("headerBg"), field("header"), byte("bodyBg"), r["icons"] as! [Bytes], field("line1"),
      field("line2"))
  default: throw PacketError.field
  }
  return try frame.encode(UInt8(id))
}

@Test func jsonVectors() throws {
  #if SWIFT_PACKAGE
    let bundle = Bundle.module
  #else
    let bundle = Bundle(for: Resource.self)
  #endif
  let url = try #require(bundle.url(forResource: "SABVectors", withExtension: "json"))
  let groups = try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: [Row]]
  #expect(
    groups.mapValues(\.count) == [
      "encodeAssignment": 7, "encodeProjection": 7, "parseReceipt": 7, "parseAssignmentResult": 9,
      "parseFunction": 14,
    ])
  for (group, rows) in groups {
    for r in rows {
      let expected = r["hex"] as! String
      if group.hasPrefix("encode") {
        #expect(try hex(encode(r)) == expected)
        continue
      }
      var b = Bytes()
      var s = expected[...]
      while !s.isEmpty {
        b.append(try #require(UInt8(s.prefix(2), radix: 16)))
        s = s.dropFirst(2)
      }
      if group == "parseFunction" {
        #expect(Input(b)?.name == r["event"] as? String)
        continue
      }
      let assignment = group == "parseAssignmentResult"
      do {
        let v = try Reply(b, assignment: assignment)
        #expect(r["error"] == nil)
        #expect(v.kind == r[assignment ? "record" : "command"] as? UInt8)
        #expect(v.id == r["id"] as? UInt16)
        #expect(v.status == r["status"] as? UInt8)
        #expect(v.position == r["position"] as? UInt8)
        #expect(v.accepted == r["accepted"] as? Bool)
        #expect(v.unknown == (r["normalized"] as? String == "UNKNOWN"))
      } catch let error as PacketError {
        #expect(error.rawValue == r["error"] as? String)
      }
    }
  }
}

@Test func normalizedTextFitsByteBudget() {
  for limit in [30, 90] {
    let prefix = String(repeating: "a", count: limit - 2)
    let bytes = Field(prefix + "e\u{301}x", 4).tlv(popup: limit == 90)
    #expect(bytes == [UInt8(limit)] + Array((prefix + "é").utf8) + [4])
  }
}

@Test func boundaries() throws {
  let a = String(repeating: "a", count: 28)
  #expect(Field(a + "äx").tlv() == [30] + Array((a + "ä").utf8) + [0])
  #expect(Field(a + "bö").tlv() == [29] + Array((a + "b").utf8) + [0])
  #expect(Field(String(repeating: "🐱", count: 23)).tlv(popup: true)[0] == 88)
  #expect(Field("").tlv() == [0])
  #expect(throws: PacketError.field) {
    try Frame.menu(1, Field(""), 1, [[1], [], [], [], []], Field(""), Field("")).encode(1)
  }
  #expect(throws: PacketError.field) { try Frame.popup(1, [2], Field(""), []).encode(1) }
  #expect(throws: PacketError.field) { try Frame.request.encode(0) }
  #expect(Input([2, 0]) == nil)
  var ids = RequestIDs()
  for i in 1...510 { #expect(Int(ids.next()) == (i - 1) % 255 + 1) }
  let records = try Assignment.standard()
  #expect(records.count == 28)
  #expect(records.last == [3])
  for (i, p) in records.dropLast().enumerated() {
    #expect(p.prefix(3).elementsEqual([i < 10 ? 1 : 2, 0, UInt8(i + 1)]))
  }
  let policy = VehicleFramePolicy(series: "0536", firmware: nil, color: true)
  #expect(!policy.measured)
  #expect(
    try policy.page("A🎵", "", "B").encode(1) == [1, 1, 1, 1, 65, 0, 2, 1, 0, 0, 1, 0, 1, 66, 0, 0])
}
