// Opt in only on an attended iPhone. Never activate the radio in ordinary tests.
#if OPENSAB_DEVICE_CHECKS && !targetEnvironment(simulator)
  import CoreBluetooth
  import Security
  import UIKit
  import XCTest

  @testable import OpenSAB

  @MainActor private final class BackgroundLease {
    private var id = UIBackgroundTaskIdentifier.invalid

    func begin() {
      id = UIApplication.shared.beginBackgroundTask(withName: "Schlüsselbundtest") { [weak self] in
        self?.end()
      }
    }

    func end() {
      guard id != .invalid else { return }
      UIApplication.shared.endBackgroundTask(id)
      id = .invalid
    }
  }

  final class DeviceChecks: XCTestCase {
    @MainActor private func waitUntil(_ seconds: Int, _ condition: () -> Bool) async throws {
      let end = ContinuousClock.now.advanced(by: .seconds(seconds))
      while !condition() {
        if ContinuousClock.now >= end { throw CheckError.timeout }
        try await Task.sleep(for: .milliseconds(100))
      }
    }

    private enum CheckError: Error { case timeout, unavailable }

    @MainActor func testForegroundScans() async throws {
      let radio = BluetoothController()
      guard ReconnectPolicy().intended == nil else { throw CheckError.unavailable }
      try await waitUntil(10) { UIApplication.shared.applicationState == .active }
      radio.activate()
      defer { radio.stopScan() }
      try await waitUntil(60) { CBManager.authorization != .notDetermined }
      guard CBManager.authorization == .allowedAlways else { throw CheckError.unavailable }
      try await waitUntil(15) {
        radio.permission == "Erlaubt · Bluetooth an"
          && UIApplication.shared.applicationState == .active
      }
      for all in [false, true] {
        XCTAssertTrue(radio.diagnostic)
        let start = ContinuousClock.now
        radio.scan(all: all)
        XCTAssertTrue(radio.scanning)
        try await waitUntil(16) { !radio.scanning }
        XCTAssertGreaterThanOrEqual(start.duration(to: .now), .seconds(11))
        XCTAssertFalse(radio.busy)
        XCTAssertFalse(radio.session.active)
      }
      radio.scan(all: false)
      XCTAssertTrue(radio.scanning)
      radio.stopScan()
      XCTAssertFalse(radio.scanning)
    }

    #if OPENSAB_VOLUME_CHECK
      @MainActor func testMediaVolumeButtons() async throws {
        let app = UIApplication.shared
        try await waitUntil(60) { app.applicationState == .active && app.isProtectedDataAvailable }
        let window = try XCTUnwrap(
          app.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first)
        let prompt = UILabel(frame: window.bounds)
        prompt.backgroundColor = .systemBackground
        prompt.textColor = .label
        prompt.textAlignment = .center
        prompt.font = .preferredFont(forTextStyle: .title2)
        prompt.numberOfLines = 0
        window.addSubview(prompt)
        let monitor = MediaDiagnostics()
        defer {
          monitor.stop()
          prompt.removeFromSuperview()
        }
        await monitor.start()
        XCTAssertTrue(monitor.running)
        prompt.text =
          "OpenSAB · Medienmessung\n\nJetzt einmal leiser drücken.\nDanach hier auf den nächsten Hinweis warten."
        try await waitUntil(45) { !monitor.running || monitor.trace?.entries.last?.delta ?? 0 < 0 }
        XCTAssertTrue(monitor.running)
        guard monitor.running else { return }
        try await Task.sleep(for: .seconds(2))
        let beforeUp = monitor.trace?.changes ?? 0
        prompt.text = "OpenSAB · Medienmessung\n\nJetzt einmal lauter drücken."
        try await waitUntil(45) {
          !monitor.running
            || ((monitor.trace?.changes ?? 0) > beforeUp
              && (monitor.trace?.entries.last?.delta ?? 0) > 0)
        }
        XCTAssertTrue(monitor.running)
        monitor.stop()
        XCTAssertEqual(monitor.trace?.source, .phone)
        XCTAssertEqual(monitor.trace?.buttons, 0)
        XCTAssertGreaterThanOrEqual(monitor.trace?.changes ?? 0, 2)
        XCTAssertEqual(monitor.trace?.end, .manual)
        prompt.text = "Medienmessung beendet."
        try await Task.sleep(for: .seconds(1))
      }
    #endif

    @MainActor func testLockedKeychain() async throws {
      guard ReconnectPolicy().intended == nil else { throw CheckError.unavailable }
      let app = UIApplication.shared
      try await waitUntil(10) { app.applicationState == .active && app.isProtectedDataAvailable }
      let id = UUID()
      let store = KeychainStore(id)
      let fixture = Array(UInt8(0)...15)
      try store.save(fixture)
      defer {
        let result = SecItemDelete(
          [
            kSecClass: kSecClassGenericPassword, kSecAttrService: "com.opensab.ios.diag.session",
            kSecAttrAccount: id.uuidString, kSecAttrSynchronizable: false,
          ] as CFDictionary)
        XCTAssertEqual(result, errSecSuccess)
      }
      let initial = try store.load() == fixture
      XCTAssertTrue(initial)
      let window = try XCTUnwrap(
        app.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first)
      let prompt = UILabel(frame: window.bounds)
      prompt.backgroundColor = .systemBackground
      prompt.textColor = .label
      prompt.textAlignment = .center
      prompt.font = .preferredFont(forTextStyle: .title2)
      prompt.numberOfLines = 0
      prompt.text =
        "OpenSAB · Schlüsselbundtest\n\nJetzt iPhone sperren.\nNach 20 Sekunden\nwieder entsperren."
      window.addSubview(prompt)
      defer { prompt.removeFromSuperview() }
      let lease = BackgroundLease()
      lease.begin()
      defer { lease.end() }
      print("Sperrtest bereit")
      try await waitUntil(75) {
        !app.isProtectedDataAvailable && app.applicationState == .background
      }
      let match = try store.load() == fixture
      XCTAssertTrue(match)
      XCTAssertFalse(app.isProtectedDataAvailable)
      XCTAssertEqual(app.applicationState, .background)
      lease.end()
      prompt.text = "Schlüsselbundtest beendet."
      try await waitUntil(90) { app.isProtectedDataAvailable && app.applicationState == .active }
    }
  }
#endif
