import Foundation
import simd

/// Index identifies the GPX leg even where two disconnected segments have
/// exactly the same accumulated mileage. Distance is a straight line in metres.
struct TrackMatch: Equatable, Sendable {
  let point: GPXPoint
  let meters: Double
  let distance: Double
  let bearing: Double
  let index: Int

  fileprivate func measured(from location: GPXPoint) -> Self {
    Self(
      point: point, meters: meters, distance: location.leg(to: point).meters,
      bearing: bearing, index: index)
  }
}

enum TrackPhase: Equatable, Sendable {
  case onTrack, offTrack, arrived
}

struct TrackState: Equatable, Sendable {
  let phase: TrackPhase
  let match: TrackMatch
  let distance: Double
  let rejoin: TrackMatch?
}

private typealias Vector = SIMD3<Double>

/// Project on the short great-circle arc. A longitude/latitude bounding box
/// would pick the wrong side of the planet at the antimeridian and near poles.
private struct TrackArc: Sendable {
  let origin: Vector
  let tangent: Vector
  let angle: Double
  let segment: Int

  static func vector(_ point: GPXPoint) -> Vector {
    let lat = point.lat * .pi / 180
    let lon = point.lon * .pi / 180
    return Vector(cos(lat) * cos(lon), cos(lat) * sin(lon), sin(lat))
  }

  init(_ leg: GPXRoute.Leg, segment: Int) {
    self.segment = segment
    origin = Self.vector(leg.from)
    let end = Self.vector(leg.to)
    let normal = simd_cross(origin, end)
    let scale = simd_length(normal)
    angle = atan2(scale, simd_dot(origin, end))
    // At exact antipodes infinitely many arcs are possible. Use the same
    // initial bearing as GPXRoute for interpolating a user-selected distance.
    if scale > 1e-14 {
      tangent = simd_cross(normal / scale, origin)
    } else {
      let lon = leg.from.lon * .pi / 180
      let east = Vector(-sin(lon), cos(lon), 0)
      let bearing = leg.bearing * .pi / 180
      tangent = cos(bearing) * simd_cross(origin, east) + sin(bearing) * east
    }
  }

  func fraction(near position: Vector) -> Double {
    let a = simd_dot(position, origin)
    let b = simd_dot(position, tangent)
    let offset = atan2(b, a)
    if offset >= 0 && offset <= angle { return offset / angle }
    // Chord lengths are monotonic in the angular distance. Compare with
    // the arc's middle tangent to avoid subtracting two almost equal cosines.
    return b * cos(angle / 2) > a * sin(angle / 2) ? 1 : 0
  }

  func point(at fraction: Double, leg: GPXRoute.Leg) -> GPXPoint {
    if fraction <= 0 { return GPXPoint(lat: leg.from.lat, lon: leg.from.lon) }
    if fraction >= 1 { return GPXPoint(lat: leg.to.lat, lon: leg.to.lon) }
    let arc = fraction * angle
    let p = origin * cos(arc) + tangent * sin(arc)
    return GPXPoint(
      lat: atan2(p.z, hypot(p.x, p.y)) * 180 / .pi,
      lon: atan2(p.y, p.x) * 180 / .pi)
  }

  func bearing(at point: GPXPoint, fraction: Double) -> Double {
    let arc = fraction * angle
    let direction = tangent * cos(arc) - origin * sin(arc)
    let lon = point.lon * .pi / 180
    let east = Vector(-sin(lon), cos(lon), 0)
    let north = simd_cross(Self.vector(point), east)
    let heading = atan2(simd_dot(direction, east), simd_dot(direction, north))
    return (heading * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
  }
}

/// One instance per route. No location manager, network, persistent trace or
/// road inference. Selection is explicit, subsequent fixes preserve progress.
struct TrackMatcher: Sendable {
  private let route: GPXRoute
  private let arcs: [TrackArc]
  private let ends: [Int]
  private var entry: TrackMatch?
  private(set) var state: TrackState?

  init(route: GPXRoute) {
    self.route = route
    var segments: [Int] = []
    arcs = route.legs.enumerated().map { index, leg in
      if leg.startsSegment { segments.append(index) }
      segments[segments.count - 1] = index
      return TrackArc(leg, segment: segments.count - 1)
    }
    ends = segments
  }

  private func match(_ index: Int, fraction: Double) -> TrackMatch {
    let leg = route.legs[index]
    let t = min(1, max(0, fraction))
    let point = arcs[index].point(at: t, leg: leg)
    return TrackMatch(
      point: point, meters: t == 1 ? leg.end : leg.start + t * (leg.end - leg.start),
      distance: 0, bearing: arcs[index].bearing(at: point, fraction: t), index: index)
  }

  func match(at meters: Double) -> TrackMatch {
    let along = meters.isFinite ? min(route.length, max(0, meters)) : 0
    let index = min(route.index(at: along), route.legs.count - 1)
    let leg = route.legs[index]
    return match(index, fraction: (along - leg.start) / (leg.end - leg.start))
  }

  /// Select only a match from this route. A different, nearby section must
  /// not silently replace a chosen start point or a chosen branch of a loop.
  @discardableResult
  mutating func start(at item: TrackMatch) -> Bool {
    guard item.point.isValid, let canonical = restored(at: item.meters, index: item.index),
      item.point.leg(to: canonical.point).meters < 0.1
    else { return false }
    entry = canonical
    state = nil
    return true
  }

  /// At a GPX gap the end and next start have the same distance. Preserve the leg.
  func restored(at meters: Double, index: Int) -> TrackMatch? {
    guard meters.isFinite, route.legs.indices.contains(index) else { return nil }
    let leg = route.legs[index]
    guard (leg.start...leg.end).contains(meters) else { return nil }
    return match(index, fraction: (meters - leg.start) / (leg.end - leg.start))
  }

  private func score(_ item: TrackMatch, course: Double?) -> Double {
    guard let course, (0...360).contains(course) else { return item.distance }
    // At equal distances prefer the forward branch. A poor course can only
    // change the ranking of points within 20 m of each other.
    return item.distance + 10 * (1 - cos((item.bearing - course) * .pi / 180))
  }

  /// Return distinct local minima, rather than a list of adjacent vertices
  /// from the same bend. A return leg crossing the first leg is a candidate.
  func candidates(near point: GPXPoint, course: Double? = nil, limit: Int = 3) -> [TrackMatch] {
    guard point.isValid, limit > 0 else { return [] }
    let position = TrackArc.vector(point)
    var choices: [(item: TrackMatch, score: Double)] = []
    var previousEnd = false
    for (index, arc) in arcs.enumerated() {
      let leg = route.legs[index]
      let fraction = arc.fraction(near: position)
      let starts = fraction < 1e-9
      let finishes = fraction > 1 - 1e-9
      let minimum =
        (!starts || previousEnd || leg.startsSegment) && (!finishes || ends[arc.segment] == index)
      previousEnd = finishes
      guard minimum else { continue }
      let item = match(index, fraction: fraction).measured(from: point)
      choices.append((item, score(item, course: course)))
    }
    choices.sort {
      // Round submillimetre projection noise at exact crossings.
      let a = ($0.score * 1_000).rounded()
      let b = ($1.score * 1_000).rounded()
      if a != b { return a < b }
      return $0.item.meters < $1.item.meters
    }
    var result: [TrackMatch] = []
    for (item, _) in choices {
      if result.contains(where: {
        arcs[$0.index].segment == arcs[item.index].segment
          && abs($0.meters - item.meters) < min(40, route.length * 0.1)
      }) {
        continue
      }
      result.append(item)
      if result.count == limit { break }
    }
    return result
  }

  /// Clamp the suggestion to the current segment. A GPX gap has no length
  /// and must never turn into a shortcut to a point on another segment.
  private func lookAhead(_ item: TrackMatch) -> TrackMatch {
    let last = ends[arcs[item.index].segment]
    let target = item.meters + 80
    return target >= route.legs[last].end ? match(last, fraction: 1) : match(at: target)
  }

  private func nearest(
    from anchor: TrackMatch, location: GPXPoint, course: Double?,
    returning: Bool, threshold: Double
  ) -> TrackMatch {
    let position = TrackArc.vector(location)
    let displacement = location.leg(to: anchor.point).meters
    // Search near the confirmed branch first. Scale the window with the
    // displacement so sparse GPS samples on straight roads can catch up.
    let advance = max(150, displacement * 2 + 60)
    let start = max(0, anchor.meters - 25)
    let first = min(anchor.index, route.index(at: start))
    let last = min(route.legs.count - 1, route.index(at: anchor.meters + advance))
    var best: TrackMatch?
    var bestScore = Double.infinity

    func consider(_ index: Int) {
      let leg = route.legs[index]
      let fraction = arcs[index].fraction(near: position)
      let floor = (start - leg.start) / (leg.end - leg.start)
      let item = match(index, fraction: max(fraction, floor)).measured(from: location)
      // Never direct the rider past a GPX gap. A fix actually on a later
      // segment can confirm a transition, even at the same mileage.
      if arcs[index].segment != arcs[anchor.index].segment && item.distance > threshold {
        return
      }
      let delta = item.meters - anchor.meters
      // At a crossing give a small advantage to the already confirmed pass.
      let cost = score(item, course: course) + min(35, abs(delta) * 0.07)
      // A near miss on the old branch must not mask a real rejoin farther on.
      let inRange = item.distance <= threshold
      let bestInRange = (best?.distance ?? .infinity) <= threshold
      if inRange != bestInRange ? inRange : cost < bestScore {
        best = item
        bestScore = cost
      }
    }

    for index in first...last where arcs[index].segment >= arcs[anchor.index].segment {
      consider(index)
    }
    if returning, let local = best, local.distance > threshold, last < arcs.count - 1 {
      // The rider may have skipped a detour while away from the track.
      for index in (last + 1)..<arcs.count { consider(index) }
    }
    return best ?? anchor.measured(from: location)
  }

  /// Invalid fixes leave the last confirmed state untouched. Hysteresis keeps
  /// noisy positions near the edge of the corridor from alternating states.
  @discardableResult
  mutating func update(_ point: GPXPoint, accuracy: Double = 5, course: Double? = nil)
    -> TrackState?
  {
    guard point.isValid, (0...65).contains(accuracy) else { return nil }
    if let state, state.phase == .arrived { return state }
    let capture = min(35, max(25, accuracy))
    let release = max(50, accuracy)

    let previous = state?.match
    let current: TrackMatch
    if let pinned = entry {
      current = pinned.measured(from: point)
    } else if let previous {
      current = nearest(
        from: previous, location: point, course: course,
        returning: state?.phase == .offTrack, threshold: capture)
    } else {
      guard let initial = candidates(near: point, course: course, limit: 1).first else {
        return nil
      }
      current = initial
    }

    let joining = entry != nil || state?.phase != .onTrack
    let away = joining ? current.distance > capture : current.distance >= release
    if away {
      let target = entry ?? state?.rejoin ?? (previous == nil ? current : lookAhead(current))
      let saved = previous ?? current
      state = TrackState(
        phase: .offTrack, match: saved.measured(from: point),
        distance: current.distance, rejoin: target.measured(from: point))
      return state
    }

    entry = nil
    let progress = previous.flatMap { $0.meters > current.meters ? $0 : nil } ?? current
    let finish = match(route.legs.count - 1, fraction: 1).measured(from: point)
    let lastSegment = arcs[progress.index].segment == arcs[finish.index].segment
    if lastSegment, route.length - progress.meters <= min(12, route.length * 0.2),
      finish.distance <= 12
    {
      state = TrackState(phase: .arrived, match: finish, distance: finish.distance, rejoin: nil)
    } else {
      state = TrackState(
        phase: .onTrack, match: progress.measured(from: point),
        distance: current.distance, rejoin: nil)
    }
    return state
  }
}
