import ActivityKit
import Foundation

/// Deliberately excludes titles, road names, locations, dates of travel and Bluetooth identifiers.
struct TourAttributes: ActivityAttributes {
  struct ContentState: Codable, Hashable {
    enum Phase: String, Codable {
      case tracking = "Auf der Strecke"
      case approach = "Zum Einstieg"
      case rejoin = "Zurück zur Strecke"
      case paused = "Pausiert"
      case noGPS = "Warte auf GPS"
      case arrived = "Ziel erreicht"
    }

    var phase: Phase
    var distance: String
    var progress: Double
    var example: Bool
    var nextHalt: String?
    var remainingMinutes: Int?

    var symbol: String {
      switch phase {
      case .tracking: "location.north.fill"
      case .approach, .rejoin: "arrow.triangle.branch"
      case .arrived: "flag.checkered"
      case .paused: "pause.circle"
      case .noGPS: "location.slash"
      }
    }

    var caption: String {
      switch phase {
      case .approach, .rejoin: "Luftlinie"
      case .tracking: "GPX verbleibend"
      case .paused, .noGPS, .arrived: ""
      }
    }
  }
}
