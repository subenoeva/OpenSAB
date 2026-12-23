import Foundation
import SABReceipt
import Testing

@testable import OpenSAB

@MainActor struct CockpitLabTests {
  private func wait(_ done: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(8))
    while !done(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(10)) }
    try #require(done())
  }

  @Test func labHonorsHiddenPagesAndDoesNotMutateSource() {
    let profile = ClusterLayout(stored: "weather,-music,navigation")
    let lab = CockpitLabView.source(for: profile)
    #expect(lab.layout.visible == [.weather, .navigation])
    #expect(profile.stored == "weather,-music,navigation")
    #expect(CockpitLabView.source(for: ClusterLayout(stored: "music")).layout.visible == [.music])
  }

  @Test func timedTurnSupersedesRestThenReturnsToConfirmedDetail() async throws {
    let demo = InteractiveSimulation()
    demo.configure(CockpitLabView.source(for: ClusterLayout()))
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.title == "Navigation" }
    demo.press(.select, on: try #require(demo.status.page))
    try await wait { demo.status.page?.cockpit?.icon == 44 }
    let initial = try #require(demo.status.page)
    demo.showNotice(.rest, on: initial)
    try await wait { demo.status.page?.notice == .rest }
    let rest = try #require(demo.status.page)
    demo.showNotice(.turn, on: rest)
    try await wait { demo.status.page?.notice == .turn }
    let turn = try #require(demo.status.page)
    demo.press(.back, on: rest)
    demo.showNotice(.rain, on: turn)
    #expect(demo.status.page === turn)
    let presses = demo.status.presses
    try await wait { demo.status.page != nil && demo.status.page?.notice == nil }
    #expect(demo.status.title == "350 m")
    #expect(demo.status.presses == presses)
    demo.press(.menu, on: turn)
    #expect(demo.status.title == "350 m")
  }

  @Test func revokedNoticeCannotOperateNewSession() async throws {
    let demo = InteractiveSimulation()
    demo.start()
    defer { demo.stop() }
    try await wait { demo.status.page != nil }
    demo.showNotice(.rain, on: try #require(demo.status.page))
    try await wait { demo.status.page?.notice == .rain }
    let old = try #require(demo.status.page)
    #expect(old.notice?.icon == 0)
    demo.returnToHonda()
    try await wait { demo.status.page == nil && demo.status.phase == .hondaMenu }
    demo.reconnect()
    try await wait { demo.status.phase == .hondaMenu && demo.status.assignments == 27 }
    demo.grant()
    try await wait { demo.status.title == "Wetter" }
    demo.showNotice(.turn, on: old)
    #expect(demo.status.page?.notice == nil)
    #expect(!demo.status.busy)
  }
}
