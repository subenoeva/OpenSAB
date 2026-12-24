import Foundation

/// A replaceable snapshot. No track geometry, identifiers, place names or titles.
struct WristSnapshot: Codable, Equatable, Sendable {
  enum Mode: String, Codable { case route, entry, rejoin, waiting, paused, end }
  let mode: Mode
  let updated: Date
  let example: Bool
  var meters: Int?
  var halt: Int?
  var minutes: Int?
  var progress: Double?

  func usable(at now: Date) -> Bool {
    let age = now.timeIntervalSince(updated)
    guard (0..<90).contains(age), mode != .end else { return false }
    if let progress, !(0...1).contains(progress) { return false }
    if let minutes, minutes < 0 { return false }
    if let halt, halt < 0 { return false }
    if let meters, meters < 0 { return false }
    return true
  }
}

extension WristSnapshot {
  static let request = Data("tour.read.v1".utf8)

  /// Polling must never refresh the age of a cached GPS update.
  static func reply(to request: Data, current: Self?, at now: Date) -> Data {
    guard request == Self.request else { return Data() }
    let stopped = Self(mode: .end, updated: now, example: false)
    let update = current.flatMap { $0.usable(at: now) ? $0 : nil } ?? stopped
    return (try? JSONEncoder().encode(update)) ?? Data()
  }

  static func decode(_ data: Data?, after previous: Self?, at now: Date) -> Self? {
    guard let data, data.count <= 1024,
      let update = try? JSONDecoder().decode(Self.self, from: data),
      update.updated <= now, update.mode == .end || update.usable(at: now) else { return nil }
    if let previous, previous.updated <= now, previous.updated >= update.updated { return nil }
    return update
  }
}

/// Hysteresis avoids repeated signals from GPS jitter. Only a fresh pair of
/// on-route updates can trigger a pulse, never restoring an old watch context.
struct WristHaltAlert {
  private var armed = false
  private var previous: Date?

  mutating func receive(_ state: WristSnapshot, at now: Date, enabled: Bool) -> Bool {
    guard enabled, !state.example, state.mode == .route, state.usable(at: now),
      now.timeIntervalSince(state.updated) <= 15, let distance = state.halt else {
      self = Self()
      return false
    }
    if let previous {
      guard state.updated > previous else { return false }
      if state.updated.timeIntervalSince(previous) > 30 { armed = false }
    }
    previous = state.updated
    if distance > 400 { armed = true }
    guard armed, (1...300).contains(distance) else { return false }
    armed = false
    return true
  }
}
