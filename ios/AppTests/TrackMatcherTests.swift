import Foundation
import Testing

@testable import OpenSAB

struct TrackMatcherTests {
  /// Offsets in metres at the equator. Allows testing corridor thresholds
  /// independently of the projection implementation.
  private func point(_ east: Double, _ north: Double = 0) -> GPXPoint {
    let scale = 180 / (Double.pi * 6_371_000)
    return GPXPoint(lat: north * scale, lon: east * scale)
  }

  private func route(_ segments: [GPXPoint]...) throws -> GPXRoute {
    try GPXRoute(GPXSource(name: "Probe", segments: segments))
  }

  @Test func jumpUsesProjectionAndClampsToEnds() throws {
    let track = try route([point(0), point(0), point(1_000)])
    var matcher = TrackMatcher(route: track)
    matcher.update(point(435, 11))
    let fix = try #require(matcher.state)
    #expect(fix.phase == .onTrack)
    #expect(abs(fix.match.meters - 435) < 0.01)
    #expect(abs(fix.distance - 11) < 0.01)
    #expect(abs(fix.match.bearing - 90) < 0.01)
    #expect(fix.match.point.leg(to: point(435)).meters < 0.01)
    #expect(matcher.candidates(near: point(-100)).first?.meters == 0)
    #expect(matcher.candidates(near: point(1_100)).first?.meters == track.length)
    #expect(matcher.match(at: -1).meters == 0)
    #expect(matcher.match(at: 1_100).meters == track.length)
  }

  @Test func projectionUsesShortArcAcrossDateLineAndPole() throws {
    let dateline = try route([GPXPoint(lat: 0, lon: 179.99), GPXPoint(lat: 0, lon: -179.99)])
    let match = try #require(
      TrackMatcher(route: dateline).candidates(near: GPXPoint(lat: 0.0001, lon: -180)).first)
    #expect(abs(match.meters - dateline.length / 2) < 0.01)
    #expect(abs(abs(match.point.lon) - 180) < 1e-8)
    #expect(abs(match.distance - 11.12) < 0.01)

    let polar = try route([GPXPoint(lat: 89.99, lon: 0), GPXPoint(lat: 89.99, lon: 180)])
    let matcher = TrackMatcher(route: polar)
    let pole = try #require(matcher.candidates(near: GPXPoint(lat: 90, lon: -25)).first)
    #expect(pole.point.isValid)
    #expect(pole.bearing.isFinite)
    #expect(abs(pole.meters - polar.length / 2) < 0.01)
    #expect(pole.distance < 0.01)
    #expect(matcher.match(at: polar.length * 0.75).bearing > 179.9)
  }

  @Test func denseVerticesDoNotCrowdOutCrossingChoices() throws {
    let dense = (-100...100).map { point(Double($0), Double($0)) }
    let track = try route(dense + [point(-100, 100), point(100, -100)])
    let matcher = TrackMatcher(route: track)
    let choices = matcher.candidates(near: point(0), limit: 2)
    try #require(choices.count == 2)
    #expect(choices.allSatisfy { $0.distance < 0.01 })
    #expect(choices[1].meters - choices[0].meters > 400)
    #expect(matcher.candidates(near: point(0), course: 135, limit: 1) == [choices[1]])
    #expect(matcher.candidates(near: point(0), course: -1, limit: 1) == [choices[0]])
    #expect(matcher.candidates(near: point(0), limit: 0).isEmpty)
  }

  @Test func selectedStartOverridesOtherNearbyLegsUntilReached() throws {
    let track = try route([point(0), point(500), point(500, 300)])
    var matcher = TrackMatcher(route: track)
    for selected in [matcher.match(at: 0), matcher.match(at: 205)] {
      matcher.start(at: selected)
      #expect(matcher.state == nil)
      matcher.update(point(500, 200))
      let approach = try #require(matcher.state)
      #expect(approach.phase == .offTrack)
      #expect(approach.rejoin?.point == selected.point)
      matcher.update(point(300))
      let closer = try #require(matcher.state)
      #expect(closer.phase == .offTrack)
      let target = try #require(closer.rejoin)
      #expect(target.point == selected.point)
      #expect(abs(target.distance - (300 - selected.meters)) < 0.01)
      matcher.update(selected.point)
      let joined = try #require(matcher.state)
      #expect(joined.phase == .onTrack)
      #expect(joined.match.meters == selected.meters)
      #expect(joined.rejoin == nil)
    }
  }

  @Test func progressDoesNotJumpToReturnLegOrGoBackwards() throws {
    let track = try route([point(-100, -100), point(100, 100), point(-100, 100), point(100, -100)])
    var matcher = TrackMatcher(route: track)
    matcher.update(point(-40, -40))
    matcher.update(point(0))
    let crossing = try #require(matcher.state)
    #expect(crossing.match.index == 0)
    matcher.update(point(-10, -10))
    let reversed = try #require(matcher.state)
    #expect(reversed.match.meters == crossing.match.meters)
    let later = try #require(matcher.candidates(near: point(0), course: 135).first)
    matcher.start(at: later)
    #expect(matcher.update(point(0))?.match.index == 2)
    #expect(matcher.update(point(10, -10))?.match.index == 2)
  }

  @Test func departureKeepsProgressAndTargetUntilRealRejoin() throws {
    var matcher = TrackMatcher(route: try route([point(0), point(1_000)]))
    matcher.update(point(100, 43))
    let before = try #require(matcher.state)
    #expect(before.phase == .offTrack)
    matcher.update(point(100))
    matcher.update(point(130, 43))
    let tracked = try #require(matcher.state)
    #expect(tracked.phase == .onTrack)
    matcher.update(point(180, 51))
    let departure = try #require(matcher.state)
    #expect(departure.phase == .offTrack)
    #expect(departure.match.meters == tracked.match.meters)
    let rejoin = try #require(departure.rejoin)
    #expect(abs(rejoin.meters - 260) < 0.01)
    matcher.update(point(300, 30))
    let waiting = try #require(matcher.state)
    #expect(waiting.phase == .offTrack)
    #expect(waiting.rejoin?.point == rejoin.point)
    #expect(waiting.rejoin?.distance != rejoin.distance)
    matcher.update(point(330, 23))
    let resumed = try #require(matcher.state)
    #expect(resumed.phase == .onTrack)
    #expect(resumed.rejoin == nil)
    #expect(abs(resumed.match.meters - 330) < 0.01)
    matcher.update(point(400))
    let next = try #require(matcher.state)
    #expect(next.match.meters > resumed.match.meters)
  }

  @Test func skippedDetourCanRejoinWithoutBeingSnappedBack() throws {
    let track = try route([
      point(0), point(500), point(500, 500), point(0, 500), point(0, 30), point(200, 30),
    ])
    var matcher = TrackMatcher(route: track)
    matcher.update(point(50))
    #expect(matcher.update(point(50, -100))?.phase == .offTrack)
    matcher.update(point(100, 30))
    let rejoined = try #require(matcher.state)
    #expect(rejoined.phase == .onTrack)
    #expect(rejoined.match.index == 4)
    #expect(rejoined.distance < 0.01)
  }

  @Test func breaksHaveNoVirtualRoadAndSameMileageCanIdentifyEitherSide() throws {
    let track = try route([point(0), point(100)], [point(500), point(600)])
    var matcher = TrackMatcher(route: track)
    let choices = matcher.candidates(near: point(300))
    try #require(choices.count == 2)
    #expect(choices[0].meters == choices[1].meters)
    #expect(choices[0].point != choices[1].point)
    #expect(choices.allSatisfy { abs($0.distance - 200) < 0.01 })
    matcher.start(at: choices[0])
    #expect(matcher.update(point(100))?.phase == .onTrack)
    matcher.update(point(400))
    let gap = try #require(matcher.state)
    #expect(gap.phase == .offTrack)
    #expect(gap.rejoin?.point == point(100))
    matcher.update(point(500))
    let next = try #require(matcher.state)
    #expect(next.phase == .onTrack)
    #expect(next.match.index == 1)
    #expect(next.match.meters == choices[0].meters)
    #expect(matcher.update(point(599))?.phase == .arrived)
  }

  @Test func closedLoopOnlyArrivesAfterRidingAndCanRestart() throws {
    let track = try route([point(0), point(200), point(200, 200), point(0, 200), point(0)])
    var matcher = TrackMatcher(route: track)
    for fix in [point(0), point(200), point(200, 200), point(0, 200)] {
      #expect(matcher.update(fix)?.phase == .onTrack)
    }
    matcher.update(point(0))
    let finish = try #require(matcher.state)
    #expect(finish.phase == .arrived)
    #expect(finish.match.meters == track.length)
    #expect(matcher.update(point(200)) == finish)
    matcher.start(at: matcher.match(at: 0))
    #expect(matcher.update(point(0))?.phase == .onTrack)
  }

  @Test func untrustedFixesCannotChangeStateOrTriggerArrival() throws {
    var matcher = TrackMatcher(route: try route([point(0), point(200)]))
    matcher.update(point(0))
    let saved = try #require(matcher.state)
    let bad = GPXPoint(lat: .nan, lon: 0)
    #expect(matcher.candidates(near: bad).isEmpty)
    #expect(matcher.update(bad) == nil)
    for accuracy: Double in [-1, 66, .infinity, .nan] {
      #expect(matcher.update(point(200), accuracy: accuracy) == nil)
    }
    #expect(matcher.state == saved)
    #expect(matcher.update(point(50, 55), accuracy: 60)?.phase == .onTrack)
    #expect(matcher.update(point(50, 55), accuracy: 5)?.phase == .offTrack)
    #expect(matcher.update(point(50, 34), accuracy: 40)?.phase == .onTrack)
  }
}
