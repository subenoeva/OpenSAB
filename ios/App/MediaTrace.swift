import Foundation
import SABProtocol
import SABSession

/// Only fixed vocabulary and relative measurements may leave the phone.
struct MediaTrace: Encodable {
  enum Source: String, Encodable { case phone, motorcycle, example }
  enum Marker: String, Encodable {
    case brief = "Kurz drücken"
    case hold = "Gedrückt halten"
    case control = "iPhone-Taste"
  }
  enum End: String, Encodable {
    case manual = "Manuell beendet"
    case inactive = "Ansicht verlassen oder iPhone inaktiv"
    case disconnected = "Verbindung unterbrochen"
    case route = "Audioausgabe gewechselt"
    case interrupted = "Audio unterbrochen"
    case limit = "Ereignisgrenze erreicht"
    case timeout = "Zwei Minuten erreicht"
    case example = "Beispiel beendet"
  }
  enum Kind: String, Encodable { case start, marker, button, mode, volume }
  struct Entry: Identifiable, Encodable {
    let id: Int
    let ms: Int
    let kind: Kind
    let label: String
    var code: UInt8?
    var volume: Int?
    var delta: Int?
    var repeatMS: Int?
    var isBoundary: Bool { kind == .marker || kind == .mode }
  }

  /// A temporal association is not evidence that the key caused the change.
  enum Direction: String, Encodable { case matching, opposite, otherKey }

  struct Pair: Encodable, Equatable {
    let direction: Direction
    let buttonID: Int
    let volumeID: Int
    let offsetMS: Int
  }

  static let limit = 256
  static let maxMS = 120_000
  let schema = 1
  let windowMS = 500
  let source: Source
  let engine: String?
  let output: String
  let volumeUnit = "percent"
  let initialMode: String?
  private(set) var entries: [Entry] = []
  private(set) var end: End?
  private(set) var durationMS: Int?
  private(set) var pairs: [Pair] = []

  init(
    source: Source, engine: SessionEngine? = nil, output: HelmetRoute.Kind? = nil,
    initialMode: Session.Phase? = nil, volume: Int
  ) {
    self.source = source
    self.engine = engine?.rawValue
    self.output = output?.rawValue ?? "Unbestimmt"
    self.initialMode = initialMode?.rawValue
    entries = [Entry(id: 0, ms: 0, kind: .start, label: "Start", volume: max(0, min(100, volume)))]
  }

  var level: Int { entries.last(where: { $0.volume != nil })?.volume ?? 0 }
  var buttons: Int { entries.filter { $0.kind == .button }.count }
  var changes: Int { entries.filter { $0.kind == .volume }.count }

  mutating func record(_ input: Input, at ms: Int) {
    guard ms >= 0, source != .phone else { return }
    let kind: Kind = input == .grant || input == .honda ? .mode : .button
    var event = Entry(
      id: entries.count, ms: ms, kind: kind, label: input.name, code: input.rawValue)
    if kind == .button, let previous = entries.last(where: { $0.kind != .volume }),
      previous.code == input.rawValue
    {
      event.repeatMS = ms - previous.ms
    }
    append(event)
  }

  mutating func volume(_ value: Int, at ms: Int) {
    guard (0...100).contains(value), value != level else { return }
    let delta = value - level
    append(
      Entry(
        id: entries.count, ms: ms, kind: .volume,
        label: delta > 0 ? "Lauter" : "Leiser", volume: value, delta: delta))
  }

  mutating func mark(_ marker: Marker, at ms: Int) {
    append(Entry(id: entries.count, ms: ms, kind: .marker, label: marker.rawValue))
  }

  private mutating func append(_ item: Entry) {
    guard end == nil, item.ms >= (entries.last?.ms ?? 0) else { return }
    guard item.ms < Self.maxMS else {
      finish(.timeout, at: Self.maxMS)
      return
    }
    entries.append(item)
    if entries.count >= Self.limit { finish(.limit, at: item.ms) }
  }

  mutating func finish(_ reason: End, at ms: Int) {
    guard end == nil else { return }
    end = reason
    durationMS = max(entries.last?.ms ?? 0, min(ms, Self.maxMS))
    // Exclude the final window on audio path disruption. A level on a new output
    // can arrive before iOS posts its route change notification.
    let cutoff =
      reason == .route || reason == .interrupted ? (durationMS ?? 0) - windowMS : Self.maxMS
    for segment in entries.split(whereSeparator: { $0.isBoundary }) {
      guard let first = segment.first else { continue }
      let marker = entries.prefix(first.id).last(where: { $0.kind == .marker })
      guard marker?.label != Marker.control.rawValue else { continue }
      let keys = segment.filter { $0.kind == .button }
      let levels = segment.filter { $0.kind == .volume }
      for key in keys {
        let near = levels.filter { abs($0.ms - key.ms) <= windowMS }
        guard near.count == 1, let change = near.first,
          max(change.ms, key.ms) < cutoff,
          keys.filter({ abs($0.ms - change.ms) <= windowMS }).count == 1
        else { continue }
        let direction: Direction
        switch key.code {
        case Input.volumeUp.rawValue: direction = (change.delta ?? 0) > 0 ? .matching : .opposite
        case Input.volumeDown.rawValue: direction = (change.delta ?? 0) < 0 ? .matching : .opposite
        default: direction = .otherKey
        }
        pairs.append(
          Pair(
            direction: direction, buttonID: key.id, volumeID: change.id,
            offsetMS: change.ms - key.ms))
      }
    }
  }

  static var example: Self {
    var trace = Self(source: .example, volume: 35)
    trace.record(.grant, at: 20)
    trace.mark(.brief, at: 500)
    trace.record(.volumeUp, at: 1_000)
    trace.volume(41, at: 1_085)
    trace.mark(.hold, at: 2_500)
    trace.record(.next, at: 3_000)
    trace.record(.next, at: 3_240)
    trace.volume(35, at: 3_310)
    trace.mark(.control, at: 4_500)
    trace.volume(41, at: 5_000)
    trace.finish(.example, at: 6_000)
    return trace
  }
}
