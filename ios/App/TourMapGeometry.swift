import Foundation

/// A route can have discontinuities. The map must never draw a diagonal across a gap
/// or across the entire world when a leg crosses the date line.
struct TourMapGeometry {
  struct Vertex: Equatable {
    let point: GPXPoint
    let meters: Double

    func interpolated(to other: Vertex, at distance: Double) -> GPXPoint {
      let fraction = (distance - meters) / (other.meters - meters)
      return GPXPoint(
        lat: point.lat + (other.point.lat - point.lat) * fraction,
        lon: point.lon + (other.point.lon - point.lon) * fraction)
    }
  }

  /// Short contiguous lines let the renderer reuse all but the two boundary pieces
  /// while a simulated or recorded position changes.
  struct Piece {
    let vertices: [Vertex]
    var start: Double { vertices[0].meters }
    var end: Double { vertices[vertices.count - 1].meters }

    func clipped(from lower: Double, to upper: Double) -> [GPXPoint] {
      guard upper > lower, lower < end, upper > start else { return [] }
      var points: [GPXPoint] = []
      for (a, b) in zip(vertices, vertices.dropFirst()) {
        if a.meters >= upper { break }
        if b.meters <= lower { continue }
        if points.isEmpty {
          points.append(lower <= a.meters ? a.point : a.interpolated(to: b, at: lower))
        }
        points.append(upper >= b.meters ? b.point : a.interpolated(to: b, at: upper))
      }
      return points
    }
  }

  /// Keep longitudes in the same unwrapped world as the first point. Only the
  /// final camera center is wrapped into the range MapKit expects.
  struct Bounds {
    private(set) var south: Double
    private(set) var north: Double
    private(set) var west: Double
    private(set) var east: Double

    init(_ point: GPXPoint) {
      south = point.lat
      north = point.lat
      west = point.lon
      east = point.lon
    }

    var middle: Double { (west + east) / 2 }
    var centerLongitude: Double { middle.remainder(dividingBy: 360) }
    var longitudeSpan: Double { min(360, east - west) }

    mutating func add(_ point: GPXPoint) {
      guard point.isValid else { return }
      add(latitude: point.lat, longitude: middle + (point.lon - middle).remainder(dividingBy: 360))
    }

    mutating func add(latitude: Double, longitude: Double) {
      north = max(north, latitude)
      south = min(south, latitude)
      west = min(west, longitude)
      east = max(east, longitude)
    }
  }

  let pieces: [Piece]
  let bounds: Bounds

  /// As playback advances only the two partial lines need to be redrawn.
  /// At a segment break the end of one piece and start of the next share a mileage.
  func highlight(_ progress: Range<Double>) -> (whole: Range<Int>, partial: [[GPXPoint]]) {
    func firstPiece(endingAfter meters: Double) -> Int {
      var low = 0
      var high = pieces.count
      while low < high {
        let mid = low + (high - low) / 2
        if pieces[mid].end <= meters { low = mid + 1 } else { high = mid }
      }
      return low
    }

    guard !progress.isEmpty else { return (0..<0, []) }
    let from = progress.lowerBound
    let to = progress.upperBound
    let first = firstPiece(endingAfter: from)
    let last = firstPiece(endingAfter: to)
    var lower = first
    var partial: [[GPXPoint]] = []
    if first < pieces.count, pieces[first].start < from {
      partial.append(pieces[first].clipped(from: from, to: to))
      lower += 1
    }
    if last < pieces.count, last >= lower, pieces[last].start < to {
      partial.append(pieces[last].clipped(from: from, to: to))
    }
    return (min(lower, last)..<last, partial)
  }

  init(_ route: GPXRoute) {
    var bounds = Bounds(route.legs[0].from)
    var pieces: [Piece] = []
    var pending: [Vertex] = []
    var longitude = bounds.middle

    func closeLine() {
      if pending.count > 1 { pieces.append(Piece(vertices: pending)) }
      pending = []
    }

    for leg in route.legs {
      if leg.startsSegment || pending.count >= 256 {
        closeLine()
        pending.append(Vertex(point: leg.from, meters: leg.start))
      }
      if leg.startsSegment {
        longitude = bounds.middle + (leg.from.lon - bounds.middle).remainder(dividingBy: 360)
        bounds.add(latitude: leg.from.lat, longitude: longitude)
      }
      let change = leg.from.deltaLongitude(to: leg.to)
      longitude += change
      bounds.add(latitude: leg.to.lat, longitude: longitude)

      if abs(leg.from.lon - leg.to.lon) > 180 {
        let border: Double = leg.from.lon > 0 ? 180 : -180
        // Avoid a microscopic extra piece when unwrapping an exact ±180° endpoint
        // loses a few bits, for instance 179.001° → −180°.
        let fraction: Double
        if change == 0 || leg.from.lon == border {
          fraction = 0
        } else if leg.to.lon == -border {
          fraction = 1
        } else {
          fraction = min(1, abs((border - leg.from.lon) / change))
        }
        let latitude = leg.from.lat + (leg.to.lat - leg.from.lat) * fraction
        let distance = fraction == 1 ? leg.end : leg.start + (leg.end - leg.start) * fraction
        if distance > leg.start {
          pending.append(Vertex(point: GPXPoint(lat: latitude, lon: border), meters: distance))
        }
        closeLine()
        pending.append(Vertex(point: GPXPoint(lat: latitude, lon: -border), meters: distance))
        if distance >= leg.end { continue }
      }
      pending.append(Vertex(point: leg.to, meters: leg.end))
    }
    closeLine()
    self.pieces = pieces
    self.bounds = bounds
  }

  static func point(on route: GPXRoute, at meters: Double) -> GPXPoint {
    guard meters.isFinite, meters > 0 else { return route.legs[0].from }
    let index = route.index(at: meters)
    guard index < route.legs.count else { return route.legs[route.legs.count - 1].to }
    let leg = route.legs[index]
    let fraction = (meters - leg.start) / (leg.end - leg.start)
    let longitude = leg.from.lon + leg.from.deltaLongitude(to: leg.to) * fraction
    return GPXPoint(
      lat: leg.from.lat + (leg.to.lat - leg.from.lat) * fraction,
      lon: longitude.remainder(dividingBy: 360))
  }
}
