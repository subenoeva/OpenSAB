import Foundation

/// The only outbound information is a fixed shortcut name and single-use return URLs.
/// Shortcuts can report workflow completion, never the state of the receiving player.
struct PhoneMedia {
  enum Command: String, CaseIterable {
    case previous = "OpenSAB Back"
    case toggle = "OpenSAB Play"
    case next = "OpenSAB Next"

    var title: String {
      switch self {
      case .previous: "Vorheriger Titel"
      case .toggle: "Wiedergabe oder Pause"
      case .next: "Nächster Titel"
      }
    }

    var symbol: String {
      switch self {
      case .previous: "backward.fill"
      case .toggle: "playpause.fill"
      case .next: "forward.fill"
      }
    }

    var file: URL? {
      Bundle.main.url(forResource: rawValue, withExtension: "shortcut")
    }
  }

  enum Result: String, CaseIterable {
    case success, cancel, error
  }

  static let scheme = (Bundle.main.bundleIdentifier ?? "com.opensab.ios").lowercased() + ".media"

  struct Request: Equatable {
    let id: UUID
    let command: Command

    func callback(_ result: Result) -> String {
      "\(PhoneMedia.scheme)://return/\(id.uuidString)/\(result.rawValue)"
    }

    var url: URL {
      var parts = URLComponents()
      parts.scheme = "shortcuts"
      parts.host = "x-callback-url"
      parts.path = "/run-shortcut"
      parts.queryItems =
        [URLQueryItem(name: "name", value: command.rawValue)]
        + Result.allCases.map { URLQueryItem(name: "x-" + $0.rawValue, value: callback($0)) }
      // Only fixed strings and a generated UUID enter these components.
      return parts.url!
    }
  }

  private(set) var pending: Request?
  private(set) var notice: String?

  mutating func begin(_ command: Command, enabled: Bool) -> Request? {
    guard enabled, pending == nil else { return nil }
    let request = Request(id: UUID(), command: command)
    pending = request
    notice = nil
    return request
  }

  mutating func receive(_ url: URL) {
    // Ignore appended result/error text, unrelated URLs, expired requests and replays.
    guard let pending, var parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
      parts.fragment == nil
    else { return }
    parts.query = nil
    guard let result = Result.allCases.first(where: { pending.callback($0) == parts.string })
    else { return }
    self.pending = nil
    switch result {
    case .success: notice = "Kurzbefehl beendet. Der Player meldet keinen Status an OpenSAB."
    case .cancel: notice = "Kurzbefehl abgebrochen."
    case .error:
      notice = "Prüfe in Kurzbefehle den Namen und die Aktion von „\(pending.command.rawValue)“."
    }
  }

  mutating func unavailable(_ id: UUID) {
    guard pending?.id == id else { return }
    pending = nil
    notice = "Kurzbefehle konnte nicht geöffnet werden. Prüfe, ob die App installiert ist."
  }

  mutating func timeout(_ id: UUID) {
    guard pending?.id == id else { return }
    pending = nil
    notice =
      "Keine Rückmeldung. Prüfe vor einem weiteren Tastendruck die Wiedergabe im Kontrollzentrum."
  }
}
