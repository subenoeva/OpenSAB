import Foundation
import SABProtocol
import SABReceipt
import SABSession
import Testing

@testable import OpenSAB

/// Emulate Core Bluetooth holding a control write until capacity returns.
@MainActor private final class BlockedStandTransport: Transport {
  let bike = SimulatedBTU()
  var receive: ((Event) -> Void)? {
    get { bike.receive }
    set { bike.receive = newValue }
  }
  var blocked = false
  private(set) var held: Bytes?
  private(set) var cancellations = 0

  func perform(_ operation: GATTOperation) {
    if blocked, case .write(.control, let bytes) = operation {
      #expect(held == nil)
      held = bytes
    } else {
      bike.perform(operation)
    }
  }

  func cancelPendingControl() {
    cancellations += 1
    held = nil
  }

  func release() {
    blocked = false
    guard let held else { return }
    self.held = nil
    bike.perform(.write(.control, held))
  }

  func close() {
    held = nil
    bike.close()
  }
}

@MainActor struct ClusterTests {
  private func wait(_ condition: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(5))
    while !condition(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(condition())
  }

  @Test func standLayoutRestoresValidPagesAndNeverHidesLastOne() throws {
    let suite = UUID().uuidString
    let prefs = try #require(UserDefaults(suiteName: suite))
    defer { prefs.removePersistentDomain(forName: suite) }
    var layout = ClusterLayout.load(from: prefs)
    #expect(layout.visible == [.navigation, .weather, .music])
    layout.set(.weather, shown: false)
    layout.move(from: IndexSet(integer: 2), to: 0)
    #expect(layout.visible == [.music, .navigation])
    layout.set(.navigation, shown: false)
    layout.set(.music, shown: false)
    #expect(layout.visible == [.music])
    layout.move(from: IndexSet(integer: 1), to: 3)
    layout.set(.weather, shown: true)
    #expect(layout.order == [.music, .weather, .navigation])
    layout.save(to: prefs)
    let restored = ClusterLayout.load(from: prefs)
    #expect(restored == layout)
    layout.move(from: IndexSet(integer: 9), to: 0)
    layout.move(from: IndexSet(integer: 0), to: -1)
    #expect(restored == layout)
    ClusterLayout().save(to: prefs)
    #expect(ClusterLayout.load(from: prefs) == ClusterLayout())
    #expect(ClusterLayout(stored: "-music,-weather,-navigation") == ClusterLayout())
    #expect(ClusterLayout(stored: "garage,sosTest") == ClusterLayout())
    #expect(ClusterLayout(stored: "music,music,-music,unused").visible == [.music])
    #expect(ClusterLayout(stored: "-weather,navigation,weather").visible == [.navigation])
  }

  @Test func standLayoutStaysBoundToSessionAndReceipt() async throws {
    let bike = SimulatedBTU()
    let feed = ClusterFeed()
    feed.navigation = "Privat"
    feed.weather = "17 C"
    var layout = ClusterLayout(stored: "weather,-navigation,music")
    let display = ClusterDisplay(feed: feed, layout: layout)
    let session = Session(simulation: false, projection: display.projection)
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { display.page?.stand?.text == "Wetter" }
    let oldPage = try #require(display.page)
    layout.set(.weather, shown: false)
    #expect(display.layout.visible == [.weather, .music])
    #expect(display.projection.standValues?().0 == nil)
    bike.input(.previous)
    try await wait { display.page?.stand?.text == "Musik" }
    bike.input(.next)
    try await wait { display.page?.stand?.text == "Wetter" }
    #expect(!display.projection.pressStand(.select, on: oldPage))
    session.stop()
    let newBike = SimulatedBTU()
    let next = ClusterDisplay(feed: feed, layout: layout)
    let second = Session(simulation: false, projection: next.projection)
    second.begin(newBike, profile: newBike.profile, vault: newBike.vault)
    defer { second.stop() }
    try await wait { next.page?.stand?.text == "Musik" }
    let sole = try #require(next.page)
    #expect(!next.projection.pressStand(.select, on: oldPage))
    #expect(!next.projection.pressStand(.next, on: sole))
    #expect(next.projection.pressStand(.select, on: sole))
    try await wait { next.page?.stand?.text == "Kein Musiktitel" }
    #expect(next.projection.standValues?().1 == nil)
  }

  @Test func conservativeText() {
    #expect(ClusterFeed.line("  Äpfel\r\nß\0🛵 Café  ") == "Aepfel ss Cafe")
    #expect(ClusterFeed.line("−3 °C – Köln") == "-3 C - Koeln")
    #expect(ClusterFeed.line("🛵") == nil)
    #expect(ClusterFeed.line(nil) == nil)
    #expect(
      ClusterFeed.line(String(repeating: "ü", count: 15)) == String(repeating: "ue", count: 15))
    #expect(
      ClusterFeed.line(String(repeating: "a", count: 31)) == String(repeating: "a", count: 27)
        + "...")
  }

  @Test func explicitOptInOnly() throws {
    let radio = BluetoothController()
    radio.chooseCluster(true)
    #expect(!radio.clusterEnabled)
    radio.diagnostic = false
    radio.chooseCluster(true)
    #expect(!radio.clusterEnabled)
    radio.chooseEngine(.kmp)
    radio.chooseCluster(true)
    #expect(radio.clusterEnabled)
    radio.chooseEngine(.swift)
    #expect(!radio.clusterEnabled)
    radio.chooseEngine(.kmp)
    radio.chooseCluster(true)
    radio.diagnostic = true
    #expect(!radio.clusterEnabled && radio.engine == .swift)
    let suite = UUID().uuidString
    let prefs = try #require(UserDefaults(suiteName: suite))
    defer { prefs.removePersistentDomain(forName: suite) }
    let policy = ReconnectPolicy(prefs)
    policy.select(UUID(), diagnostic: false)
    let bike = UUID()
    policy.select(bike, diagnostic: false, engine: .kmp, persistIntent: false)
    #expect(policy.known == bike && policy.intended == nil && policy.engine == .swift)
  }

  @Test func requireMeasuredProfile() {
    let display = ClusterDisplay(feed: ClusterFeed())
    let adapter = display.projection
    adapter.prepare(writeLimit: 244, resumeInHondaMenu: false)
    var rejected = false
    adapter.start(series: "0536", firmware: "10.02", display: [7]) { action in
      if case .failed = action { rejected = true }
      if case .send = action { Issue.record("Unexpected operation") }
    }
    #expect(rejected && display.page == nil)
    adapter.end(nil, failed: true)
  }

  @Test func revokeTitleWhileTransportWaitsForWriteCapacity() async throws {
    let link = BlockedStandTransport()
    let feed = ClusterFeed()
    feed.music = "Privater Titel"
    let display = ClusterDisplay(feed: feed)
    let session = Session(simulation: false, projection: display.projection)
    session.begin(link, profile: link.bike.profile, vault: link.bike.vault)
    defer { session.stop() }
    try await wait { display.page?.stand?.text == "Navigation" }
    link.bike.input(.previous)
    try await wait { display.page?.stand?.text == "Musik" }
    link.blocked = true
    link.bike.input(.select)
    try await wait { link.held != nil }
    let old = try #require(link.held)
    let title = Data("Privater Titel".utf8)
    #expect(Data(old).range(of: title) != nil)
    feed.weather = "17 C"
    #expect(link.cancellations == 0)
    feed.music = nil
    let replacement = try #require(link.held)
    #expect(link.cancellations == 1)
    #expect(Data(replacement).range(of: title) == nil)
    #expect(Data(replacement).range(of: Data("Kein Musiktitel".utf8)) != nil)
    link.receive?(.done(.write(.control, old), []))
    link.receive?(.notification(.control, [1, old[1], 0]))
    #expect(display.page == nil)
    link.release()
    try await wait { display.page?.stand?.text == "Kein Musiktitel" }
    #expect(link.cancellations == 1)
  }

  @Test func sameStandSessionWithInMemoryBTU() async throws {
    let bike = SimulatedBTU()
    let feed = ClusterFeed()
    feed.navigation = "Privatweg"
    let display = ClusterDisplay(feed: feed)
    let adapter = display.projection
    let session = Session(simulation: false, projection: adapter)
    var frames: [ContinuousClock.Instant] = []
    adapter.observe = { action in
      guard case .send(.write(.control, let bytes)) = action, bytes.first != 10 else { return }
      #expect(bytes.first == 1)
      frames.append(.now)
    }
    bike.scenario = .silent
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    try await wait { session.phase == .grant }
    #expect(display.page == nil && frames.isEmpty)
    bike.scenario = .pagePending
    bike.input(.grant)
    try await wait { session.sent == "Cockpit" }
    #expect(display.page == nil)
    bike.receive?(.notification(.control, [1, 3, 0]))
    #expect(display.page == nil)
    bike.receive?(.notification(.control, [1, 2, 0]))
    let first = try #require(display.page)
    #expect(first.stand?.text == "Navigation" && session.mirrorPage == nil)
    for button in [Input.back, .grant, .honda, .volumeUp, .mute, .menu] {
      #expect(!adapter.pressStand(button, on: first))
    }
    bike.scenario = .normal
    #expect(adapter.pressStand(.select, on: first))
    #expect(!adapter.pressStand(.select, on: first))
    feed.navigation = "Geheimweg"
    try await wait { display.page?.stand?.text == "Geheimweg" }
    #expect(frames.count == 2)
    if frames.count == 2 { #expect(frames[0].duration(to: frames[1]) >= .milliseconds(500)) }
    let details = try #require(display.page)
    feed.weather = "17 °C"
    #expect(display.page === details)
    bike.input(.next)
    try await wait { display.page?.stand?.text == "17 C" }
    let weather = try #require(display.page)
    #expect(!adapter.pressStand(.next, on: details))
    #expect(adapter.pressStand(.next, on: weather))
    bike.input(.honda)
    #expect(session.phase == .returned && display.page == nil)
    try await Task.sleep(for: .milliseconds(550))
    #expect(frames.count == 3)
    bike.input(.grant)
    try await wait { display.page?.stand?.text == "17 C" }
    #expect(!adapter.pressStand(.next, on: weather))
    let reports = try JSONEncoder().encode(session.report)
    let json = String(decoding: reports, as: UTF8.self)
    for privateText in ["Geheimweg", "Privatweg", "Wetter", "Navigation", "17 C"] {
      #expect(!json.contains(privateText))
    }
    let old = try #require(display.page)
    bike.interrupt(.lost)
    #expect(display.page == nil)
    feed.weather = nil
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    try await wait { display.page?.stand?.text == "Kein Wetterwert" }
    #expect(!adapter.pressStand(.back, on: old))
  }
}
