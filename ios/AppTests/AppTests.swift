import CoreBluetooth
import Foundation
import SABSession
import Security
import Testing

@testable import OpenSAB

@MainActor struct AppTests {
  @Test func keychainIsolation() throws {
    let id = UUID()
    defer {
      SecItemDelete(
        [
          kSecClass: kSecClassGenericPassword, kSecAttrService: "com.opensab.ios.diag.session",
          kSecAttrAccount: id.uuidString,
        ] as CFDictionary)
    }
    let store = KeychainStore(id)
    #expect(try store.load() == nil)
    try store.save(Array(0..<16))
    let match = try KeychainStore(id).load() == Array(0..<16)
    #expect(match)
    try store.save(Array(1...16))
    let updated = try store.load() == Array(1...16)
    #expect(updated)
    #expect(try KeychainStore(UUID()).load() == nil)
  }

  @Test func restorationIntent() throws {
    let name = UUID().uuidString
    let defaults = try #require(UserDefaults(suiteName: name))
    defer { defaults.removePersistentDomain(forName: name) }
    let first = ReconnectPolicy(defaults)
    let id = UUID()
    first.select(id, diagnostic: true)
    #expect(first.intended == nil)
    first.select(id, diagnostic: false)
    let restored = ReconnectPolicy(defaults)
    #expect(restored.intended == id)
    first.setHondaMenu(true)
    #expect(restored.inHondaMenu && restored.intended == id)
    first.setHondaMenu(false)
    #expect(!restored.inHondaMenu && restored.intended == id)
    first.setHondaMenu(true)
    first.stop()
    #expect(restored.intended == nil && restored.known == id && !restored.inHondaMenu)
    first.select(id, diagnostic: false)
    #expect(!restored.inHondaMenu)
  }
  @Test func errors() {
    #expect(LinkFailure.mapped(NSError(domain: CBATTErrorDomain, code: 5)) == .pairing)
    #expect(LinkFailure.mapped(NSError(domain: CBErrorDomain, code: 6)) == .timeout)
    #expect(LinkFailure.mapped(NSError(domain: CBErrorDomain, code: 7)) == .lost)
  }
}
