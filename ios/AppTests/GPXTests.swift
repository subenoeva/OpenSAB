import Foundation
import Testing

@testable import OpenSAB

struct GPXTests {
  private func parse(_ text: String) throws -> GPXRoute {
    try GPXReader.parse(Data(text.utf8))
  }

  @Test func prefixedTrackWinsAndBreaksStaySeparate() throws {
    let source = """
      <?xml version="1.0" encoding="UTF-8"?>
      <g:gpx xmlns:g="http://www.topografix.com/GPX/1/1" xmlns:other="urn:other">
        <g:wpt lat="3" lon="4"/><g:wpt lat="3" lon="5"/>
        <g:rte><g:rtept lat="3" lon="4"/><g:rtept lat="3" lon="5"/></g:rte>
        <g:trk><g:name>Leer</g:name><g:trkseg/></g:trk>
        <g:trk><g:name> Küste &amp; <![CDATA[Meer]]> </g:name>
          <g:trkseg>
            <g:trkpt lat="0" lon="0"/>
            <g:trkpt lat="0" lon="0"/>
            <other:trkpt lat="59" lon="23"/>
            <g:trkpt lat="0" lon="0.001"/>
          </g:trkseg>
          <g:trkseg><g:trkpt lat="33" lon="14"/></g:trkseg>
          <g:trkseg><g:trkpt lat="4" lon="7"/><g:trkpt lat="4.001" lon="7"/></g:trkseg>
        </g:trk>
        <g:trk><g:trkseg><g:trkpt lat="8" lon="10"/><g:trkpt lat="9" lon="11"/></g:trkseg></g:trk>
      </g:gpx>
      """
    let route = try parse(source)
    #expect(route.name == "Küste & Meer")
    #expect(route.isSegmented)
    #expect(route.source.segments.count == 2)
    #expect(route.legs.count == 2)
    #expect(route.legs.map(\.destinationNumber) == [2, 4])
    #expect(route.legs.allSatisfy { $0.startsSegment })
    #expect(abs(route.length - 222.39) < 0.1)
    #expect(route.legs[0].bearing == 90)
    #expect(route.legs[1].bearing == 0)
    #expect(route.index(at: route.legs[0].end) == 1)
    #expect(route.index(at: route.length) == 2)
    #expect(route.plot.lines[0].end != route.plot.lines[1].start)
  }

  @Test func routeAndWaypointFallbacks() throws {
    let route = try parse(
      """
      <gpx xmlns="http://www.topografix.com/GPX/1/0">
        <rte><name>Test</name><rtept lat="-90" lon="180"/><rtept lat="-89" lon="180"/></rte>
        <trk><trkseg><trkpt lat="0" lon="0"/></trkseg></trk>
      </gpx>
      """)
    #expect(route.name == "Test")
    #expect(abs(route.length - 111_195) < 1)
    #expect(route.plot.bounds.height == 1)
    let waypoints = try parse(
      """
      <gpx><wpt lat="0" lon="179.999"/><wpt lat="0" lon="-179.999"/></gpx>
      """)
    #expect(abs(waypoints.length - 222.39) < 0.1)
    #expect(abs(waypoints.plot.bounds.width - 0.002) < 0.00001)
    #expect(abs(waypoints.plot.position(at: 0, fraction: 0.5).x - 0.001) < 0.00001)
    #expect(waypoints.name == "GPX-Strecke")
  }

  @Test func invalidShapesCannotBeUsed() {
    for value in [
      "<gpx/>",
      "<gpx><wpt lat='0' lon='0'/></gpx>",
      "<gpx><wpt lat='0' lon='180'/><wpt lat='0' lon='-180'/></gpx>",
      "<gpx><rte><rtept lat='0' lon='0'/><rtept lat='0' lon='0'/></rte></gpx>",
      "<gpx><trk><trkseg><trkpt lat='0' lon='0'/></trkseg><trkseg><trkpt lat='1' lon='2'/></trkseg></trk></gpx>",
      "<gpx><extensions><wpt lat='1' lon='1'/><wpt lat='2' lon='2'/></extensions></gpx>",
    ] {
      #expect(throws: GPXError.noPath) { try parse(value) }
    }
  }

  @Test func invalidCoordinatesRejectTheWholeFile() {
    for attributes in [
      "", "lat='1'", "lat='' lon='1'", "lat='90.0001' lon='1'", "lat='-91' lon='1'",
      "lat='1' lon='180.1'", "lat='1' lon='-181'", "lat='nan' lon='1'",
      "lat='1e400' lon='1'", "lat='-inf' lon='1'", "lat='52,3' lon='1'",
    ] {
      #expect(throws: GPXError.coordinate) {
        try parse("<gpx><wpt lat='1' lon='2'/><wpt lat='2' lon='2'/><wpt \(attributes)/></gpx>")
      }
    }
  }

  @Test func invalidOrUnsafeXMLIsRejected() {
    let normal = "<gpx><wpt lat='1' lon='2'/><wpt lat='2' lon='2'/></gpx>"
    for xml in [
      "<html/>", "<gpx xmlns='urn:bogus'/>", "<gpx><rte></gpx>", normal + "<extra/>",
      "<!DOCTYPE gpx>" + normal,
      "<!DOCTYPE gpx [<!ENTITY x 'boom'>]>" + normal,
      "<!DOCTYPE gpx SYSTEM 'file:///example.dtd'>" + normal,
      "<?xml version='1.0' encoding='ISO-8859-1'?>" + normal,
      "<gpx>" + String(repeating: "<a>", count: 60) + String(repeating: "</a>", count: 60)
        + "</gpx>",
    ] {
      #expect(throws: GPXError.xml) { try parse(xml) }
    }
    #expect(throws: GPXError.xml) { try GPXReader.parse(Data([0xFF, 0xFE, 0, 0])) }
  }

  @Test func byteAndPointLimits() {
    #expect(throws: GPXError.size) {
      try GPXReader.parse(Data(repeating: 32, count: GPXReader.maxBytes + 1))
    }
    let tooMany = String(repeating: "<wpt lat='1' lon='0'/>", count: GPXReader.maxPoints + 1)
    #expect(throws: GPXError.pointLimit) { try parse("<gpx>\(tooMany)</gpx>") }
  }

  @MainActor @Test func playbackAndCockpit() {
    let model = GPXModel(storeURL: URL.temporaryDirectory.appending(path: UUID().uuidString))
    #expect(!model.isImported)
    #expect(model.samples.count == 5)
    #expect(model.bearing == model.route.legs[0].bearing)
    #expect(model.bearing(at: 4) == model.route.legs[4].bearing)
    #expect(model.bearing(at: -1) == nil)
    #expect(model.bearing(at: 5) == nil)
    model.play()
    model.advance(seconds: 1)
    model.pause()
    let progress = model.progress
    #expect(progress > 0)
    model.advance(seconds: 10)
    #expect(model.progress == progress)
    model.rate = 2
    model.play()
    model.advance(seconds: 0.5)
    #expect(abs(model.progress - progress * 2) < 1e-10)
    model.pause()
    model.previous()
    #expect(model.progress == 0)
    model.previous()
    #expect(model.progress == 0)
    model.next()
    #expect(model.index == 1)
    #expect(model.bearing == model.route.legs[1].bearing)
    model.previous()
    #expect(model.index == 0)
    model.seek(0.5)
    model.seek(.nan)
    #expect(model.progress == 0.5)
    model.play()
    model.advance(seconds: 500)
    #expect(!model.isPlaying)
    #expect(model.hasArrived)
    #expect(model.samples.count == 1)
    #expect(model.samples.first?.title == "Ziel erreicht")
    #expect(model.bearing == nil)
    model.previous()
    #expect(model.samples.count == 1)
    #expect(model.samples.first?.detail.contains("Ziel") == true)
    model.next()
    #expect(model.hasArrived)
    model.play()
    #expect(model.progress == 0)
    model.pause()
    #expect(GPXModel.distance(1_500) == "1,5 km")
    #expect(GPXModel.compass(359).name == "Norden")
  }

  @MainActor @Test func persistenceIsPrivateAndInvalidImportPreservesOldRoute() async throws {
    let dir = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let storeURL = dir.appending(path: "Local/route.json")
    let url = dir.appending(path: "Meine Tour.gpx")
    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: dir) }
    let model = GPXModel(storeURL: storeURL)
    let xml = """
      <gpx><metadata><name>Privat</name></metadata>
      <wpt lat="1" lon="2"><time>2026-01-02T03:04:05Z</time></wpt><wpt lat="2" lon="2"/></gpx>
      """
    try Data(xml.utf8).write(to: url)
    model.play()
    await model.importFile(url)
    #expect(model.error == nil)
    #expect(!model.isPlaying)
    #expect(model.isImported)
    #expect(model.route.name == "Meine Tour")
    #expect(model.samples.first?.speech.contains("Meine Tour") == false)
    let json = try String(contentsOf: storeURL, encoding: .utf8)
    #expect(!json.contains("Privat"))
    #expect(!json.contains("2026"))
    #expect(!json.contains(".gpx"))
    try Data(repeating: 32, count: GPXReader.maxBytes + 1).write(to: url)
    await model.importFile(url)
    #expect(model.error == GPXError.size.rawValue)
    #expect(model.isImported)
    #expect(model.route.name == "Meine Tour")
    let reopened = GPXModel(storeURL: storeURL)
    while reopened.isBusy { await Task.yield() }
    #expect(reopened.isImported)
    #expect(reopened.route.length == model.route.length)
    await reopened.deleteImport()
    #expect(reopened.error == nil)
    #expect(!reopened.isImported)
    #expect(reopened.route.name == GPXRoute.example.name)
    #expect(!FileManager.default.fileExists(atPath: storeURL.path))
    #expect(FileManager.default.fileExists(atPath: url.path))
  }
}
