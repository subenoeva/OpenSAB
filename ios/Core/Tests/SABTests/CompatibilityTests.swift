import Foundation
import SABProtocol
import Testing

@testable import SABSession

func hex(_ b: Bytes) -> String { b.map { String(format: "%02X", $0) }.joined() }
@Test func exchange() throws {
  let pair = try Compatibility()
  let key = Bytes(0..<16)
  let block = Bytes(repeating: 0, count: 110) + key + Compatibility.crc(key)
  let response = try Compatibility.simulatedResponse(modulus: pair.modulus, block: block)
  let matches = try pair.secret(response) == key
  #expect(matches)
  #expect(hex(Compatibility.crc(Array("123456789".utf8))) == "3DBB")
}
@Test func goldenValidation() throws {
  let key = Bytes(0..<16)
  let matches = try hex(Compatibility.validation(key)) == "0100DB4BC948F1988C0B82D74D332F9F2275"
  #expect(matches)
  let answer: Bytes = [
    1, 0, 0x2B, 0x88, 0xB1, 0x3F, 0x99, 0xE6, 0xFE, 0x6F, 0x65, 0xEE, 0x92, 0x34, 0x9C, 0xBA, 0x70,
    0x95,
  ]
  #expect(try Compatibility.verify(answer, key: key) == 42)
  let raw = try Compatibility.aes(
    [1, 42] + Bytes(repeating: 0, count: 14), key: key, padding: false)
  #expect(try Compatibility.verify([1, 0] + raw, key: key) == 42)
}
