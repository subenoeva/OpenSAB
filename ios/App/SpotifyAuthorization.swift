import CryptoKit
import Foundation
import Security

enum SpotifyError: String, Error {
  case client = "Prüfe die Client-ID im Spotify Developer Dashboard."
  case browser = "Der Anmeldedialog konnte nicht geöffnet werden."
  case cancelled = "Anmeldung abgebrochen."
  case callback =
    "Spotify hat ein anderes Rücksprungziel geliefert. Prüfe die Redirect URI im Dashboard. (S1)"
  case unexpectedFragment =
    "Unerwartetes Rückgabeformat. Starte die Anmeldung direkt in OpenSAB neu. (S2)"
  case missingState = "In der Spotify-Antwort fehlt die Sitzungskennung. Melde dich erneut an. (S3)"
  case differentState =
    "Die Antwort gehört zu einer anderen Anmeldung. Schließe ältere Anmeldefenster und versuche es erneut. (S4)"
  case missingCode =
    "Spotify hat keinen eindeutigen Anmeldecode geliefert. Prüfe den App-Zugang im Dashboard. (S5)"
  case refused =
    "Spotify hat die Anmeldung abgelehnt. Prüfe die Freigabe und das Konto im Dashboard. (S6)"
  case login = "Bitte Spotify erneut verbinden und beide Zugriffe erlauben."
  case storage =
    "Der Schlüsselbund ist nicht verfügbar. Entsperre das iPhone und versuche es erneut."
  case offline = "Spotify ist nicht erreichbar. Prüfe deine Internetverbindung."
  case unavailable = "Spotify hat keine gültige Antwort gesendet. Bitte später aktualisieren."
  case forbidden =
    "Spotify verweigert den Zugriff. Prüfe Premium, Gerätefreigabe und App-Zugang im Spotify Dashboard."
  case rate = "Spotify begrenzt gerade die Anfragen."
  case quota = "Das Spotify-Kontingent für diese App ist aufgebraucht."
  case device = "Kein aktives Gerät. Starte die Wiedergabe in Spotify und aktualisiere danach."
  case changed = "Titel oder Gerät hat sich geändert. Prüfe die Anzeige vor dem nächsten Befehl."
  case restricted = "Dieses Gerät oder dieser Titel erlaubt die Aktion nicht."
}

/// One short-lived PKCE transaction. Never persist its verifier, state or authorization code.
struct SpotifyLogin {
  static let scheme = (Bundle.main.bundleIdentifier ?? "com.opensab.ios").lowercased() + ".spotify"
  static let redirect = "\(scheme)://callback"
  static let scopes = ["user-read-playback-state", "user-modify-playback-state"]
  static let libraryScopes = ["playlist-read-private", "user-library-read"]
  let wantsLibrary: Bool
  let clientID: String
  let verifier: String
  let state: String

  init(_ clientID: String, wantsLibrary: Bool = false) throws {
    self.wantsLibrary = wantsLibrary
    let id = clientID.trimmingCharacters(in: .whitespacesAndNewlines)
    guard id.count == 32, id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) })
    else { throw SpotifyError.client }
    self.clientID = id
    verifier = try Self.random()
    state = try Self.random()
  }

  private static func random() throws -> String {
    var bytes = [UInt8](repeating: 0, count: 32)
    guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
      throw SpotifyError.browser
    }
    return base64URL(Data(bytes))
  }

  private static func base64URL(_ data: Data) -> String {
    data.base64EncodedString()
      .replacingOccurrences(of: "+", with: "-")
      .replacingOccurrences(of: "/", with: "_")
      .replacingOccurrences(of: "=", with: "")
  }

  static func challenge(_ verifier: String) -> String {
    base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
  }

  var url: URL {
    get throws {
      var components = URLComponents()
      components.scheme = "https"
      components.host = "accounts.spotify.com"
      components.path = "/authorize"
      components.queryItems = [
        .init(name: "client_id", value: clientID), .init(name: "response_type", value: "code"),
        .init(name: "redirect_uri", value: Self.redirect),
        .init(
          name: "scope",
          value: (Self.scopes + (wantsLibrary ? Self.libraryScopes : [])).joined(separator: " ")),
        .init(name: "state", value: state), .init(name: "code_challenge_method", value: "S256"),
        .init(name: "code_challenge", value: Self.challenge(verifier)),
      ]
      guard let url = components.url else { throw SpotifyError.browser }
      return url
    }
  }

  func code(in url: URL) throws -> String {
    guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
      parts.scheme?.lowercased() == Self.scheme,
      parts.percentEncodedHost?.lowercased() == "callback",
      parts.user == nil, parts.password == nil, parts.port == nil,
      parts.percentEncodedPath.isEmpty || parts.percentEncodedPath == "/"
    else { throw SpotifyError.callback }
    // A redirect may end in an empty fragment delimiter. Never accept credentials from a fragment.
    guard (parts.percentEncodedFragment ?? "").isEmpty else {
      throw SpotifyError.unexpectedFragment
    }
    let items = parts.queryItems ?? []
    let states = items.filter { $0.name == "state" }
    guard !states.isEmpty else { throw SpotifyError.missingState }
    guard states.count == 1, states.first?.value == state else { throw SpotifyError.differentState }
    if let issue = items.first(where: { $0.name == "error" }) {
      throw issue.value == "access_denied" ? SpotifyError.cancelled : SpotifyError.refused
    }
    let codes = items.filter { $0.name == "code" }
    guard codes.count == 1, let code = codes.first?.value, !code.isEmpty else {
      throw SpotifyError.missingCode
    }
    return code
  }
}

struct SpotifyGrant: Codable, Equatable {
  let clientID: String
  let refreshToken: String
  // Optional for grants issued before the library feature.
  var library: Bool? = nil
}

@MainActor protocol SpotifyVault {
  func load() throws -> SpotifyGrant?
  func save(_ grant: SpotifyGrant) throws
  func clear() throws
}

/// A single, non-synchronizing item separate from the motorcycle credentials.
@MainActor struct SpotifyKeychain: SpotifyVault {
  private let query: [CFString: Any]

  init(testID: UUID? = nil) {
    query = [
      kSecClass: kSecClassGenericPassword, kSecAttrService: "com.opensab.ios.spotify",
      kSecAttrAccount: testID?.uuidString ?? "player", kSecAttrSynchronizable: false,
    ]
  }

  func load() throws -> SpotifyGrant? {
    var request = query
    request[kSecReturnData] = true
    var item: CFTypeRef?
    let status = SecItemCopyMatching(request as CFDictionary, &item)
    if status == errSecItemNotFound { return nil }
    guard status == errSecSuccess, let bytes = item as? Data,
      let grant = try? JSONDecoder().decode(SpotifyGrant.self, from: bytes)
    else { throw SpotifyError.storage }
    return grant
  }

  func save(_ grant: SpotifyGrant) throws {
    let values: [CFString: Any] = [
      kSecValueData: try JSONEncoder().encode(grant),
      kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
    ]
    let status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
    if status == errSecItemNotFound {
      let insert = query.merging(values) { _, value in value }
      guard SecItemAdd(insert as CFDictionary, nil) == errSecSuccess else {
        throw SpotifyError.storage
      }
    } else if status != errSecSuccess {
      throw SpotifyError.storage
    }
  }

  func clear() throws {
    let status = SecItemDelete(query as CFDictionary)
    guard status == errSecSuccess || status == errSecItemNotFound else {
      throw SpotifyError.storage
    }
  }
}
