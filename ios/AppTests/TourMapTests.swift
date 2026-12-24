import Foundation
import Testing

@testable import OpenSAB

struct TourMapTests {
  private func point(_ longitude: Double, _ latitude: Double = 0) -> GPXPoint {
    GPXPoint(lat: latitude, lon: longitude)
  }

  private func route(_ segments: [GPXPoint]...) throws -> GPXRoute {
    try GPXRoute(GPXSource(name: "Test", segments: segments))
  }

  @MainActor @Test func replayBeginsPausedAndSkipsGap() throws {
    let path = try route([point(1), point(2)], [point(21), point(22)])
    let model = GPXModel(preview: path)
    #expect(!model.isBusy && !model.isPlaying && model.isReplay)
    model.play()
    model.advance(seconds: 60)
    #expect(TourMapGeometry.point(on: model.route, at: model.meters) == point(21))
    model.rate = 2
    model.advance(seconds: 30)
    #expect(model.hasArrived && !model.isPlaying)
    model.play()
    #expect(model.meters == 0 && model.isPlaying)
    model.pause()
  }

  @Test func gapsAreNotLinesOrMileage() throws {
    let path = try route([point(1), point(2)], [point(21), point(22)])
    let map = TourMapGeometry(path)
    #expect(map.pieces.count == 2)
    #expect(map.pieces.map { $0.vertices.map(\.point) } == path.source.segments)
    let gap = path.legs[0].end
    #expect(TourMapGeometry.point(on: path, at: gap) == point(21))
    #expect(TourMapGeometry.point(on: path, at: .nan) == point(1))
    #expect(TourMapGeometry.point(on: path, at: path.length + 1) == point(22))
    #expect(map.pieces[0].clipped(from: gap, to: path.length).isEmpty)
    #expect(map.pieces[1].clipped(from: 0, to: gap).isEmpty)
  }

  @Test func jumpInDoesNotHighlightSkippedLegs() throws {
    let path = try route([point(0), point(1), point(2), point(3)])
    let piece = try #require(TourMapGeometry(path).pieces.first)
    let from = path.legs[0].end * 1.5
    let to = path.legs[0].end * 2.5
    let active = piece.clipped(from: from, to: to)
    try #require(active.count == 3)
    #expect(abs(active[0].lon - 1.5) < 1e-8)
    #expect(active[1] == point(2))
    #expect(abs(active[2].lon - 2.5) < 1e-8)
    #expect(piece.clipped(from: to, to: from).isEmpty)
    #expect(piece.clipped(from: from, to: from).isEmpty)
    #expect(piece.clipped(from: -1, to: path.length) == path.source.segments[0])
  }

  @Test func partialAndCompleteHighlightsRespectExactBoundaries() throws {
    let path = try route([point(1), point(2)], [point(3), point(4)], [point(5), point(6)])
    let map = TourMapGeometry(path)
    let first = path.legs[0].end
    let second = path.legs[1].end
    #expect(map.highlight(0..<first).whole == 0..<1)
    #expect(map.highlight(first..<second).whole == 1..<2)
    #expect(map.highlight(first..<second).partial.isEmpty)
    #expect(map.highlight(0..<path.length).whole == 0..<3)
    #expect(map.highlight(second..<second).whole.isEmpty)
    let single = map.highlight(first * 0.1..<first * 0.8)
    #expect(single.whole.isEmpty)
    #expect(single.partial.count == 1)
    let mixed = map.highlight(first / 2..<(second + path.length) / 2)
    #expect(mixed.whole == 1..<2)
    try #require(mixed.partial.count == 2)
    #expect(mixed.partial[0].last == point(2))
    #expect(mixed.partial[1].first == point(5))
  }

  @Test(arguments: [-1.0, 1.0]) func shortArcAcrossDateLine(sign: Double) throws {
    let path = try route([point(sign * 179, 2), point(-sign * 179, 4)])
    let map = TourMapGeometry(path)
    try #require(map.pieces.count == 2)
    #expect(map.pieces[0].vertices.last?.point == point(sign * 180, 3))
    #expect(map.pieces[1].vertices.first?.point == point(-sign * 180, 3))
    #expect(map.pieces[0].end == map.pieces[1].start)
    #expect(map.bounds.longitudeSpan == 2)
    #expect(abs(map.bounds.centerLongitude) == 180)
    #expect(TourMapGeometry.point(on: path, at: path.length / 2) == point(sign * 180, 3))
    var bounds = map.bounds
    bounds.add(point(-178, 1))
    bounds.add(point(.nan, 25))
    #expect(bounds.longitudeSpan == 3)
    #expect(bounds.north == 4)
    #expect(bounds.south == 1)
  }

  @Test func dateLineEndpointAndSegmentBreaksDoNotCreateDegenerateLines() throws {
    let exact = try route([point(179.001), point(-180)])
    #expect(TourMapGeometry(exact).pieces.count == 1)
    let path = try route(
      [point(179), point(-180), point(180, 1), point(-179, 2)],
      [point(179, 5), point(180, 6), point(-178, 7)])
    let map = TourMapGeometry(path)
    #expect(map.bounds.longitudeSpan == 3)
    #expect(map.pieces.last?.end == path.length)
    for piece in map.pieces {
      #expect(piece.vertices.count >= 2)
      for (a, b) in zip(piece.vertices, piece.vertices.dropFirst()) {
        #expect(a.meters < b.meters)
        #expect(abs(a.point.lon - b.point.lon) <= 180)
      }
    }
  }

  @Test func fullImportFitsBoundedPolylineChunks() throws {
    let points = (0..<50_000).map { point(Double($0) / 100_000, 51) }
    let path = try route(points)
    let map = TourMapGeometry(path)
    #expect(map.pieces.count == 197)
    #expect(map.pieces.allSatisfy { (2...256).contains($0.vertices.count) })
    #expect(map.pieces.first?.start == 0)
    #expect(map.pieces.last?.end == path.length)
    #expect(map.pieces.reduce(0) { $0 + $1.vertices.count - 1 } == path.legs.count)
    for (a, b) in zip(map.pieces, map.pieces.dropFirst()) {
      #expect(a.vertices.last == b.vertices.first)
    }
  }
}
