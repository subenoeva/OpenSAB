import Foundation

struct TourPlan: Codable, Equatable, Sendable {
  struct Break: Codable, Identifiable, Equatable, Sendable {
    var id = UUID()
    var name: String
    /// Distance in the original file direction. Reversing never moves the stop.
    var meters: Double
    var minutes: Int
  }

  static let limit = 6
  var departure = Date.now
  var speed = 60
  var pauses = 0
  var reversed = false
  var breaks: [Break] = []

  struct Stop: Identifiable, Sendable {
    let id: String
    let eta: Date
    let point: GPXPoint
    var meters: Double = 0
    var pause: Break?
    var title: String { pause?.name ?? id }
    var leave: Date { eta.addingTimeInterval(Double(pause?.minutes ?? 0) * 60) }
  }

  var ordered: [Break] {
    breaks.sorted { reversed ? $0.meters > $1.meters : $0.meters < $1.meters }
  }

  func isValid(on route: GPXRoute) -> Bool {
    guard (20...120).contains(speed), speed.isMultiple(of: 5),
      (0...240).contains(pauses), pauses.isMultiple(of: 15),
      (-62_135_596_800..<253_402_300_800).contains(departure.timeIntervalSince1970),
      breaks.count <= Self.limit, Set(breaks.map(\.id)).count == breaks.count
    else { return false }
    var previous = 0.0
    for stop in breaks.sorted(by: { $0.meters < $1.meters }) {
      guard stop.meters - previous >= 1, route.length - stop.meters >= 1,
        (0...240).contains(stop.minutes),
        !stop.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
        stop.name.count <= 40, stop.name.utf8.count <= 256,
        stop.name.rangeOfCharacter(from: .controlCharacters) == nil
      else { return false }
      previous = stop.meters
    }
    return true
  }

  func distanceFromStart(_ stop: Break, on route: GPXRoute) -> Double {
    reversed ? route.length - stop.meters : stop.meters
  }

  /// Pick the middle of the longest remaining leg of the itinerary.
  func suggestion(on route: GPXRoute) -> Break? {
    guard breaks.count < Self.limit else { return nil }
    let edges = [0.0] + ordered.map { distanceFromStart($0, on: route) } + [route.length]
    guard
      let gap = zip(edges, edges.dropFirst()).max(by: {
        $0.1 - $0.0 < $1.1 - $1.0
      }), gap.1 - gap.0 >= 2
    else { return nil }
    let midpoint = (gap.0 + gap.1) / 2
    // The marker already carries the current number in travel order.
    return Break(
      name: "Pause", meters: reversed ? route.length - midpoint : midpoint, minutes: 15)
  }

  func replacing(_ stop: Break) -> Self {
    var copy = self
    if let index = copy.breaks.firstIndex(where: { $0.id == stop.id }) {
      copy.breaks[index] = stop
    } else {
      copy.breaks.append(stop)
    }
    return copy
  }

  func stops(on route: GPXRoute) -> [Stop] {
    let travel = route.length * 3.6 / Double(max(1, speed)) + Double(pauses) * 60
    let entries = ordered
    var delay = 0.0
    func stop(_ id: String, _ distance: Double, _ pause: Break? = nil) -> Stop {
      let original = pause?.meters ?? (reversed ? route.length - distance : distance)
      return Stop(
        id: id, eta: departure.addingTimeInterval(travel * (distance / route.length) + delay),
        point: TourMapGeometry.point(on: route, at: original), meters: distance, pause: pause)
    }
    var result = [stop("Start", 0)]
    if entries.isEmpty {
      result.append(stop("Mitte", route.length / 2))
    } else {
      for pause in entries {
        result.append(stop(pause.id.uuidString, distanceFromStart(pause, on: route), pause))
        delay += Double(pause.minutes) * 60
      }
    }
    result.append(stop("Ziel", route.length))
    return result
  }

  func due(for bike: MaintenanceBike, on route: GPXRoute) -> [String] {
    let km =
      bike.kilometers + Int(((route.length + (bike.remainingMeters ?? 0)) / 1000).rounded(.down))
    guard let end = stops(on: route).last else { return [] }
    let day = MaintenanceDay(end.eta)
    return bike.tasks.filter { $0.status(at: km, on: day) == .due }.map { $0.kind.title }
  }
}
