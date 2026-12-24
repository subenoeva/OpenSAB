import Foundation
import Testing

@testable import OpenSAB

#if canImport(UIKit)
  import UIKit
#endif

struct RideTests {
  private func track() throws -> GPXRoute {
    let points = (0...20).map { i in
      GPXPoint(
        lat: 0, lon: Double(i) / 1_000,
        elevation: 70 + Double(i) * 2,
        time: Date(timeIntervalSince1970: 1_712_345_678 + Double(i) * 10))
    }
    return try GPXRoute(GPXSource(name: "Geheimer Ausgangspunkt", segments: [points]))
  }

  private let xml = """
    <gpx xmlns="http://www.topografix.com/GPX/1/1">
      <metadata><name>Geheim</name></metadata>
      <trk><name>Tour</name><trkseg>
        <trkpt lat="47.5" lon="11.1">
          <ele>652.75</ele><time>2026-04-04T10:00:00.500Z</time>
          <extensions><ele>1024</ele><private>Geheim</private></extensions>
        </trkpt>
        <trkpt lat="47.5" lon="11.2"><ele><![CDATA[668.5]]></ele><time>2026-04-04T12:05:00+02:00</time></trkpt>
      </trkseg></trk>
    </gpx>
    """

  @Test func boundedMeasurementsAndTimeZones() throws {
    let route = try GPXReader.parse(Data(xml.utf8))
    #expect(route.plot.heightRange == 652.75...668.5)
    let analysis = RideAnalysis(route: route)
    #expect(analysis.total.duration == 299.5)
    #expect(analysis.total.ascent == 15.75)
    #expect(analysis.total.descent == 0)
    #expect(analysis.curves == nil)
    let invalid = xml.replacingOccurrences(of: "652.75", with: "1e999")
      .replacingOccurrences(of: "2026-04-04T10:00:00.500Z", with: "ungültig")
    let broken = try GPXReader.parse(Data(invalid.utf8))
    #expect(broken.plot.heightRange == nil)
    #expect(broken.legs.first?.from.elevation == nil)
    #expect(broken.legs.first?.from.time == nil)
    #expect(RideAnalysis(route: broken).total.duration == nil)
    #expect(RideAnalysis(route: broken).total.ascent == nil)
  }

  @MainActor @Test func demoProvidesElevationTimesAndPrivatePreviewWithoutSaving() throws {
    let demo = RideAnalysis.example
    #expect(demo.route.isExample)
    #expect(demo.route.plot.heightRange != nil)
    #expect(demo.total.duration != nil)
    #expect(demo.splits.count > 1)
    #expect((demo.curves ?? 0) > 0)
    let export = try RideExport(demo.route, privacy: RidePrivacy())
    #expect(export.analysis.route.isExample)
    #expect(export.analysis.route.length < demo.route.length)
    let file = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let model = GPXModel(storeURL: file)
    model.replay(demo.route)
    #expect(!model.isImported)
    #expect(model.isPlaying)
    model.endReplay()
    #expect(!FileManager.default.fileExists(atPath: file.path))
  }

  @Test func kilometreSplitsAndGaps() throws {
    let ride = RideAnalysis(route: try track())
    #expect(ride.splits.count == 3)
    #expect(ride.splits.first?.length == 1_000)
    #expect(abs(ride.splits.reduce(0) { $0 + $1.length } - ride.route.length) < 0.0001)
    #expect(abs(ride.splits.reduce(0) { $0 + ($1.duration ?? 0) } - 200) < 0.0001)
    #expect(abs(ride.splits.reduce(0) { $0 + ($1.ascent ?? 0) } - 40) < 0.0001)
    #expect(abs((ride.total.speed ?? 0) - 40.03) < 0.01)
    let points = ride.route.source.segments[0]
    let sparse = try GPXRoute(
      GPXSource(
        name: "Abschnitte", segments: [Array(points.prefix(3)), Array(points.suffix(3))]))
    let analysis = RideAnalysis(route: sparse)
    #expect(analysis.total.duration == 40)
    #expect(analysis.total.ascent == 8)
    #expect(analysis.splits.count == 1)
    #expect(analysis.splits.first?.duration == 40)
    let reverse = try GPXRoute(GPXSource(name: "Rückweg", segments: [points.reversed()]))
    #expect(RideAnalysis(route: reverse).total.duration == nil)
    #expect(RideAnalysis(route: reverse).total.descent == 40)
  }

  @Test func curvesRequireContinuousDensePoints() throws {
    let points = [
      GPXPoint(lat: 0, lon: 0),
      GPXPoint(lat: 0, lon: 0.0003),
      GPXPoint(lat: 0.0003, lon: 0.0003),
      GPXPoint(lat: 0.0003, lon: 0.0006),
    ]
    let bend = try GPXRoute(GPXSource(name: "Kurven", segments: [points]))
    #expect(RideAnalysis(route: bend).curves == 2)
    let broken = try GPXRoute(
      GPXSource(
        name: "Lücke",
        segments: [
          Array(points.prefix(2)), Array(points.suffix(2)),
        ]))
    #expect(RideAnalysis(route: broken).curves == nil)
    let huge = try GPXRoute(
      GPXSource(
        name: "Lang",
        segments: [
          [
            GPXPoint(lat: 0, lon: 0), GPXPoint(lat: 0, lon: 179),
          ]
        ]))
    #expect(RideAnalysis(route: huge).splits.isEmpty)
  }

  @Test func zonesTrimStartEndAndStopAndRemovePersonalMetadata() throws {
    let route = try track()
    let privacy = RidePrivacy(radius: 200, stopIndex: 9)
    let export = try RideExport(route, privacy: privacy)
    let filtered = export.analysis.route
    #expect(filtered.source.segments.count == 2)
    #expect(filtered.length < route.length)
    #expect(filtered.name == "OpenSAB")
    let centers = [route.legs[0].from, route.legs[9].to, route.legs[19].to]
    for point in filtered.source.segments.joined() {
      #expect(point.time == nil)
      #expect(point.elevation != nil)
      for center in centers { #expect(center.leg(to: point).meters > 200) }
    }
    for format in [RideFormat.gpx, .geoJSON, .csv] {
      let text = String(decoding: try export.data(format), as: UTF8.self)
      #expect(!text.contains("Geheimer"))
      #expect(!text.contains("time"))
      #expect(!text.contains("1712345678"))
    }
    #expect(route.legs[0].from.time != nil)
    #expect(route.name == "Geheimer Ausgangspunkt")
    #expect(throws: GPXError.noPath) { try RideExport(route, privacy: RidePrivacy(radius: 5_000)) }
    #expect(throws: GPXError.noPath) { try RideExport(route, privacy: RidePrivacy(radius: -1)) }
    #expect(throws: GPXError.noPath) {
      try RideExport(route, privacy: RidePrivacy(radius: 0, stopIndex: 90))
    }
  }

  @Test func exportsMatchTheirRedactedPreview() throws {
    let export = try RideExport(track(), privacy: RidePrivacy(radius: 100, stopIndex: 7))
    let source = export.analysis.route.source
    let roundtrip = try GPXReader.parse(export.data(.gpx))
    #expect(roundtrip.source.segments == source.segments)
    let json = try #require(
      JSONSerialization.jsonObject(with: export.data(.geoJSON)) as? [String: Any])
    #expect(json["type"] as? String == "MultiLineString")
    let coordinates = try #require(json["coordinates"] as? [[[Double]]])
    #expect(coordinates.count == source.segments.count)
    let first = source.segments[0][0]
    #expect(coordinates[0][0] == [first.lon, first.lat, try #require(first.elevation)])
    let csv = String(decoding: try export.data(.csv), as: UTF8.self)
    #expect(csv.components(separatedBy: "\r\n").count == source.segments.joined().count + 2)
    #expect(csv.hasPrefix("segment,latitude,longitude,elevation_m\r\n1,"))
    #expect(csv.contains("\r\n2,"))
    let raw = try RideExport(track(), privacy: RidePrivacy(radius: 0))
    #expect(raw.analysis.route.length == (try track()).length)
  }

  @Test func repeatedVisitsAndCrossingEdgesStayHidden() throws {
    let points = [0, 3, 5, -5, -3, 0, -3, -5, -10].map {
      GPXPoint(lat: 0, lon: Double($0) * 0.001)
    }
    let route = try GPXRoute(GPXSource(name: "Kreuzung", segments: [points]))
    let clipped = try RidePrivacy(radius: 150).filtered(route)
    #expect(clipped.source.segments.count == 3)
    #expect(clipped.legs.count == 3)
    for leg in clipped.legs { #expect(leg.from.lon.sign == leg.to.lon.sign) }
  }

  @MainActor @Test func storageMultipleRidesDeletionAndReplay() async throws {
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let folder = root.appending(path: "Rides")
    let url = root.appending(path: "privat.gpx")
    let standalone = root.appending(path: "Simulation/route.json")
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: root) }
    try Data(xml.utf8).write(to: url)
    let store = RideStore(folder: folder)
    let empty = try await store.list()
    #expect(empty.isEmpty)
    let first = try await store.add(url)
    let second = try await store.add(url)
    #expect(first.id != second.id)
    let list = try await RideStore(folder: folder).list()
    #expect(list.count == 2)
    let analysis = try await store.load(first.id)
    #expect(analysis.total.duration == 299.5)
    let json = try String(
      contentsOf: folder.appending(path: first.id.uuidString + ".json"), encoding: .utf8)
    #expect(!json.contains("Geheim"))
    #expect(!json.contains("privat"))
    #expect(json.contains("elevation"))
    #expect(json.contains("time"))
    let sim = GPXModel(storeURL: standalone)
    await sim.importFile(url)
    let before = try String(contentsOf: standalone, encoding: .utf8)
    #expect(!before.contains("time"))
    #expect(!before.contains("elevation"))
    sim.replay(analysis.route)
    #expect(sim.isReplay)
    #expect(sim.isPlaying)
    #expect(sim.route.plot.heightRange != nil)
    sim.endReplay()
    #expect(!sim.isPlaying)
    #expect(!sim.isReplay)
    #expect(sim.route.plot.heightRange == nil)
    #expect(sim.isImported)
    let after = try String(contentsOf: standalone, encoding: .utf8)
    #expect(before == after)
    let restoring = GPXModel(storeURL: standalone)
    restoring.replay(analysis.route)
    restoring.pause()
    while restoring.isBusy { await Task.yield() }
    #expect(!restoring.isPlaying)
    #expect(!restoring.isReplay)
    try await store.delete(first.id)
    let remaining = try await store.list()
    #expect(remaining.map(\.id) == [second.id])
    #expect(FileManager.default.fileExists(atPath: url.path))
  }

  #if canImport(UIKit)
    @MainActor @Test func postcardRendersPNGAtSharingResolution() throws {
      let export = try RideExport(track(), privacy: RidePrivacy(radius: 200))
      let image = try #require(RidePostcard(analysis: export.analysis).render())
      let png = try #require(image.pngData())
      #expect(png.starts(with: [137, 80, 78, 71]))
      #expect(image.cgImage?.width == 1080)
      #expect(image.cgImage?.height == 1350)
    }
  #endif
}
