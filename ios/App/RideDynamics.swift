import Foundation

extension RideAnalysis {
  /// Retrospective, idealized level-road estimate for sustained bends. GPS contains
  /// neither chassis roll nor rider position. Never substitute this for a sensor.
  @concurrent func estimatedMaximumLeanDegrees() async -> Int? {
    guard !route.isExample else { return nil }
    var bend = BendWindow()
    var maximum = 0.0
    for leg in route.legs {
      if Task.isCancelled { return nil }
      if leg.startsSegment { bend = BendWindow() }
      if let estimate = bend.append(leg) { maximum = max(maximum, estimate) }
    }
    guard maximum > 0 else { return nil }
    return Int((maximum / 5).rounded()) * 5
  }
}

/// Follow the recorded order only. A crossing never joins different visits to a point.
/// Any discontinuity clears both the sampling interval and the entire median window.
private struct BendWindow {
  private struct Chord {
    let bearing: Double
    let speed: Double
    let duration: Double
  }

  private struct Turn {
    let angle: Double
    let lean: Double
  }

  private var start: GPXPoint?
  private var seconds = 0.0
  private var meters = 0.0
  private var prior: Chord?
  private var turns: [Turn] = []

  mutating func append(_ leg: GPXRoute.Leg) -> Double? {
    guard let a = leg.from.time, let b = leg.to.time else {
      self = BendWindow()
      return nil
    }
    let elapsed = b.timeIntervalSince(a)
    let distance = leg.end - leg.start
    guard elapsed > 0, elapsed <= 2.25, (5...55).contains(distance / elapsed) else {
      self = BendWindow()
      return nil
    }

    // Combine sub-second fixes so a single meter of GPS error cannot dominate a heading.
    let origin = start ?? leg.from
    start = origin
    seconds += elapsed
    meters += distance
    guard seconds >= 0.95, meters >= 9 else { return nil }
    let line = origin.leg(to: leg.to)
    guard seconds <= 2.5, line.meters >= 0.96 * meters, line.meters <= 65 else {
      self = BendWindow()
      return nil
    }
    let chord = Chord(bearing: line.bearing, speed: line.meters / seconds, duration: seconds)
    start = nil
    seconds = 0
    meters = 0
    defer { prior = chord }
    guard let prior else { return nil }

    // The bearing represents the midpoint of each chord, including at irregular cadence.
    let interval = (prior.duration + chord.duration) / 2
    let change = (chord.bearing - prior.bearing).remainder(dividingBy: 360)
    let omega = change * .pi / 180 / interval
    let speed = (prior.speed + chord.speed) / 2
    let lean = atan(speed * abs(omega) / 9.80665) * 180 / .pi
    guard abs(chord.speed - prior.speed) <= 3.5 * interval,
      abs(change) <= 45, (3...55).contains(lean)
    else {
      turns.removeAll(keepingCapacity: true)
      return nil
    }
    if let previous = turns.last, previous.angle.sign != change.sign {
      turns.removeAll(keepingCapacity: true)
    }
    turns.append(Turn(angle: change, lean: lean))
    guard turns.count == 5 else { return nil }
    defer { turns.removeFirst() }
    guard abs(turns.reduce(0.0, { $0 + $1.angle })) >= 30 else { return nil }
    let median = turns.map(\.lean).sorted()[2]
    guard median >= 8,
      turns.allSatisfy({ abs($0.lean - median) <= max(4, median * 0.35) })
    else { return nil }
    return median
  }
}
