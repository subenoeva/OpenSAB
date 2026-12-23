import Foundation
import SABProtocol
import SABSession
import Testing

@testable import OpenSAB

@MainActor struct InteractiveSimulationTests {
  private func wait(_ done: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(5))
    while !done(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(done())
  }

  @Test func cockpitAcknowledgementAndStaleTap() async throws {
    let demo = InteractiveSimulation()
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.title == "Wetter" }
    let initial = try #require(demo.status.page)
    #expect(demo.status.assignments == 27 && demo.status.command == 2)
    demo.press(.select, on: initial)
    #expect(demo.status.busy && demo.status.title == "Wetter")
    try await wait { demo.status.title == "19 °C" }
    demo.press(.next, on: initial)
    #expect(demo.status.presses == 1)
    let opened = try #require(demo.status.page)
    demo.press(.mute, on: opened)
    #expect(demo.status.page?.cockpit?.volume == 0)
    #expect(demo.status.command == 3)
    demo.press(.mute, on: try #require(demo.status.page))
    #expect(demo.status.page?.cockpit?.volume == 5)
    demo.press(.next, on: try #require(demo.status.page))
    #expect(demo.status.page?.cockpit?.volume == 4)
    demo.stepSample(forward: true, on: try #require(demo.status.page))
    try await wait { demo.status.title == "21 °C" }
  }

  @Test func grantAndReconnect() async throws {
    let demo = InteractiveSimulation()
    demo.scenario = .silent
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.title == "Freigabe fehlt" }
    #expect(demo.status.page == nil)
    demo.grant()
    try await wait { demo.status.title == "Wetter" }
    let sent = demo.status.command
    demo.press(.next, on: try #require(demo.status.page))
    demo.returnToHonda()
    #expect(demo.status.command == sent && demo.status.page == nil)
    demo.reconnect()
    try await wait { demo.status.title == "Honda-Menü" && demo.status.assignments == 27 }
    #expect(demo.status.page == nil && demo.status.command == nil)
    demo.grant()
    try await wait { demo.status.title == "Wetter" }
    demo.reconnect()
    try await wait { demo.status.title == "Freigabe fehlt" }
    demo.stop()
    demo.grant()
    demo.retry()
    #expect(!demo.status.active && demo.status.page == nil)
  }

  @Test func failureAndIndependentRestart() async throws {
    let demo = InteractiveSimulation()
    defer { demo.stop() }
    for scenario in [
      SimulatedBTU.Scenario.noKey, .rejected, .noSubscription, .denied, .pagePending,
    ] {
      demo.scenario = scenario
      demo.start()
      try await wait { demo.status.failure != nil }
      #expect(!demo.status.active && demo.status.page == nil)
      if scenario == .noKey || scenario == .rejected {
        #expect(demo.status.failure == "Simulation fehlgeschlagen · \(scenario.rawValue)")
      }
    }
    demo.mode = .diagnostic
    demo.scenario = .normal
    demo.start()
    try await wait { demo.status.title == "Test A" }
    demo.press(.next, on: try #require(demo.status.page))
    try await wait { demo.status.title == "Test B" }
    demo.mode = .cockpit
    demo.start()
    try await wait { demo.status.title == "Wetter" }
    #expect(demo.status.presses == 0)
  }

  @Test func persistentLayout() {
    var menu = CockpitLayout(stored: "unknown,music,music,-navigation")
    #expect(menu.visible == [.music, .weather, .volume])
    menu.move(from: [0], to: 4)
    #expect(menu.visible == [.weather, .volume, .music])
    menu.set(.music, shown: false)
    menu.set(.weather, shown: false)
    menu.set(.volume, shown: false)
    #expect(menu.visible == [.volume])
    #expect(CockpitLayout(stored: menu.stored) == menu)
    #expect(!CockpitLayout(stored: "-music,-weather,-navigation,-volume").visible.isEmpty)
  }

  @Test func dataChangesDuringPopupAndReconnect() async throws {
    let demo = InteractiveSimulation()
    let gpx = GPXModel(storeURL: URL.temporaryDirectory.appending(path: UUID().uuidString))
    var sources = CockpitSources(
      layout: CockpitLayout(stored: "navigation,-weather"), navigation: gpx.samples)
    demo.configure(sources)
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.title == "Navigation" }
    demo.press(.select, on: try #require(demo.status.page))
    try await wait { demo.status.title == gpx.samples.first?.title }
    let old = try #require(demo.status.page)
    demo.showPopup(on: old)
    #expect(demo.status.busy && demo.status.page?.popup == nil)
    try await wait { demo.status.page?.popup != nil }
    let popup = try #require(demo.status.page)
    gpx.seek(1)
    sources.navigation = gpx.samples
    demo.configure(sources)
    demo.press(.back, on: old)
    #expect(demo.status.page === popup)
    demo.press(.back, on: popup)
    try await wait { demo.status.title == "Ziel erreicht" && demo.status.page?.popup == nil }
    demo.returnToHonda()
    demo.reconnect()
    try await wait { demo.status.phase == .hondaMenu && demo.status.assignments == 27 }
    demo.grant()
    try await wait { demo.status.title == "Ziel erreicht" }
    sources.layout.set(.navigation, shown: false)
    demo.configure(sources)
    try await wait { demo.status.title == "Musik" }
  }

  @Test func announcementOnlyForSelectedPage() async throws {
    let demo = InteractiveSimulation()
    let sample = CockpitSample(title: "8 °C", detail: "Schnee", speech: "Acht Grad")
    var spoken: [String] = []
    demo.speak = { text, level in spoken.append(text + String(level)) }
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.title == "Wetter" }
    demo.configure(CockpitSources(weather: [sample]))
    try await wait { demo.status.detail == "8 °C" }
    demo.open(.weather, on: try #require(demo.status.page))
    try await wait { demo.status.title == "8 °C" }
    for _ in 0..<2 { demo.press(.select, on: try #require(demo.status.page)) }
    #expect(spoken == ["Acht Grad5", "Acht Grad5"])
    demo.showPopup(on: try #require(demo.status.page))
    try await wait { demo.status.page?.popup != nil }
    demo.press(.select, on: try #require(demo.status.page))
    try await wait { demo.status.page?.popup == nil }
    #expect(spoken.count == 2)
  }
}

extension InteractiveSimulationTests {
  @Test func manualExercises() async throws {
    let demo = InteractiveSimulation()
    demo.configure(CockpitSources(layout: CockpitLayout(stored: "garage,sosTest")))
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.title == "Garage · Test" }
    demo.press(.select, on: try #require(demo.status.page))
    try await wait { demo.status.title == "Tor A" }
    let target = try #require(demo.status.page)
    demo.press(.select, on: target)
    try await wait { demo.status.page?.cockpit?.garageConfirming == true }
    demo.press(.select, on: target)
    #expect(demo.status.page?.cockpit?.garageCount == 0)
    demo.press(.select, on: try #require(demo.status.page))
    try await wait { demo.status.page?.cockpit?.garageCount == 1 }
    demo.open(.sosTest, on: try #require(demo.status.page))
    try await wait { demo.status.title == "Test starten" }
    demo.press(.select, on: try #require(demo.status.page))
    let alarm = try #require(demo.status.test)
    #expect(demo.status.countdown == 10)
    demo.reconnect()
    try await wait { demo.status.countdown == 9 && demo.status.phase == .running }
    demo.returnToHonda()
    demo.cancel(alarm)
    #expect(demo.status.countdown == nil)
    demo.grant()
    try await wait { demo.status.title == "Test abgebrochen" }
    demo.press(.select, on: try #require(demo.status.page))
    demo.cancel(alarm)
    #expect(demo.status.countdown == 10)
    demo.press(.back, on: try #require(demo.status.page))
    try await wait { demo.status.test == nil }
  }
}
