import MapKit

/// Temporary street directions to one selected point, independent of the GPX track.
struct RoadApproach: Sendable {
  struct Step: Sendable, Equatable {
    let meters: Double
    let text: String
  }

  let route: GPXRoute
  let steps: [Step]
  private(set) var matcher: TrackMatcher
  private(set) var distanceToStart: Double?
  var points: [GPXPoint] { route.source.segments[0] }
  var progress: Double { matcher.state?.match.meters ?? 0 }
  var remaining: Double { max(0, route.length - progress) }
  var next: Step? {
    guard distanceToStart == nil, remaining > 12 else { return nil }
    return steps.first { $0.meters >= progress - 10 }
  }
  var upcoming: Double? {
    guard let next else { return nil }
    return max(0, next.meters - progress)
  }

  init(points: [GPXPoint], steps: [Step]) throws {
    route = try GPXRoute(GPXSource(name: "Anfahrt", segments: [points]))
    matcher = TrackMatcher(route: route)
    self.steps = steps
  }

  /// A route may end at the closest accessible street, short of the track.
  mutating func follow(_ point: GPXPoint, accuracy: Double) -> Bool {
    let approaching = matcher.state == nil || distanceToStart != nil
    guard let state = matcher.update(point, accuracy: accuracy) else { return false }
    distanceToStart = nil
    if approaching && state.phase == .offTrack {
      // Allow a nearby road snapped away from a car park. No road directions until actually on it.
      let gap = point.leg(to: route.legs[0].from).meters
      guard gap <= 100 else { return false }
      distanceToStart = gap
      return true
    }
    if state.phase == .arrived { return point.leg(to: state.match.point).meters < 50 }
    return state.phase == .onTrack
  }
}

@MainActor protocol RoadRouting {
  func calculate(from: GPXPoint, to: GPXPoint) async throws -> RoadApproach
}

@MainActor struct AppleRoadRouting: RoadRouting {
  private func item(_ point: GPXPoint) -> MKMapItem {
    MKMapItem(location: CLLocation(latitude: point.lat, longitude: point.lon), address: nil)
  }

  func calculate(from: GPXPoint, to: GPXPoint) async throws -> RoadApproach {
    let request = MKDirections.Request()
    request.source = item(from)
    request.destination = item(to)
    request.transportType = .automobile
    let job = RoadJob(request)
    return try await withTaskCancellationHandler {
      try await job.calculate()
    } onCancel: {
      Task { @MainActor in job.cancel() }
    }
  }

  nonisolated static func decode(_ response: MKDirections.Response) throws -> RoadApproach {
    guard let route = response.routes.first,
      (2...GPXReader.maxPoints).contains(route.polyline.pointCount)
    else {
      throw GPXError.noPath
    }
    let polyline = route.polyline
    let vertices = polyline.points()
    let points = (0..<polyline.pointCount).map { index in
      let c = vertices[index].coordinate
      return GPXPoint(lat: c.latitude, lon: c.longitude)
    }
    var along = 0.0
    var steps: [RoadApproach.Step] = []
    for step in route.steps {
      let text = step.instructions.trimmingCharacters(in: .whitespacesAndNewlines)
      if !text.isEmpty && step.distance > 0 {
        steps.append(.init(meters: along, text: text))
      }
      along += step.distance
    }
    return try RoadApproach(points: points, steps: steps)
  }
}

@MainActor private final class RoadJob {
  private let directions: MKDirections
  init(_ request: MKDirections.Request) { directions = MKDirections(request: request) }
  func cancel() { directions.cancel() }
  func calculate() async throws -> RoadApproach {
    try Task.checkCancellation()
    return try await withCheckedThrowingContinuation { continuation in
      directions.calculate { response, error in
        if let response {
          continuation.resume(with: Result { try AppleRoadRouting.decode(response) })
        } else {
          continuation.resume(throwing: error ?? GPXError.noPath)
        }
      }
    }
  }
}
