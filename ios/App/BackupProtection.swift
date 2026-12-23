import CommonCrypto
import CryptoKit
import Foundation
import Security
import UniformTypeIdentifiers

extension UTType {
  static let openSABBackup = UTType(exportedAs: "com.opensab.ios.backup", conformingTo: .data)
}

/// Version 1 wraps the entire existing ZIP. The authenticated prefix fixes the
/// format and KDF cost. No untrusted file can choose its own iteration count.
enum BackupProtection {
  private static let magic = Data("OpenSAB\u{1}".utf8)
  private static let saltSize = 16
  private static let headerSize = magic.count + saltSize
  private static let overhead = headerSize + 12 + 16
  static let maxBytes = BackupZIP.limit + overhead

  static func accepts(_ password: String) -> Bool {
    let normalized = password.precomposedStringWithCanonicalMapping
    return normalized.trimmingCharacters(in: .whitespacesAndNewlines).count >= 12
      && normalized.utf8.count <= 1024
  }

  private static func key(_ password: String, salt: [UInt8]) throws -> SymmetricKey {
    guard accepts(password), salt.count == saltSize else { throw BackupError.password }
    let bytes = password.precomposedStringWithCanonicalMapping.utf8CString
    var derived = [UInt8](repeating: 0, count: 32)
    let status = bytes.withUnsafeBufferPointer {
      CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), $0.baseAddress, $0.count - 1,
        salt, salt.count, CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), 600_000, &derived, 32)
    }
    guard status == kCCSuccess else { throw BackupError.protection }
    return SymmetricKey(data: derived)
  }

  static func seal(_ zip: Data, password: String) throws -> Data {
    guard zip.count <= BackupZIP.limit else { throw BackupError.tooLarge }
    var salt = [UInt8](repeating: 0, count: saltSize)
    guard SecRandomCopyBytes(kSecRandomDefault, saltSize, &salt) == errSecSuccess else {
      throw BackupError.protection
    }
    let header = magic + Data(salt)
    let secret = try key(password, salt: salt)
    guard let box = try AES.GCM.seal(zip, using: secret, authenticating: header).combined
    else { throw BackupError.protection }
    return header + box
  }

  static func open(_ file: Data, password: String) throws -> Data {
    guard file.count > overhead, file.count <= maxBytes, file.starts(with: magic) else {
      throw BackupError.invalid
    }
    let header = file.prefix(headerSize)
    let secret = try key(password, salt: Array(header.suffix(saltSize)))
    do {
      let box = try AES.GCM.SealedBox(combined: file.dropFirst(headerSize))
      return try AES.GCM.open(box, using: secret, authenticating: header)
    } catch { throw BackupError.password }
  }
}
