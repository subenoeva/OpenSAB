import Foundation
import Testing

@testable import OpenSAB

struct RideDynamicsTests {
  private func point(x: Double, y: Double, at seconds: Double) -> GPXPoint {
    let factor = 180.0 / (.pi * 6_371_000)
    return GPXPoint(
      lat: y * factor, lon: x * factor, time: Date(timeIntervalSince1970: 1_700_000_000 + seconds))
  }

  /// Constant-speed circle in a local plane near the equator.
  private func arc(
    radius: Double = 50, speed: Double = 15, step: Double = 1, count: Int = 7,
    direction: Double = 1
  ) -> [GPXPoint] {
    (0..<count).map { i in
      let time = Double(i) * step
      let angle = direction * speed * time / radius
      return point(x: radius * cos(angle), y: radius * sin(angle), at: time)
    }
  }

  private func lean(_ segments: [[GPXPoint]]) async throws -> Int? {
    let route = try GPXRoute(GPXSource(name: "Probe", segments: segments))
    return await RideAnalysis(route: route).estimatedMaximumLeanDegrees()
  }

  @Test func levelCircleEstimateIsCoarseAndSymmetric() async throws {
    // atan((15 m/s)^2 / (50 m * g)) ≈ 24.6°.
    #expect(try await lean([arc()]) == 25)
    #expect(try await lean([arc(direction: -1)]) == 25)
    #expect(try await lean([arc(step: 0.2, count: 31)]) == 25)
    #expect(try await lean([arc(speed: 10)]) == 10)
    #expect(try await lean([arc(speed: 10), arc(), arc(speed: 10)]) == 25)
  }

  @Test func rejectsShortFragmentsAcrossBreaksAndInvalidTimes() async throws {
    let curve = arc()
    #expect(try await lean([Array(curve.prefix(4)), Array(curve.suffix(4))]) == nil)
    #expect(try await lean([Array(curve.prefix(6))]) == nil)
    #expect(try await lean([arc(step: 3)]) == nil)
    for replacement in [nil, curve[2].time, curve[1].time, curve[5].time] {
      var broken = curve
      broken[3].time = replacement
      #expect(try await lean([broken]) == nil)
    }
    #expect(await RideAnalysis.example.estimatedMaximumLeanDegrees() == nil)
  }

  @Test func isolatedSpikesAndJumpsAreNeverMaxima() async throws {
    var broken = arc()
    broken[3] = point(x: 100, y: 120, at: 3)
    #expect(try await lean([broken]) == nil)
    #expect(try await lean([arc(speed: 10), broken]) == 10)
    var distorted = arc()
    distorted[3].time = distorted[3].time?.addingTimeInterval(0.25)
    #expect(try await lean([distorted]) == nil)
    #expect(try await lean([arc(radius: 80, speed: 40)]) == nil)
    #expect(try await lean([arc(radius: 500, speed: 70)]) == nil)
  }

  @Test func standstillStraightNoiseAndDirectionReversalsProduceNoLean() async throws {
    let jitter = (0...60).map { index in
      point(x: Double(index) * 12, y: index.isMultiple(of: 2) ? 2 : -2, at: Double(index))
    }
    #expect(try await lean([jitter]) == nil)
    #expect(try await lean([arc(radius: 2, speed: 1, count: 20)]) == nil)
    let straight = (0...12).map { point(x: Double($0) * 12, y: 0, at: Double($0)) }
    #expect(try await lean([straight]) == nil)
    let reverse = (1...12).map { point(x: Double(12 - $0) * 12, y: 0, at: Double($0 + 12)) }
    #expect(try await lean([straight + reverse]) == nil)
  }

  @Test func crossingAndRightAngleTurnsCannotJoinDistantSamples() async throws {
    // Two straight passages through the same coordinates, joined by sharp corners.
    let a = (-6...6).map { point(x: Double($0) * 12, y: 0, at: Double($0 + 6)) }
    let b = (1...6).map { point(x: 72, y: Double($0) * 12, at: Double($0 + 12)) }
    let c = (1...6).map { point(x: Double(6 - $0) * 12, y: 72, at: Double($0 + 18)) }
    let d = (1...12).map { point(x: 0, y: Double(6 - $0) * 12, at: Double($0 + 24)) }
    #expect(try await lean([a + b + c + d]) == nil)
  }
}
