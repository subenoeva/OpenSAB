import Foundation

/// A route-relative point, never the original coordinates of a nearby private waypoint.
/// Keep direction codes independent of the label. Free text never becomes a spoken instruction.
struct GPXMarker: Codable, Equatable, Sendable {
  enum Turn: Codable, Equatable, Sendable {
    case left, right, slightLeft, slightRight, sharpLeft, sharpRight, straight, uTurn
    case roundabout(Int)

    init?(symbol: String) {
      switch symbol.lowercased() {
      case "left", "turn left": self = .left
      case "right", "turn right": self = .right
      case "left_slight", "slight left": self = .slightLeft
      case "right_slight", "slight right": self = .slightRight
      case "left_sharp", "sharp left": self = .sharpLeft
      case "right_sharp", "sharp right": self = .sharpRight
      case "straight": self = .straight
      case "u-turn", "u-turn_left", "u-turn_right": self = .uTurn
      default:
        let prefix = "roundabout_e"
        guard let n = Int(symbol.dropFirst(prefix.count)), (1...12).contains(n),
          symbol.lowercased() == prefix + String(n)
        else { return nil }
        self = .roundabout(n)
      }
    }

    /// Short codes can be arbitrary icons in other GPX dialects. Only use them
    /// for inline symbols in a BRouter track. Skip forks and exits whose
    /// meaning cannot be expressed by the existing turn vocabulary.
    init?(brouter code: String) {
      switch code {
      case "C": self = .straight
      case "TL": self = .left
      case "TR": self = .right
      case "TSLL": self = .slightLeft
      case "TSLR": self = .slightRight
      case "TSHL": self = .sharpLeft
      case "TSHR": self = .sharpRight
      case "TU", "TLU", "TRU": self = .uTurn
      default:
        guard ["RNDB", "RNLB"].contains(String(code.prefix(4))),
          let n = Int(code.dropFirst(4)), (1...12).contains(n), code.dropFirst(4) == String(n)
        else { return nil }
        self = .roundabout(n)
      }
    }

    var description: String {
      switch self {
      case .left: "Links abbiegen"
      case .right: "Rechts abbiegen"
      case .slightLeft: "Leicht links"
      case .slightRight: "Leicht rechts"
      case .sharpLeft: "Scharf links"
      case .sharpRight: "Scharf rechts"
      case .straight: "Geradeaus"
      case .uTurn: "Wendepunkt"
      case .roundabout(let n): "Kreisverkehr · \(n). Ausfahrt"
      }
    }

    var icon: String {
      switch self {
      case .left, .sharpLeft: "arrow.turn.up.left"
      case .right, .sharpRight: "arrow.turn.up.right"
      case .slightLeft: "arrow.up.left"
      case .slightRight: "arrow.up.right"
      case .straight: "arrow.up"
      case .uTurn: "arrow.uturn.down"
      case .roundabout: "circle.dashed"
      }
    }
  }

  static let limit = 512
  let leg: Int
  let fraction: Double
  let turn: Turn?
  let label: String?

  static func clean(_ raw: String) -> String? {
    let text = raw.precomposedStringWithCanonicalMapping.trimmingCharacters(
      in: .whitespacesAndNewlines)
    guard !text.isEmpty, text.utf8.count <= 96,
      text.rangeOfCharacter(from: .controlCharacters.union(.newlines)) == nil
    else { return nil }
    return text
  }

  func valid(for legs: [GPXRoute.Leg]) -> Bool {
    guard legs.indices.contains(leg), (0...1).contains(fraction), turn != nil || label != nil
    else { return false }
    if let label, Self.clean(label) != label { return false }
    if case .roundabout(let n) = turn, !(1...12).contains(n) { return false }
    // A turn requires a following road in the same track segment.
    return turn == nil || (fraction == 1 && leg + 1 < legs.count && !legs[leg + 1].startsSegment)
  }

  func meters(on route: GPXRoute) -> Double {
    let edge = route.legs[leg]
    return edge.start + fraction * (edge.end - edge.start)
  }
}

extension GPXRoute {
  /// Only inline trackpoint symbols may supply a turn. A detached waypoint is an
  /// optional landmark and has to map to just one branch of the selected track.
  func addingWaypoints(_ points: [(GPXPoint, String)]) throws -> GPXRoute {
    guard !points.isEmpty else { return self }
    var markers = source.markers ?? []
    let matcher = TrackMatcher(route: self)
    for (point, label) in points {
      guard markers.count < GPXMarker.limit else { break }
      let nearby = matcher.candidates(near: point, limit: 2)
      guard let first = nearby.first, first.distance <= 20,
        nearby.count == 1 || nearby[1].distance > 30,
        !markers.contains(where: { abs($0.meters(on: self) - first.meters) < 1 })
      else { continue }
      let edge = legs[first.index]
      let fraction = (first.meters - edge.start) / (edge.end - edge.start)
      markers.append(
        GPXMarker(leg: first.index, fraction: fraction, turn: nil, label: label))
    }
    guard markers.count > (source.markers?.count ?? 0) else { return self }
    var enriched = source
    enriched.markers = markers.sorted { $0.meters(on: self) < $1.meters(on: self) }
    return try GPXRoute(enriched)
  }
}
