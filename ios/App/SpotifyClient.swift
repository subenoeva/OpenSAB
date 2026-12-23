import Foundation

/// Only state needed for the controls. No profile or playback history.
struct SpotifyPlayback: Decodable, Equatable {
  struct Device: Decodable, Equatable {
    let id: String?
    let name: String
    let isActive: Bool
    let isRestricted: Bool
    let isPrivateSession: Bool

    enum CodingKeys: String, CodingKey {
      case name, id
      case isActive = "is_active"
      case isRestricted = "is_restricted"
      case isPrivateSession = "is_private_session"
    }
  }

  struct Item: Decodable, Equatable {
    struct Artist: Decodable, Equatable { let name: String }
    let id: String?
    let type: String
    let name: String
    let artists: [Artist]?
  }

  struct Actions: Decodable, Equatable {
    let disallows: [String: Bool]?
  }

  let device: Device
  let isPlaying: Bool
  let item: Item?
  let actions: Actions?

  enum CodingKeys: String, CodingKey {
    case device, item, actions
    case isPlaying = "is_playing"
  }

  var snapshot: MusicSnapshot {
    let song =
      device.isPrivateSession
      ? nil
      : item.map {
        MusicSnapshot.Song(title: $0.name, artist: $0.artists?.map(\.name).joined(separator: ", "))
      }
    return MusicSnapshot(playback: isPlaying ? .playing : .paused, song: song)
  }

  var url: URL {
    guard !device.isPrivateSession, let item, let id = item.id, !id.isEmpty,
      id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }),
      ["track", "episode"].contains(item.type)
    else { return Self.spotify }
    return Self.spotify.appending(path: item.type).appending(path: id)
  }

  // Static trusted origin, also used to open the Spotify app via its universal link.
  static let spotify = URL(string: "https://open.spotify.com")!

  func allows(_ command: MusicCommand) -> Bool {
    guard device.isActive, device.controllable, snapshot.allows(command)
    else { return false }
    let action: String =
      switch command {
      case .pause: "pausing"
      case .play: "resuming"
      case .previous: "skipping_prev"
      case .next: "skipping_next"
      }
    return actions?.disallows?[action] != true
  }
}

private final class SpotifyNoRedirect: NSObject, URLSessionTaskDelegate {
  func urlSession(
    _ session: URLSession, task: URLSessionTask,
    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
    completionHandler: @escaping @Sendable (URLRequest?) -> Void
  ) {
    completionHandler(nil)
  }
}

@MainActor final class SpotifyClient {
  typealias Fetch = (URLRequest) async throws -> (Data, HTTPURLResponse)
  private let vault: any SpotifyVault
  private let fetch: Fetch
  private let now: () -> Date
  private var bearer: String?
  private var expiry = Date.distantPast
  @MainActor final class RateLimit {
    static let shared = RateLimit()
    private(set) var blockedUntil = Date.distantPast
    private(set) var reason = SpotifyError.rate

    func block(at date: Date, header: String?, data: Data) {
      struct Problem: Decodable {
        struct Detail: Decodable { let reason: String? }
        let error: Detail
      }
      let problem = data.count <= 16_384 ? try? JSONDecoder().decode(Problem.self, from: data) : nil
      let quota = problem?.error.reason == "QUOTA_EXCEEDED"
      let raw = Double(header?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "") ?? -1
      let seconds =
        raw >= 0 && raw <= Date.distantFuture.timeIntervalSince(date)
        ? max(1, raw.rounded(.up)) : (quota ? 3600.0 : 60.0)
      let deadline = date.addingTimeInterval(seconds)
      guard deadline > blockedUntil else { return }
      blockedUntil = deadline
      reason = quota ? .quota : .rate
    }
  }
  var retryAfter: Date { limit.blockedUntil }
  var restriction: SpotifyError? { now() < retryAfter ? limit.reason : nil }
  private let limit: RateLimit
  private var generation = UUID()

  init(
    vault: any SpotifyVault = SpotifyKeychain(), now: @escaping () -> Date = Date.init,
    limit: RateLimit = .shared, fetch: Fetch? = nil
  ) {
    self.limit = limit
    self.vault = vault
    self.now = now
    self.fetch = fetch ?? Self.load
  }

  private static func load(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
    let config = URLSessionConfiguration.ephemeral
    config.urlCache = nil
    config.httpCookieStorage = nil
    config.urlCredentialStorage = nil
    config.timeoutIntervalForResource = 15
    let session = URLSession(
      configuration: config, delegate: SpotifyNoRedirect(), delegateQueue: nil)
    defer { session.finishTasksAndInvalidate() }
    let (data, response) = try await session.data(for: request)
    guard let response = response as? HTTPURLResponse else { throw SpotifyError.unavailable }
    return (data, response)
  }

  func connected() throws -> Bool { try vault.load() != nil }
  func libraryAllowed() throws -> Bool { try vault.load()?.library == true }
  func libraryLogin() throws -> SpotifyLogin {
    guard let grant = try vault.load() else { throw SpotifyError.login }
    return try SpotifyLogin(grant.clientID, wantsLibrary: true)
  }

  func close() {
    generation = UUID()
    bearer = nil
    expiry = .distantPast
  }

  func forget() throws {
    close()
    try vault.clear()
  }

  private func send(_ request: URLRequest) async throws -> (Data, Int) {
    let id = generation
    try Task.checkCancellation()
    if let restriction { throw restriction }
    let result: (Data, HTTPURLResponse)
    do { result = try await fetch(request) } catch { throw SpotifyError.offline }
    try Task.checkCancellation()
    guard id == generation else { throw CancellationError() }
    let (data, response) = result
    if response.statusCode == 429 {
      limit.block(at: now(), header: response.value(forHTTPHeaderField: "Retry-After"), data: data)
      throw limit.reason
    }
    guard data.count <= 1_000_000 else { throw SpotifyError.unavailable }
    return (data, response.statusCode)
  }

  func authorize(_ login: SpotifyLogin, callback: URL) async throws {
    let code = try login.code(in: callback)
    try await token(
      client: login.clientID,
      parameters: [
        "grant_type": "authorization_code", "code": code,
        "redirect_uri": SpotifyLogin.redirect, "code_verifier": login.verifier,
      ], wantsLibrary: login.wantsLibrary)
  }

  private func token(
    client: String, parameters: [String: String], previous: SpotifyGrant? = nil,
    wantsLibrary: Bool = false
  )
    async throws
  {
    struct Response: Decodable {
      let accessToken: String
      let tokenType: String
      let expiresIn: Int
      let scope: String?
      let refreshToken: String?
      enum CodingKeys: String, CodingKey {
        case accessToken = "access_token"
        case tokenType = "token_type"
        case expiresIn = "expires_in"
        case scope
        case refreshToken = "refresh_token"
      }
    }
    var fields = parameters
    fields["client_id"] = client
    let safe = CharacterSet(
      charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
    let body = try fields.sorted(by: { $0.key < $1.key }).map { key, value in
      guard let encoded = value.addingPercentEncoding(withAllowedCharacters: safe) else {
        throw SpotifyError.login
      }
      return "\(key)=\(encoded)"
    }.joined(separator: "&")
    var request = URLRequest(url: URL(string: "https://accounts.spotify.com/api/token")!)
    request.httpMethod = "POST"
    request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
    request.httpBody = Data(body.utf8)
    let (data, status) = try await send(request)
    guard status == 200 else {
      if status == 400 || status == 401 { throw SpotifyError.login }
      throw SpotifyError.unavailable
    }
    guard let token = try? JSONDecoder().decode(Response.self, from: data),
      token.tokenType.lowercased() == "bearer", token.expiresIn > 0,
      !token.accessToken.isEmpty, let refresh = token.refreshToken ?? previous?.refreshToken,
      !refresh.isEmpty
    else { throw SpotifyError.login }
    if let scopes = token.scope?.components(separatedBy: " "),
      !Set(SpotifyLogin.scopes).isSubset(of: scopes)
    {
      throw SpotifyError.login
    }
    let library = wantsLibrary || previous?.library == true
    if library, let scope = token.scope,
      !Set(SpotifyLogin.libraryScopes).isSubset(of: scope.components(separatedBy: " "))
    {
      throw SpotifyError.forbidden
    }
    let updated = SpotifyGrant(
      clientID: client, refreshToken: refresh, library: library ? true : nil)
    if updated != previous { try vault.save(updated) }
    bearer = token.accessToken
    expiry = now().addingTimeInterval(TimeInterval(token.expiresIn) - 30)
  }

  private func player(_ request: URLRequest, permitted: () -> Bool = { true }) async throws -> Data?
  {
    if expiry <= now() || bearer == nil {
      guard let grant = try vault.load() else { throw SpotifyError.login }
      try await token(
        client: grant.clientID,
        parameters: [
          "grant_type": "refresh_token", "refresh_token": grant.refreshToken,
        ], previous: grant)
    }
    guard let bearer else { throw SpotifyError.login }
    guard permitted() else { throw CancellationError() }
    var authorized = request
    authorized.setValue("Bearer " + bearer, forHTTPHeaderField: "Authorization")
    let (data, status) = try await send(authorized)
    switch status {
    case 200: return data
    case 204: return nil
    case 401:
      self.bearer = nil
      throw SpotifyError.login
    case 403: throw SpotifyError.forbidden
    case 404: throw SpotifyError.device
    default: throw SpotifyError.unavailable
    }
  }

  func current() async throws -> SpotifyPlayback {
    let request = URLRequest(
      url: URL(string: "https://api.spotify.com/v1/me/player?additional_types=track,episode")!)
    guard let data = try await player(request) else { throw SpotifyError.device }
    guard let state = try? JSONDecoder().decode(SpotifyPlayback.self, from: data)
    else { throw SpotifyError.unavailable }
    guard state.device.isActive else { throw SpotifyError.device }
    return state
  }

  /// Refuse stale controls and always address the shown device explicitly. No command retry.
  func perform(_ command: MusicCommand, shown: SpotifyPlayback, permitted: () -> Bool = { true })
    async throws
  {
    guard shown.allows(command), let deviceID = shown.device.id else {
      throw SpotifyError.restricted
    }
    let fresh = try await current()
    guard fresh == shown else { throw SpotifyError.changed }
    let action: (method: String, path: String) =
      switch command {
      case .play: ("PUT", "play")
      case .pause: ("PUT", "pause")
      case .next: ("POST", "next")
      case .previous: ("POST", "previous")
      }
    var url = URLComponents()
    url.scheme = "https"
    url.host = "api.spotify.com"
    url.path = "/v1/me/player/" + action.path
    url.queryItems = [URLQueryItem(name: "device_id", value: deviceID)]
    guard let endpoint = url.url else { throw SpotifyError.device }
    var request = URLRequest(url: endpoint)
    request.httpMethod = action.method
    _ = try await player(request, permitted: permitted)
  }
}

extension SpotifyPlayback.Device {
  /// Never offer two visually indistinguishable destinations. Also compare
  /// against unavailable devices, even if they are hidden from the picker.
  var displayKey: String {
    let simplified = name.folding(
      options: [.caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
    return simplified.split(whereSeparator: \.isWhitespace).joined(separator: " ")
  }

  var controllable: Bool {
    !isRestricted && !isPrivateSession && id?.isEmpty == false && !displayKey.isEmpty
      && name.rangeOfCharacter(from: .controlCharacters) == nil
  }
}

enum SpotifyCollection: String, Identifiable {
  case devices = "Geräte"
  case playlists = "Playlists"
  case tracks = "Lieblingssongs"
  var id: String { rawValue }
}

struct SpotifySelection: Equatable {
  enum Destination: Equatable {
    case device(SpotifyPlayback.Device)
    case playlist(String)
    case track(String)
  }
  let title: String
  let subtitle: String?
  let destination: Destination

  var link: URL? {
    switch destination {
    case .device: nil
    case .playlist(let id): SpotifyPlayback.spotify.appending(path: "playlist/\(id)")
    case .track(let id): SpotifyPlayback.spotify.appending(path: "track/\(id)")
    }
  }
}

struct SpotifyPage {
  static let size = 20
  let items: [SpotifySelection]
  let hasMore: Bool
}

extension SpotifyClient {
  private func devices() async throws -> [SpotifyPlayback.Device] {
    struct List: Decodable { let devices: [SpotifyPlayback.Device] }
    let endpoint = URL(string: "https://api.spotify.com/v1/me/player/devices")!
    guard let data = try await player(URLRequest(url: endpoint)),
      let list = try? JSONDecoder().decode(List.self, from: data)
    else { throw SpotifyError.unavailable }
    return list.devices
  }

  private func destinations() async throws -> [SpotifyPlayback.Device] {
    let list = try await devices()
    let names = Dictionary(grouping: list, by: \.displayKey)
    let identifiers = Dictionary(grouping: list, by: \.id)
    return list.filter {
      $0.controllable && !$0.isActive && names[$0.displayKey]?.count == 1
        && identifiers[$0.id]?.count == 1
    }
  }

  func page(_ collection: SpotifyCollection, offset: Int) async throws -> SpotifyPage {
    if collection == .devices {
      let list = try await destinations()
      return SpotifyPage(
        items: list.map {
          SpotifySelection(title: $0.name, subtitle: nil, destination: .device($0))
        }, hasMore: false)
    }
    guard try libraryAllowed() else { throw SpotifyError.forbidden }
    struct Item: Decodable {
      let id: String?
      let name: String?
      let artists: [SpotifyPlayback.Item.Artist]?
      let is_local: Bool?
      let is_playable: Bool?
    }
    struct Saved: Decodable { let track: Item? }
    struct Page<T: Decodable>: Decodable {
      let items: [T?]
      let next: String?
    }
    guard (0...100_000).contains(offset) else { throw SpotifyError.unavailable }
    let path = collection == .tracks ? "tracks" : "playlists"
    guard
      let url = URL(
        string: "https://api.spotify.com/v1/me/\(path)?limit=\(SpotifyPage.size)&offset=\(offset)"),
      let data = try await player(URLRequest(url: url))
    else { throw SpotifyError.unavailable }
    let rows: [Item?]
    let more: Bool
    // Do not follow response-supplied URLs with the user's bearer token.
    if collection == .tracks, let page = try? JSONDecoder().decode(Page<Saved>.self, from: data) {
      rows = page.items.map { $0?.track }
      more = page.next != nil
    } else if collection == .playlists,
      let page = try? JSONDecoder().decode(Page<Item>.self, from: data)
    {
      rows = page.items
      more = page.next != nil
    } else {
      throw SpotifyError.unavailable
    }
    let entries: [SpotifySelection] = rows.compactMap { row in
      guard let row, row.is_local != true, row.is_playable != false,
        let id = row.id, !id.isEmpty, id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }),
        let title = row.name, !title.isEmpty
      else { return nil }
      return SpotifySelection(
        title: title, subtitle: row.artists?.map(\.name).joined(separator: ", "),
        destination: collection == .tracks ? .track(id) : .playlist(id))
    }
    return SpotifyPage(items: entries, hasMore: more && offset < 100_000)
  }

  /// Confirmed on the phone only. Never transfer as a side effect of a media key.
  func select(_ item: SpotifySelection, shown: SpotifyPlayback, permitted: () -> Bool) async throws
  {
    guard shown.device.controllable, shown.device.isActive, let id = shown.device.id,
      permitted()
    else { throw SpotifyError.restricted }
    var url = URLComponents(string: "https://api.spotify.com/v1/me/player")!
    let body: Data
    switch item.destination {
    case .device(let device):
      guard let target = device.id, shown.actions?.disallows?["transferring_playback"] != true,
        id != target, device.displayKey != shown.device.displayKey,
        try await destinations().contains(device)
      else { throw SpotifyError.changed }
      // false preserves current playback, so an already playing source can become audible.
      body = try JSONSerialization.data(withJSONObject: ["device_ids": [target], "play": false])
    case .playlist(let key), .track(let key):
      guard try libraryAllowed(), !key.isEmpty,
        key.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }),
        shown.actions?.disallows?["resuming"] != true || shown.isPlaying
      else { throw SpotifyError.restricted }
      url.path += "/play"
      url.queryItems = [URLQueryItem(name: "device_id", value: id)]
      if case .playlist = item.destination {
        body = try JSONEncoder().encode(["context_uri": "spotify:playlist:" + key])
      } else {
        body = try JSONEncoder().encode(["uris": ["spotify:track:" + key]])
      }
    }
    guard let endpoint = url.url, try await current() == shown else { throw SpotifyError.changed }
    var request = URLRequest(url: endpoint)
    request.httpMethod = "PUT"
    request.httpBody = body
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    _ = try await player(request, permitted: permitted)
  }
}
