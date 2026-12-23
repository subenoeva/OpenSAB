import Foundation

struct RidePrivacy: Equatable, Sendable {
  var radius = 500
  /// Optional extra zone around an existing GPX point, e.g. a stop at work.
  var stopIndex: Int?

  func filtered(_ route: GPXRoute) throws -> GPXRoute {
    guard radius >= 0 else { throw GPXError.noPath }
    var centers = [route.legs[0].from, route.legs[route.legs.count - 1].to]
    // Hide every constituent start and finish across the whole combined ride.
    // A later segment can pass through an earlier stop, even in reverse order.
    for boundary in route.source.rideBreaks ?? [] {
      guard let previous = route.source.segments[boundary - 1].last,
        let next = route.source.segments[boundary].first
      else { throw GPXError.read }
      centers.append(previous)
      centers.append(next)
    }
    if let stopIndex {
      guard route.legs.indices.contains(stopIndex) else { throw GPXError.noPath }
      centers.append(route.legs[stopIndex].to)
    }
    var segments: [[GPXPoint]] = []
    var current: [GPXPoint] = []
    func exportPoint(_ point: GPXPoint) -> GPXPoint {
      GPXPoint(lat: point.lat, lon: point.lon, elevation: point.elevation)
    }
    for leg in route.legs {
      // Triangle inequality: every point X along AB satisfies
      // d(A,P) + d(B,P) <= length(AB) + 2*d(X,P). Also drop ambiguous edges
      // whose endpoints are outside a zone but the connecting line may cross it.
      let hidden =
        radius > 0
        && centers.contains { center in
          let a = center.leg(to: leg.from).meters
          let b = center.leg(to: leg.to).meters
          return a + b <= (leg.end - leg.start) + 2 * (Double(radius) + 0.1)
        }
      if hidden || leg.startsSegment {
        if !current.isEmpty { segments.append(current) }
        current = []
      }
      guard !hidden else { continue }
      if current.isEmpty { current.append(exportPoint(leg.from)) }
      current.append(exportPoint(leg.to))
    }
    if !current.isEmpty { segments.append(current) }
    return try GPXRoute(GPXSource(name: "OpenSAB", segments: segments), isExample: route.isExample)
  }
}

enum RideFormat: String, CaseIterable, Identifiable, Sendable {
  case gpx = "GPX"
  case geoJSON = "GeoJSON"
  case csv = "CSV"
  case postcard = "Postkarte"

  var id: String { rawValue }
  var fileExtension: String { self == .postcard ? "png" : rawValue.lowercased() }
}

/// Export accepts only a privacy-filtered copy. Previews and files use exactly
/// the same geometry. Files omit private names, dates, timestamps and identifiers.
struct RideExport: Sendable {
  let analysis: RideAnalysis
  let privacy: RidePrivacy

  init(_ route: GPXRoute, privacy: RidePrivacy) throws {
    self.privacy = privacy
    self.analysis = RideAnalysis(route: try privacy.filtered(route))
  }

  func data(_ format: RideFormat) throws -> Data {
    switch format {
    case .gpx: gpx()
    case .geoJSON: try geoJSON()
    case .csv: csv()
    case .postcard: throw GPXError.store  // PNG is rendered on the main actor.
    }
  }

  private func decimal(_ value: Double) -> String {
    // Decimal point and no exponent even when near the equator or prime meridian.
    String(format: "%.8f", value)
  }

  private func gpx() -> Data {
    var text = """
      <?xml version="1.0" encoding="UTF-8"?>
      <gpx version="1.1" creator="OpenSAB" xmlns="http://www.topografix.com/GPX/1/1"><trk>
      """
    for segment in analysis.route.source.segments {
      text += "<trkseg>\n"
      for point in segment {
        text += "<trkpt lat=\"\(decimal(point.lat))\" lon=\"\(decimal(point.lon))\""
        if let elevation = point.elevation {
          text += "><ele>\(String(format: "%.2f", elevation))</ele></trkpt>\n"
        } else {
          text += "/>\n"
        }
      }
      text += "</trkseg>\n"
    }
    text += "</trk></gpx>"
    return Data(text.utf8)
  }

  private func geoJSON() throws -> Data {
    let coordinates = analysis.route.source.segments.map { segment in
      segment.map { point -> [Double] in
        var position = [point.lon, point.lat]
        if let elevation = point.elevation { position.append(elevation) }
        return position
      }
    }
    return try JSONSerialization.data(withJSONObject: [
      "type": "MultiLineString", "coordinates": coordinates,
    ])
  }

  private func csv() -> Data {
    var rows = "segment,latitude,longitude,elevation_m\r\n"
    for (i, segment) in analysis.route.source.segments.enumerated() {
      for point in segment {
        let elevation = point.elevation.map { String(format: "%.2f", $0) } ?? ""
        rows += "\(i + 1),\(decimal(point.lat)),\(decimal(point.lon)),\(elevation)\r\n"
      }
    }
    return Data(rows.utf8)
  }
}
