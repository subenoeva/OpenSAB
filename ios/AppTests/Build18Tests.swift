import Foundation
import Testing
import UniformTypeIdentifiers
@testable import OpenSAB

struct Build18Tests {
  @Test func homeOrderVisibilityAndRecovery() {
    var layout = HomeLayout()
    #expect(layout.visible(recordingNeedsAttention: true).first == .recording)
    #expect(layout.visible(recordingNeedsAttention: true).count == 5)
    layout.add(.home)
    layout.add(.home)
    layout.move(from: IndexSet(integer: 5), to: 0)
    #expect(layout.items.first == .home)
    #expect(layout.items.count == 6)
    #expect(HomeLayout(stored: layout.stored) == layout)
    for item in HomeLayout.standard { layout.remove(item) }
    layout.remove(.home)
    #expect(layout.items == [.home])
    #expect(layout.visible(recordingNeedsAttention: true) == [.recording, .home])
    #expect(layout.visible(recordingNeedsAttention: false) == [.home])
    #expect(layout.remaining.count == HomeLayout.Item.allCases.count - 1)
    #expect(HomeLayout(stored: "home,home") == HomeLayout())
    #expect(HomeLayout(stored: "unknown") == HomeLayout())
    #expect(HomeLayout(stored: "music,unknown") == HomeLayout())
  }

  @Test func appResources() throws {
    #expect(UTType.openSABBackup.preferredFilenameExtension == "osab")
    #expect(try #require(AppNotice.openSAB.content).contains("GNU GENERAL PUBLIC LICENSE"))
    let kotlin = try #require(AppNotice.kotlin.content)
    for text in ["JetBrains", "Boost Software License", "Apache License", "Stephen Colebourne", "Guava"] {
      #expect(kotlin.contains(text))
    }
  }

  @Test func passwordRoundTripAndLegacyZIP() async throws {
    let store = BackupStore()
    let secret = "Übung nur zum Test 18"
    let one = try await store.create(menu: "", includeRides: false, password: secret)
    let two = try await store.create(menu: "", includeRides: false, password: secret)
    #expect(one != two)
    #expect(one.range(of: Data("OpenSAB.json".utf8)) == nil)
    let url = URL.temporaryDirectory.appending(path: UUID().uuidString + ".osab")
    defer { try? FileManager.default.removeItem(at: url) }
    try one.write(to: url)
    let copy = try await store.read(url, password: secret.decomposedStringWithCanonicalMapping)
    #expect(copy.rides.isEmpty)
    #expect(copy.version == 1)
    await #expect(throws: BackupError.invalid) { _ = try await store.read(url) }
    await #expect(throws: BackupError.password) { _ = try await store.read(url, password: secret + "X") }
    let plain = try await store.create(menu: "", includeRides: false)
    try plain.write(to: url)
    let legacy = try await store.read(url)
    #expect(legacy.menu == copy.menu)
    await #expect(throws: BackupError.invalid) { _ = try await store.read(url, password: secret) }
  }

  @Test func invalidOrModifiedArchivesNeverRestore() throws {
    let password = "test only - local backup"
    #expect(!BackupProtection.accepts(String(repeating: " ", count: 15)))
    #expect(!BackupProtection.accepts("too short"))
    #expect(!BackupProtection.accepts(String(repeating: "a", count: 1025)))
    let valid = try BackupProtection.seal(Data(repeating: 6, count: 64), password: password)
    for index in [0, 9, 25, 50, valid.count - 1] {
      var damaged = valid
      damaged[index] ^= 1
      #expect(throws: BackupError.self) { try BackupProtection.open(damaged, password: password) }
    }
    #expect(throws: BackupError.invalid) { try BackupProtection.open(valid.prefix(32), password: password) }
  }

  @Test func wristReadNeverRejuvenatesStatus() throws {
    let start = Date(timeIntervalSinceReferenceDate: 12345)
    let first = WristSnapshot(mode: .route, updated: start, example: false, meters: 900)
    let now = start.addingTimeInterval(89)
    let fresh = WristSnapshot.reply(to: WristSnapshot.request, current: first, at: now)
    #expect(WristSnapshot.decode(fresh, after: nil, at: now) == first)
    #expect(WristSnapshot.decode(fresh, after: first, at: now) == nil)
    #expect(WristSnapshot.decode(fresh, after: nil, at: start.addingTimeInterval(-1)) == nil)
    #expect(WristSnapshot.reply(to: Data(), current: first, at: now).isEmpty)
    for current in [nil, first] {
      let later = start.addingTimeInterval(90)
      let reply = WristSnapshot.reply(to: WristSnapshot.request, current: current, at: later)
      let end = try #require(WristSnapshot.decode(reply, after: first, at: later))
      #expect(end.mode == .end && end.meters == nil)
      #expect(WristSnapshot.decode(fresh, after: end, at: later) == nil)
    }
  }

  @Test func haltHapticRequiresFreshApproachAndOptIn() {
    var alert = WristHaltAlert()
    let start = Date.now
    func receive(_ m: Int, _ offset: TimeInterval, _ enabled: Bool = true, demo: Bool = false,
      age: TimeInterval = 0, mode: WristSnapshot.Mode = .route) -> Bool {
      let date = start.addingTimeInterval(offset)
      let state = WristSnapshot(mode: mode, updated: date, example: demo, halt: m)
      return alert.receive(state, at: date.addingTimeInterval(age), enabled: enabled)
    }
    #expect(!receive(500, 0, false))
    #expect(!receive(260, 3))
    #expect(!receive(420, 6))
    #expect(receive(300, 11))
    #expect(!receive(325, 14))
    #expect(!receive(295, 17))
    #expect(!receive(500, 20))
    #expect(!receive(225, 21, demo: true))
    #expect(!receive(500, 22))
    #expect(!receive(225, 24, age: 16))
    #expect(!receive(500, 50))
    #expect(!receive(200, 81))
    #expect(!receive(500, 82))
    #expect(!receive(200, 83, mode: .paused))
    #expect(!receive(150, 84))
  }
}
