import CoreGraphics
import Foundation

enum GPXError: String, Error, LocalizedError {
  case size = "Die Datei ist größer als 5 MB."
  case pointLimit = "Die Strecke enthält mehr als 50.000 Punkte."
  case xml = "Wähle eine gültige GPX-Datei in UTF-8 ohne DTD oder eigene XML-Entitäten."
  case coordinate = "Ein GPX-Punkt enthält ungültige oder fehlende Koordinaten."
  case noPath = "Die Strecke braucht mindestens zwei unterschiedliche Punkte im selben Abschnitt."
  case read = "Die Datei konnte nicht gelesen werden."
  case store = "Die Strecke konnte nicht auf dem iPhone gespeichert werden."
  case delete = "Die gespeicherte Strecke konnte nicht gelöscht werden."
  var errorDescription: String? { rawValue }
}

struct GPXPoint: Codable, Equatable, Sendable {
  let lat: Double
  let lon: Double
  var elevation: Double?
  var time: Date?

  var isValid: Bool {
    (-90...90).contains(lat) && (-180...180).contains(lon)
      && (-12_000...100_000).contains(elevation ?? 0)
      && (-62_135_596_800..<253_402_300_800).contains(time?.timeIntervalSince1970 ?? 0)
  }

  /// Short arc on a sphere. Unwrap longitudes for routes crossing the date line.
  func deltaLongitude(to other: Self) -> Double {
    (other.lon - lon).remainder(dividingBy: 360)
  }

  func leg(to other: Self) -> (meters: Double, bearing: Double) {
    let a = lat * .pi / 180
    let b = other.lat * .pi / 180
    let d = deltaLongitude(to: other) * .pi / 180
    let h = pow(sin((b - a) / 2), 2) + cos(a) * cos(b) * pow(sin(d / 2), 2)
    let meters = 12_742_000 * asin(sqrt(min(1, max(0, h))))
    let heading = atan2(sin(d) * cos(b), cos(a) * sin(b) - sin(a) * cos(b) * cos(d))
    return (meters, (heading * 180 / .pi + 360).truncatingRemainder(dividingBy: 360))
  }
}

/// Save only the selected route. Never retain the XML, extensions or file URL.
struct GPXSource: Codable, Equatable, Sendable {
  let name: String
  let segments: [[GPXPoint]]
  /// Segment indices where a further ride begins. A normal GPX segment break
  /// need not be a ride boundary. Store no additional positions or source IDs.
  var rideBreaks: [Int]?
  var markers: [GPXMarker]?
  static let maximumRides = 10
  var rideCount: Int { (rideBreaks?.count ?? 0) + 1 }
}

struct GPXRoute: Sendable {
  struct Leg: Sendable {
    let from: GPXPoint
    let to: GPXPoint
    let startsSegment: Bool
    let destinationNumber: Int
    let start: Double
    let end: Double
    let bearing: Double
  }

  let source: GPXSource
  let legs: [Leg]
  let length: Double
  let isExample: Bool
  let plot: GPXPlot
  /// URL of the private, local copy only. Not part of GPXSource, exports or backups.
  var storedFile: URL?
  var storedVersion: TourPlanStore.SourceVersion?
  var name: String { source.name }
  var isSegmented: Bool { source.segments.count > 1 }

  func reversedForGuidance() throws -> GPXRoute {
    let segments = source.segments.reversed().map { segment in
      segment.reversed().map { GPXPoint(lat: $0.lat, lon: $0.lon, elevation: $0.elevation) }
    }
    let breaks = source.rideBreaks?.reversed().map { segments.count - $0 }
    let places =
      source.markers?.reversed().compactMap { marker -> GPXMarker? in
        guard marker.turn == nil else { return nil }
        return GPXMarker(
          leg: legs.count - 1 - marker.leg, fraction: 1 - marker.fraction,
          turn: nil, label: marker.label)
      } ?? []
    return try GPXRoute(
      GPXSource(
        name: name, segments: segments, rideBreaks: breaks,
        markers: places.isEmpty ? nil : places), isExample: isExample)
  }

  init(_ source: GPXSource, isExample: Bool = false) throws {
    guard source.segments.reduce(0, { $0 + $1.count }) <= GPXReader.maxPoints else {
      throw GPXError.pointLimit
    }
    var meters = 0.0
    var segments: [[GPXPoint]] = []
    var result: [Leg] = []
    for segment in source.segments {
      guard segment.allSatisfy(\.isValid) else { throw GPXError.coordinate }
      guard var previous = segment.first else { continue }
      var points = [previous]
      for point in segment.dropFirst() {
        let leg = previous.leg(to: point)
        guard leg.meters >= 0.05 else { continue }
        result.append(
          Leg(
            from: previous, to: point, startsSegment: points.count == 1,
            destinationNumber: result.count + segments.count + 2,
            start: meters, end: meters + leg.meters, bearing: leg.bearing))
        meters += leg.meters
        previous = point
        points.append(point)
      }
      if points.count > 1 { segments.append(points) }
    }
    guard !result.isEmpty else { throw GPXError.noPath }
    if let breaks = source.rideBreaks {
      // Do not silently drop a privacy boundary when normalizing damaged input.
      guard !breaks.isEmpty, breaks.count < GPXSource.maximumRides,
        segments.count == source.segments.count,
        breaks.allSatisfy({ $0 > 0 && $0 < segments.count }),
        zip(breaks, breaks.dropFirst()).allSatisfy({ $0 < $1 })
      else { throw GPXError.read }
    }
    if let markers = source.markers {
      guard markers.count <= GPXMarker.limit, markers.allSatisfy({ $0.valid(for: result) }),
        zip(markers, markers.dropFirst()).allSatisfy({
          ($0.leg, $0.fraction) < ($1.leg, $1.fraction)
        })
      else { throw GPXError.read }
    }
    self.legs = result
    self.isExample = isExample
    self.plot = GPXPlot(legs: result)
    length = meters
    let sanitized = source.name.unicodeScalars.prefix(96).filter {
      !CharacterSet.controlCharacters.contains($0)
    }
    let name = String(String.UnicodeScalarView(sanitized)).trimmingCharacters(
      in: .whitespacesAndNewlines)
    self.source = GPXSource(
      name: name.isEmpty ? "GPX-Strecke" : name, segments: segments, rideBreaks: source.rideBreaks,
      markers: source.markers)
  }

  /// At a segment boundary the simulation jumps to the first point of the next segment.
  /// Missing road geometry never contributes to the mileage.
  func index(at meters: Double) -> Int {
    var low = 0
    var high = legs.count
    while low < high {
      let mid = low + (high - low) / 2
      if legs[mid].end <= meters { low = mid + 1 } else { high = mid }
    }
    return low
  }

  static let example = try! GPXRoute(
    GPXSource(
      name: "Hafenrunde",
      segments: [
        [
          GPXPoint(lat: 53.5440, lon: 9.9820), GPXPoint(lat: 53.5450, lon: 9.9860),
          GPXPoint(lat: 53.5465, lon: 9.9888), GPXPoint(lat: 53.5470, lon: 9.9930),
          GPXPoint(lat: 53.5450, lon: 9.9975), GPXPoint(lat: 53.5455, lon: 10.0018),
          GPXPoint(lat: 53.5436, lon: 10.0044), GPXPoint(lat: 53.5401, lon: 10.0034),
          GPXPoint(lat: 53.5398, lon: 9.9994), GPXPoint(lat: 53.5410, lon: 9.9950),
          GPXPoint(lat: 53.5404, lon: 9.9887), GPXPoint(lat: 53.5417, lon: 9.9831),
        ]
      ]), isExample: true)
}

/// Local equirectangular preview. Compute projection and bounds only once per import.
struct GPXPlot: Sendable {
  struct Line: Sendable {
    let start: CGPoint
    let end: CGPoint
  }
  let bounds: CGRect
  let lines: [Line]
  let heightRange: ClosedRange<Double>?

  fileprivate init(legs: [GPXRoute.Leg]) {
    let mean = legs.reduce(0.0) { $0 + $1.from.lat + $1.to.lat } / Double(2 * legs.count)
    let scale = max(0.000001, cos(mean * .pi / 180))
    var previous = legs[0].from
    var longitude = 0.0
    var bounds = CGRect.null
    var low = Double.infinity
    var high = -Double.infinity
    var complete = true
    lines = legs.map { leg in
      if let a = leg.from.elevation, let b = leg.to.elevation {
        low = min(low, a, b)
        high = max(high, a, b)
      } else {
        complete = false
      }
      longitude += previous.deltaLongitude(to: leg.from)
      let start = CGPoint(x: longitude * scale, y: -leg.from.lat)
      longitude += leg.from.deltaLongitude(to: leg.to)
      let end = CGPoint(x: longitude * scale, y: -leg.to.lat)
      previous = leg.to
      bounds = bounds.union(CGRect(origin: start, size: .zero)).union(
        CGRect(origin: end, size: .zero))
      return Line(start: start, end: end)
    }
    self.bounds = bounds
    heightRange = complete && high > low ? low...high : nil
  }

  func position(at index: Int, fraction: Double) -> CGPoint {
    let line = lines[index]
    return CGPoint(
      x: line.start.x + (line.end.x - line.start.x) * fraction,
      y: line.start.y + (line.end.y - line.start.y) * fraction)
  }
}

/// Bounded, namespace-aware GPX 1.0/1.1 parser. Prefer the first usable track, then
/// the first route, then waypoints in document order. Never join separate tracks.
final class GPXReader: NSObject, XMLParserDelegate {
  static let maxBytes = 5_000_000
  static let maxPoints = 50_000

  static func parse(_ data: Data, fallback: String = "GPX-Strecke") throws -> GPXRoute {
    guard data.count <= maxBytes else { throw GPXError.size }
    // Reject declarations before XMLParser gets any chance to expand internal entities.
    guard !data.contains(0), let xml = String(data: data, encoding: .utf8),
      !xml.contains("<!DOCTYPE"), !xml.contains("<!ENTITY")
    else { throw GPXError.xml }
    if let end = xml.range(of: "?>"), xml[..<end.lowerBound].contains("<?xml") {
      let header = xml[..<end.lowerBound].lowercased()
      if header.contains("encoding"),
        header.range(of: #"encoding\s*=\s*["']utf-?8["']"#, options: .regularExpression) == nil
      {
        throw GPXError.xml
      }
    }
    let reader = GPXReader()
    let parser = XMLParser(data: data)
    parser.shouldProcessNamespaces = true
    parser.shouldResolveExternalEntities = false
    parser.externalEntityResolvingPolicy = .never
    parser.delegate = reader
    let valid = parser.parse()
    if let failure = reader.failure { throw failure }
    guard valid && parser.parserError == nil && reader.path.isEmpty else { throw GPXError.xml }
    var source = reader.track ?? reader.route ?? GPXSource(name: "", segments: [reader.waypoints])
    if source.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      source = GPXSource(name: fallback, segments: source.segments, markers: source.markers)
    }
    return try GPXRoute(source).addingWaypoints(reader.namedPoints)
  }

  private var path: [String] = []
  private var namespace: String?
  private var brouter = false
  private var count = 0
  private var name = ""
  private var segments: [[GPXPoint]] = []
  private var waypoints: [GPXPoint] = []
  private var namedPoints: [(GPXPoint, String)] = []
  private var markers: [GPXMarker] = []
  private var edges = 0
  private var last: GPXPoint?
  private var symbol: String?
  private var symbolCount = 0
  private var pointName: String?
  private var comment: String?
  private var pending: GPXPoint?
  private var pointDepth = 0
  private var metadata = ""
  private var track: GPXSource?
  private var route: GPXSource?
  private var failure: GPXError?

  private func abort(_ parser: XMLParser, _ reason: GPXError) {
    failure = reason
    parser.abortParsing()
  }

  func parser(
    _ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
    qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]
  ) {
    guard path.count < 48 else { return abort(parser, .xml) }
    if path.isEmpty {
      guard elementName == "gpx",
        ["", "http://www.topografix.com/GPX/1/0", "http://www.topografix.com/GPX/1/1"].contains(
          namespaceURI ?? "")
      else { return abort(parser, .xml) }
      namespace = namespaceURI
      brouter =
        namespaceURI == "http://www.topografix.com/GPX/1/1"
        && attributeDict["creator"]?.hasPrefix("BRouter-") == true
    }
    path.append(namespaceURI == namespace ? elementName : "")
    if pending != nil && path.count == pointDepth + 1 {
      metadata = ""
      if path.last == "sym" { symbolCount += 1 }
    }
    if pending != nil, path.count == pointDepth + 2, path[pointDepth] == "sym" {
      // Mixed markup must never concatenate fragments into an instruction.
      symbolCount += 1
    }
    switch path {
    case ["gpx", "trk"], ["gpx", "rte"]:
      edges = 0
      markers = []
      last = nil
      name = ""
      segments = elementName == "rte" ? [[]] : []
    case ["gpx", "trk", "trkseg"]:
      last = nil
      segments.append([])
    case ["gpx", "wpt"], ["gpx", "rte", "rtept"], ["gpx", "trk", "trkseg", "trkpt"]:
      count += 1
      guard count <= Self.maxPoints else { return abort(parser, .pointLimit) }
      guard let lat = coordinate(attributeDict["lat"]), let lon = coordinate(attributeDict["lon"])
      else { return abort(parser, .coordinate) }
      let point = GPXPoint(lat: lat, lon: lon)
      guard point.isValid else { return abort(parser, .coordinate) }
      symbol = nil
      symbolCount = 0
      pointName = nil
      comment = nil
      pending = point
      pointDepth = path.count
    default: break
    }
  }

  private func coordinate(_ raw: String?) -> Double? {
    guard let raw, raw.utf8.count <= 64 else { return nil }
    let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard text.allSatisfy({ "0123456789.-+eE".contains($0) }) else { return nil }
    return Double(text)
  }

  func parser(_ parser: XMLParser, foundCharacters string: String) {
    if pending != nil, path.count == pointDepth + 1, metadata.utf8.count <= 96,
      ["ele", "time", "sym", "name", "cmt"].contains(path.last ?? "")
    {
      metadata += String(string.unicodeScalars.prefix(97))
    }
    guard name.utf8.count < 384, path == ["gpx", "trk", "name"] || path == ["gpx", "rte", "name"]
    else { return }
    name += String(string.unicodeScalars.prefix(96))
  }

  func parser(_ parser: XMLParser, foundCDATA block: Data) {
    if let text = String(data: block, encoding: .utf8) {
      self.parser(parser, foundCharacters: text)
    }
  }

  func parser(
    _ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?,
    qualifiedName qName: String?
  ) {
    defer { _ = path.popLast() }
    if var point = pending {
      if path.count == pointDepth + 1, metadata.utf8.count <= 96 {
        switch path.last {
        case "name": pointName = GPXMarker.clean(metadata)
        case "cmt": comment = GPXMarker.clean(metadata)
        case "sym": symbol = GPXMarker.clean(metadata)
        case "ele":
          point.elevation = coordinate(metadata)
        case "time":
          let text = metadata.trimmingCharacters(in: .whitespacesAndNewlines)
          point.time = try? Date.ISO8601FormatStyle(includingFractionalSeconds: text.contains("."))
            .parse(text)
        default: break
        }
        if point.isValid { pending = point }
      } else if path.count == pointDepth {
        if elementName == "wpt" {
          waypoints.append(point)
          if let pointName, namedPoints.count < 32 { namedPoints.append((point, pointName)) }
        } else {
          // Match the exact normalization in GPXRoute.init. Bind turns to their
          // own occurrence even when the path returns to the same coordinates.
          if let previous = last {
            if previous.leg(to: point).meters >= 0.05 {
              if markers.count < GPXMarker.limit {
                var turn: GPXMarker.Turn?
                if symbolCount == 1, let symbol {
                  turn = GPXMarker.Turn(symbol: symbol)
                  if turn == nil, brouter, elementName == "trkpt" {
                    turn = GPXMarker.Turn(brouter: symbol)
                  }
                }
                let label = turn == nil ? pointName : comment ?? pointName
                if turn != nil || label != nil {
                  markers.append(GPXMarker(leg: edges, fraction: 1, turn: turn, label: label))
                }
              }
              last = point
              edges += 1
            }
          } else {
            last = point
          }
          segments[segments.count - 1].append(point)
        }
        pending = nil
      }
      return
    }
    // Never announce a turn across a track gap or at the very end.
    if path == ["gpx", "trk", "trkseg"] || path == ["gpx", "rte"],
      let final = markers.last, final.leg == edges - 1, final.turn != nil
    {
      markers.removeLast()
    }
    guard path == ["gpx", "trk"] || path == ["gpx", "rte"] else { return }
    let usable = segments.contains { points in
      guard let first = points.first else { return false }
      return points.dropFirst().contains { first.leg(to: $0).meters >= 0.05 }
    }
    if usable {
      let source = GPXSource(
        name: name, segments: segments, markers: markers.isEmpty ? nil : markers)
      if elementName == "trk" { track = track ?? source } else { route = route ?? source }
    }
    segments = []
  }
}
