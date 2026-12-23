import Foundation
import SABProtocol
import SABSession
import Security

@MainActor final class KeychainStore: Vault {
  enum Failure: Error { case inaccessible }
  private let query: [CFString: Any]
  init(_ peripheral: UUID) {
    query = [
      kSecClass: kSecClassGenericPassword, kSecAttrService: "com.opensab.ios.diag.session",
      kSecAttrAccount: peripheral.uuidString, kSecAttrSynchronizable: false,
    ]
  }
  func load() throws -> Bytes? {
    var request = query
    request[kSecReturnData] = true
    var item: CFTypeRef?
    let status = SecItemCopyMatching(request as CFDictionary, &item)
    if status == errSecItemNotFound { return nil }
    guard status == errSecSuccess, let data = item as? Data else { throw Failure.inaccessible }
    return Array(data)
  }
  func save(_ bytes: Bytes) throws {
    guard bytes.count == 16 else { throw Failure.inaccessible }
    let values: [CFString: Any] = [
      kSecValueData: Data(bytes),
      kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
    ]
    let status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
    if status == errSecItemNotFound {
      guard SecItemAdd(query.merging(values) { _, v in v } as CFDictionary, nil) == errSecSuccess
      else { throw Failure.inaccessible }
    } else if status != errSecSuccess {
      throw Failure.inaccessible
    }
  }
}
