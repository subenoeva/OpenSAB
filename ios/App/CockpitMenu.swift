import SABProtocol

/// Offline subset of the Android carousel. No transport, media or location access.
struct CockpitMenu {
  enum Feature: String, CaseIterable {
    case weather = "Wetter"
    case navigation = "Navigation"
    case music = "Musik"

    var symbol: String {
      switch self {
      case .weather: "cloud.sun.fill"
      case .navigation: "location.north.fill"
      case .music: "music.note"
      }
    }
  }

  struct Sample {
    let title: String
    let subtitle: String
    let symbol: String
    let announcement: String

    init(_ title: String, _ subtitle: String, _ symbol: String, _ announcement: String = "") {
      self.title = title
      self.subtitle = subtitle
      self.symbol = symbol
      self.announcement = announcement
    }
  }

  private static let weather = [
    Sample(
      "19 °C", "Jetzt · Leicht bewölkt", "cloud.sun.fill", "Jetzt 19 Grad und leicht bewölkt."),
    Sample("21 °C", "In 1 Stunde · Sonnig", "sun.max.fill", "In einer Stunde sonnig bei 21 Grad."),
    Sample(
      "17 °C", "In 2 Stunden · Regen", "cloud.rain.fill", "In zwei Stunden Regen bei 17 Grad."),
  ]
  private static let route = [
    Sample(
      "350 m", "Rechts · Seestraße", "arrow.turn.up.right",
      "In 350 Metern rechts in die Seestraße abbiegen."),
    Sample(
      "1,2 km", "Links · Am Hafen", "arrow.turn.up.left",
      "In 1,2 Kilometern links in die Straße Am Hafen abbiegen."),
    Sample("Ziel erreicht", "Hafenplatz", "flag.checkered", "Du hast den Hafenplatz erreicht."),
  ]
  private static let tracks = ["Küstenstraße", "Fernlicht", "Bergpass"]

  private(set) var focus: Feature = .weather
  private(set) var isOpen = false
  private(set) var volume = 5
  private(set) var playing = false
  private(set) var announcement: String?
  private var hour = 0
  private var maneuver = 0
  private var track = 0

  var sample: Sample {
    guard isOpen else {
      return Sample(focus.rawValue, "Mit ↑ und ↓ blättern", focus.symbol)
    }
    switch focus {
    case .weather: return Self.weather[hour]
    case .navigation: return Self.route[maneuver]
    case .music:
      return Sample(
        Self.tracks[track], playing ? "Wiedergabe" : "Pausiert", playing ? "waveform" : "pause.fill"
      )
    }
  }

  var nextExample: String? {
    guard isOpen else { return nil }
    switch focus {
    case .weather: return hour == Self.weather.count - 1 ? "Zur aktuellen Stunde" : "Nächste Stunde"
    case .navigation:
      return maneuver == Self.route.count - 1 ? "Route neu beginnen" : "Nächstes Manöver"
    case .music: return nil
    }
  }

  mutating func advanceExample() {
    guard isOpen else { return }
    announcement = nil
    switch focus {
    case .weather: hour = (hour + 1) % Self.weather.count
    case .navigation: maneuver = (maneuver + 1) % Self.route.count
    case .music: break
    }
  }

  func label(_ input: Input) -> String? {
    switch input {
    case .previous: return isOpen ? "Lauter" : "Vorheriger Eintrag"
    case .next: return isOpen ? "Leiser" : "Nächster Eintrag"
    case .select: return isOpen ? (focus == .music ? "Nächster Titel" : "Ansage") : "Öffnen"
    case .back:
      guard isOpen else { return nil }
      return focus == .music ? (playing ? "Pause" : "Abspielen") : "Zurück"
    case .menu: return isOpen ? "Hauptmenü" : nil
    default: return nil
    }
  }

  func canPress(_ input: Input) -> Bool {
    switch input {
    case .previous: return isOpen ? volume < 10 : focus != Feature.allCases.first
    case .next: return isOpen ? volume > 0 : focus != Feature.allCases.last
    default: return label(input) != nil
    }
  }

  mutating func press(_ input: Input) {
    guard canPress(input) else { return }
    announcement = nil
    switch input {
    case .previous, .next:
      let up = input == .previous
      if isOpen {
        volume = min(10, max(0, volume + (up ? 1 : -1)))
      } else {
        let items = Feature.allCases
        guard let current = items.firstIndex(of: focus) else { return }
        focus = items[current + (up ? -1 : 1)]
      }
    case .select:
      if !isOpen {
        isOpen = true
      } else if focus == .music {
        track = (track + 1) % Self.tracks.count
      } else {
        announcement = sample.announcement
      }
    case .back:
      if focus == .music { playing.toggle() } else { isOpen = false }
    case .menu: isOpen = false
    default: break
    }
  }
}
