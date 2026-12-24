import CommonCrypto
import Foundation
import SABProtocol
import Security

// Legacy SAB wire compatibility only. Ephemeral key pair, never persisted.
struct Compatibility {
  enum Failure: Error {
    case unsupported, invalid, checksum
    case rejected(UInt8)
  }
  private let key: SecKey
  let modulus: Bytes
  // Apple exports PKCS#1 DER. Require exactly a positive 1024-bit modulus and F4.
  private static let prefix: Bytes = [0x30, 0x81, 0x89, 0x02, 0x81, 0x81, 0]
  private static let suffix: Bytes = [2, 3, 1, 0, 1]
  init() throws {
    let options: [CFString: Any] = [
      kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits: 1024,
    ]
    guard let privateKey = SecKeyCreateRandomKey(options as CFDictionary, nil),
      SecKeyIsAlgorithmSupported(privateKey, .decrypt, .rsaEncryptionRaw),
      let pub = SecKeyCopyPublicKey(privateKey),
      let der = SecKeyCopyExternalRepresentation(pub, nil) as Data?,
      der.count == 140, der.starts(with: Self.prefix), der.suffix(5).elementsEqual(Self.suffix)
    else { throw Failure.unsupported }
    key = privateKey
    modulus = Array(der[7..<135])
  }
  static func simulatedResponse(modulus: Bytes, block: Bytes) throws -> Bytes {
    let options: [CFString: Any] = [
      kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPublic,
    ]
    guard modulus.count == 128, block.count == 128,
      let pub = SecKeyCreateWithData(
        Data(prefix + modulus + suffix) as CFData, options as CFDictionary, nil),
      SecKeyIsAlgorithmSupported(pub, .encrypt, .rsaEncryptionRaw),
      let out = SecKeyCreateEncryptedData(pub, .rsaEncryptionRaw, Data(block) as CFData, nil)
        as Data?
    else { throw Failure.unsupported }
    return Array(out)
  }
  func secret(_ answer: Bytes) throws -> Bytes {
    guard answer.count == 128,
      let block = SecKeyCreateDecryptedData(key, .rsaEncryptionRaw, Data(answer) as CFData, nil)
        as Data?,
      block.count == 128
    else { throw Failure.invalid }
    let secret = Array(block[110..<126])
    guard block.suffix(2).elementsEqual(Self.crc(secret)) else { throw Failure.checksum }
    return secret
  }
  // CRC-16/ARC is the packet checksum.
  static func crc(_ data: Bytes) -> Bytes {
    var value: UInt16 = 0
    for byte in data {
      value ^= UInt16(byte)
      for _ in 0..<8 { value = (value >> 1) ^ (value & 1 == 1 ? 0xA001 : 0) }
    }
    return [UInt8(truncatingIfNeeded: value), UInt8(value >> 8)]
  }
  static func aes(_ bytes: Bytes, key: Bytes, decrypt: Bool = false, padding: Bool = true) throws
    -> Bytes
  {
    guard key.count == 16, !bytes.isEmpty, !decrypt || bytes.count % 16 == 0 else {
      throw Failure.invalid
    }
    let capacity = bytes.count + 16
    var output = Bytes(repeating: 0, count: capacity)
    var used = 0
    let status = CCCrypt(
      CCOperation(decrypt ? kCCDecrypt : kCCEncrypt), CCAlgorithm(kCCAlgorithmAES),
      CCOptions(kCCOptionECBMode | (padding ? kCCOptionPKCS7Padding : 0)),
      key, key.count, nil, bytes, bytes.count, &output, capacity, &used)
    if decrypt && padding && status == kCCDecodeError {
      return try aes(bytes, key: key, decrypt: true, padding: false)
    }
    guard status == kCCSuccess else { throw Failure.invalid }
    return Array(output.prefix(used))
  }
  static func validation(_ key: Bytes) throws -> Bytes {
    try [1, 0] + aes([3] + crc([3]), key: key)
  }
  static func verify(_ bytes: Bytes, key: Bytes) throws -> UInt32 {
    guard bytes.count > 2 else { throw Failure.invalid }
    let b = try aes(Array(bytes.dropFirst(2)), key: key, decrypt: true)
    guard b.count >= 5 else { throw Failure.invalid }
    guard b[0] == 1 else { throw Failure.rejected(b[0]) }
    return b[1...4].reversed().reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
  }
}
