import Foundation
import Testing

@testable import OpenSAB

@MainActor struct GPXMarkerTests {
  private func parse(_ body: String) throws -> GPXRoute {
    try GPXReader.parse(
      Data("<gpx xmlns='http://www.topografix.com/GPX/1/1' xmlns:x='urn:ignore'>\(body)</gpx>".utf8)
    )
  }

  private let sample = """
    <wpt lat='0.00005' lon='0.005'><name>Aussicht</name></wpt>
    <wpt lat='0' lon='0.005'><name>Duplikat</name></wpt>
    <wpt lat='9' lon='-3'><name>Unbeteiligt</name></wpt>
    <rte><rtept lat='0' lon='0'/><rtept lat='0' lon='0.006'><sym>left</sym></rtept><rtept lat='0' lon='0.01'/></rte>
    <trk><trkseg>
      <trkpt lat='0' lon='0'/>
      <trkpt lat='0' lon='0'><sym>left</sym></trkpt>
      <trkpt lat='0' lon='0.007'><cmt>Musterstraße</cmt><sym>roundabout_e3</sym></trkpt>
      <trkpt lat='0' lon='0.008'><x:sym>left</x:sym><extensions><sym>left</sym></extensions></trkpt>
      <trkpt lat='0' lon='0.01'><sym>right</sym></trkpt>
    </trkseg></trk>
    """

  @Test func importsOnlyMatchingMarkersAndNoRawXML() throws {
    let route = try parse(sample)
    let markers = try #require(route.source.markers)
    try #require(markers.count == 2)
    #expect(markers[0].label == "Aussicht")
    #expect(abs(markers[0].meters(on: route) - route.length * 0.5) < 1)
    #expect(markers[1].turn == .roundabout(3))
    #expect(markers[1].label == "Musterstraße")
    let data = try JSONEncoder().encode(route.source)
    #expect(!String(decoding: data, as: UTF8.self).contains("Unbeteiligt"))
    #expect(try GPXRoute(JSONDecoder().decode(GPXSource.self, from: data)).source == route.source)
    let filtered = try RidePrivacy(radius: 0).filtered(route)
    #expect(filtered.source.markers == nil)
  }

  @Test func optInFollowsTheCurrentTrackAndNeverAnnouncesLabels() throws {
    let route = try parse(sample)
    let navigation = GPXGuidance(route: route)
    navigation.demo()
    navigation.begin(try #require(navigation.choices.first))
    #expect(navigation.maneuver == nil)
    #expect(navigation.place?.contains("Aussicht") == true)
    navigation.useTurns = true
    #expect(navigation.cue?.contains("Kreisverkehr · 3. Ausfahrt") == true)
    #expect(navigation.cue?.contains("Musterstraße") == false)
    navigation.simulate(navigation.at(route.length * 0.68).point)
    #expect(navigation.place == nil)
    #expect(navigation.hint?.key.hasSuffix("-near") == true)
    navigation.simulate(navigation.at(route.length * 0.72).point)
    #expect(navigation.maneuver == nil)
    navigation.detour()
    #expect(navigation.maneuver == nil && navigation.place == nil)
    navigation.chooseAgain()
    navigation.setReversed(true)
    #expect(!navigation.useTurns)
    #expect(navigation.route.source.markers?.count == 1)
    #expect(navigation.route.source.markers?.first?.label == "Aussicht")
  }

  @Test func disconnectedSegmentsAndLoopsNeverBorrowTurns() throws {
    let route = try parse(
      """
      <wpt lat='0' lon='0.001'><name>Mehrdeutig</name></wpt>
      <trk>
        <trkseg><trkpt lat='0' lon='0'/><trkpt lat='0' lon='0.002'><sym>right</sym></trkpt></trkseg>
        <trkseg>
          <trkpt lat='0' lon='0'/><trkpt lat='0' lon='0.001'><sym>left</sym></trkpt>
          <trkpt lat='0' lon='0.002'/>
        </trkseg>
      </trk>
      """)
    #expect(route.source.markers?.count == 1)
    #expect(route.source.markers?.first?.leg == 1)
    let model = GPXGuidance(route: route)
    model.useTurns = true
    model.demo()
    model.begin(model.at(route.length * 0.35))
    #expect(model.maneuver == nil)
    #expect(model.cue?.contains("GPX-Lücke") == true)
  }

  @Test func routeOnlyAndInvalidSymbols() throws {
    let route = try parse(
      """
      <rte>
        <rtept lat='0' lon='0'/>
        <rtept lat='0' lon='0.001'><name>Links abbiegen</name></rtept>
        <rtept lat='0' lon='0.002'><sym>roundabout_e0</sym></rtept>
        <rtept lat='0' lon='0.003'><sym>right_sharp</sym></rtept>
        <rtept lat='0' lon='0.004'/>
      </rte>
      """)
    #expect(route.source.markers?.compactMap(\.turn) == [.sharpRight])
    #expect(route.source.markers?.first?.turn == nil)
    #expect(GPXMarker.Turn(symbol: "roundabout_e99") == nil)
    #expect(GPXMarker.Turn(symbol: "Left now!") == nil)
    #expect(GPXMarker.clean("Name\u{202e}Umkehr") == nil)
  }

  @Test func stopsRemainAnonymousAndYieldToNavigation() throws {
    let model = GPXGuidance(route: try parse(sample))
    let schedule = TourPlan(
      departure: Date(timeIntervalSince1970: 0), speed: 40, pauses: 15,
      breaks: [.init(name: "Privates Ziel", meters: 600, minutes: 25)])
    model.prepareSchedule(schedule)
    model.demo()
    model.begin(try #require(model.choices.first))
    #expect(model.spokenHint(compact: true, stops: false) == nil)
    let announcement = try #require(model.spokenHint(compact: true, stops: true))
    #expect(announcement.text.contains("Geplanter Halt"))
    #expect(!announcement.text.contains("Privates Ziel"))
    model.simulate(model.at(450).point)
    #expect(model.spokenHint(compact: true, stops: true)?.key == announcement.key)
    model.useTurns = true
    #expect(model.spokenHint(compact: true, stops: true)?.key.hasPrefix("gpx-turn-") == true)
  }

  @Test func corruptMarkerCannotInvalidateLegAccess() throws {
    var source = try parse(sample).source
    for invalid in [
      GPXMarker(leg: -1, fraction: 1, turn: .left, label: nil),
      GPXMarker(leg: 0, fraction: 1, turn: .roundabout(-2), label: nil),
      GPXMarker(leg: 0, fraction: 1.1, turn: nil, label: "Ort"),
      GPXMarker(leg: 0, fraction: 0.3, turn: .left, label: nil),
    ] {
      source.markers = [invalid]
      #expect(throws: GPXError.read) { try GPXRoute(source) }
    }
  }
}
