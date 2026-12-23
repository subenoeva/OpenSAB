import Foundation
import Testing

@testable import OpenSAB

@MainActor struct Navigation18Tests {
  private func parse(_ body: String, creator: String = "BRouter-test") throws -> GPXRoute {
    try GPXReader.parse(
      Data(
        """
        <gpx xmlns="http://www.topografix.com/GPX/1/1" creator="\(creator)">
        \(body)
        </gpx>
        """.utf8))
  }

  @Test func structuredTrackSymbolsRequireContextAndOnlyOnePlainSymbol() throws {
    let body = """
      <trk><trkseg>
        <trkpt lat="0" lon="0"/>
        <trkpt lat="0" lon=".001"><sym>TL</sym></trkpt>
        <trkpt lat="0" lon=".002"><sym>RNLB3</sym></trkpt>
        <trkpt lat="0" lon=".003"><sym>TSHR</sym></trkpt>
        <trkpt lat="0" lon=".004"><sym>C</sym></trkpt>
        <trkpt lat="0" lon=".005"><sym>TR</sym><sym>TL</sym></trkpt>
        <trkpt lat="0" lon=".006"><sym>T<x/>R</sym></trkpt>
        <trkpt lat="0" lon=".007"><sym>RNDB03</sym></trkpt>
        <trkpt lat="0" lon=".008"><sym>RNDB13</sym></trkpt>
        <trkpt lat="0" lon=".009"><sym>KL</sym></trkpt>
        <trkpt lat="0" lon=".010"><sym>sharp left</sym></trkpt>
        <trkpt lat="0" lon=".011"><sym>TR</sym></trkpt>
      </trkseg></trk>
      """
    let route = try parse(body)
    #expect(
      route.source.markers?.compactMap(\.turn) == [
        .left, .roundabout(3), .sharpRight, .straight, .sharpLeft,
      ])
    let unknown = try parse(body, creator: "unknown")
    #expect(unknown.source.markers?.compactMap(\.turn) == [.sharpLeft])
    let reversed = try route.reversedForGuidance()
    #expect(reversed.source.markers == nil)
    let routeOnly = try parse(
      """
      <rte><rtept lat="0" lon="0"/><rtept lat="0" lon=".001"><sym>C</sym></rtept>
      <rtept lat="0" lon=".002"/></rte>
      """)
    #expect(routeOnly.source.markers == nil)
  }

  @Test func planningOffersOnlyDistinctLandmarksInTravelOrder() throws {
    let route = try parse(
      """
      <trk><trkseg>
        <trkpt lat="0" lon="0"/>
        <trkpt lat="0" lon=".001"><name>A</name></trkpt>
        <trkpt lat="0" lon=".002"><name>B</name><sym>TR</sym></trkpt>
        <trkpt lat="0" lon=".003"><name>C</name></trkpt>
        <trkpt lat="0" lon=".004"><name>D</name></trkpt>
      </trkseg><trkseg>
        <trkpt lat="1" lon=".005"/>
        <trkpt lat="1" lon=".006"><name>E</name></trkpt>
      </trkseg></trk>
      """)
    var plan = TourPlan()
    #expect(plan.landmarks(on: route).compactMap(\.label) == ["A", "C"])
    plan.reversed = true
    let points = plan.landmarks(on: route)
    #expect(points.compactMap(\.label) == ["C", "A"])
    let place = try #require(points.first)
    plan.breaks.append(.init(name: "Halt", meters: place.meters(on: route), minutes: 15))
    #expect(plan.isValid(on: route))
    #expect(plan.landmarks(on: route).compactMap(\.label) == ["A"])
    let stop = try #require(plan.stops(on: route).first(where: { $0.pause != nil }))
    #expect(abs(stop.point.lon - 0.003) < 0.00001)
  }

  @Test func compactSpeechFindsGapPastMutedBend() throws {
    let route = try parse(
      """
      <trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon=".001"/>
      <trkpt lat=".001" lon=".001"/></trkseg><trkseg>
      <trkpt lat="1" lon="0"/><trkpt lat="1" lon=".02"/></trkseg></trk>
      """)
    let model = GPXGuidance(route: route)
    model.simulate(route.legs[0].from)
    model.begin(model.at(0))
    #expect(model.hint?.identity == "bend-1")
    #expect(model.spokenHint(compact: true, stops: true)?.identity == "gap-2")
  }

  @Test func localBearingUsesSelectedPointAcrossDateLineAndClearsOnEntry() throws {
    let route = try parse(
      """
      <trk><trkseg><trkpt lat="0" lon="-179.99"/>
      <trkpt lat="0" lon="-179.98"/></trkseg></trk>
      """)
    let model = GPXGuidance(route: route)
    model.simulate(GPXPoint(lat: 0, lon: 179.99))
    model.begin(model.at(0))
    #expect(model.returnBearing == "Osten")
    #expect(!model.routing && model.road == nil)
    model.simulate(route.legs[0].from)
    #expect(model.returnBearing == nil)
  }

  @MainActor private final class Speaker: CockpitSpeaker {
    var messages = [String]()
    func speak(_ text: String, volume: Float) -> Bool {
      messages.append(text)
      return true
    }
    func stop() {}
  }

  @Test func speechAllowsDistinctNearTurnsAndExplicitRepeatButNeverReplaysAfterInterrupt() {
    let output = Speaker()
    let audio = HelmetAudio(speech: CockpitSpeech(speaker: output)) {
      HelmetRoute(kind: .bluetooth, name: "Test", id: "fake")
    }
    audio.setForeground(true)
    audio.setEnabled(true)
    let far = GPXGuidance.Hint("Weit", key: "turn-1", ahead: 72)
    let near = GPXGuidance.Hint("Nah", key: "turn-1", ahead: 68)
    let next = GPXGuidance.Hint("Weiter", key: "turn-2", ahead: 33)
    let time = ContinuousClock.now
    audio.guide(far, now: time)
    audio.guide(near, now: time)
    audio.guide(far, now: time)
    audio.guide(near, now: time)
    audio.guide(next, now: time)
    audio.guide(next, repeatNow: true, now: time)
    audio.guide(.init("Folgen", key: "follow"), now: time)
    audio.interruption(true)
    audio.interruption(false)
    audio.guide(next, repeatNow: true, now: time)
    #expect(output.messages == ["Weit", "Nah", "Weiter", "Weiter"])
    audio.setEnabled(true)
    audio.guide(next, now: time)
    #expect(output.messages.count == 5)
  }
}
