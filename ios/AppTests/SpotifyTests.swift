import Foundation
import SABProtocol
import SABReceipt
import SABSession
import Testing

@testable import OpenSAB

/// All data and responses in this suite are synthetic. No external sign-in or playback. Keychain tests use an isolated account.
@MainActor private final class SpotifyFixture: SpotifyVault {
  static let id = String(repeating: "a", count: 32)
  static let token =
    #"{"access_token":"sample","token_type":"Bearer","expires_in":120,"refresh_token":"new"}"#
  static let track = """
    {
      "device":{"name":"Lautsprecher","id":"speaker","is_active":true,"is_private_session":false,"is_restricted":false},
      "is_playing":true,
      "item":{"type":"track","id":"abc","name":"Probe","artists":[{"name":"Alice"},{"name":"Bob"}]},
      "actions":{"disallows":{"pausing":false}}
    }
    """
  var grant: SpotifyGrant? = SpotifyGrant(clientID: id, refreshToken: "fake+/=")
  var requests: [URLRequest] = []
  var replies: [(Int, String)] = []
  var now = Date()
  var locked = false
  var onRequest: (() -> Void)?

  func load() throws -> SpotifyGrant? {
    guard !locked else { throw SpotifyError.storage }
    return grant
  }

  func save(_ grant: SpotifyGrant) throws {
    guard !locked else { throw SpotifyError.storage }
    self.grant = grant
  }

  func clear() throws {
    guard !locked else { throw SpotifyError.storage }
    grant = nil
  }

  let limit = SpotifyClient.RateLimit()
  func client() -> SpotifyClient {
    SpotifyClient(
      vault: self, now: { self.now }, limit: limit,
      fetch: { request in
        self.requests.append(request)
        self.onRequest?()
        guard !self.replies.isEmpty else { throw URLError(.notConnectedToInternet) }
        let (status, json) = self.replies.removeFirst()
        let url = try #require(request.url)
        let response = try #require(
          HTTPURLResponse(
            url: url, statusCode: status, httpVersion: nil,
            headerFields: ["Retry-After": "30"]))
        return (Data(json.utf8), response)
      })
  }

  func playback(_ json: String = track) throws -> SpotifyPlayback {
    try JSONDecoder().decode(SpotifyPlayback.self, from: Data(json.utf8))
  }
}

@MainActor struct SpotifyTests {
  @Test func registeredCallbackAndIsolatedKeychain() throws {
    let entries = try #require(
      Bundle.main.object(forInfoDictionaryKey: "CFBundleURLTypes") as? [[String: Any]])
    #expect(
      entries.contains {
        ($0["CFBundleURLSchemes"] as? [String])?.contains(SpotifyLogin.scheme) == true
      })
    let key = UUID()
    let vault = SpotifyKeychain(testID: key)
    defer { try? vault.clear() }
    #expect(try vault.load() == nil)
    try vault.save(SpotifyGrant(clientID: Fixture.id, refreshToken: "test-1"))
    #expect(try SpotifyKeychain(testID: key).load()?.refreshToken == "test-1")
    try vault.save(SpotifyGrant(clientID: Fixture.id, refreshToken: "test-2"))
    #expect(try vault.load()?.refreshToken == "test-2")
    try vault.clear()
    #expect(try vault.load() == nil)
  }

  @Test func cockpitKeepsSpotifyMetadataNextToLinkOnPhone() {
    let song = MusicSnapshot.Song(title: "Privattitel", artist: "Interpret")
    let playing = MusicSnapshot(playback: .playing, song: song)
    let paused = MusicSnapshot(playback: .paused, song: song)
    #expect(playing.clusterLine(spotify: true) == "Spotify Wiedergabe")
    #expect(paused.clusterLine(spotify: true) == "Spotify Pause")
    #expect(playing.clusterLine(spotify: false) == "Musik · Privattitel")
    #expect(MusicSnapshot(playback: .playing, song: nil).clusterLine(spotify: true) == nil)
  }

  private typealias Fixture = SpotifyFixture

  @Test func loginUsesPKCEAndExactCallback() throws {
    #expect(throws: SpotifyError.client) { try SpotifyLogin("wrong") }
    let login = try SpotifyLogin(Fixture.id)
    #expect(login.verifier.count == 43)
    #expect(login.state != login.verifier)
    #expect(
      SpotifyLogin.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        == "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
    let url = try login.url
    #expect(url.host == "accounts.spotify.com")
    #expect(!url.absoluteString.contains(login.verifier))
    #expect(url.absoluteString.contains("code_challenge_method=S256"))
    #expect(url.absoluteString.contains(SpotifyLogin.challenge(login.verifier)))
    let bundleID = try #require(Bundle.main.bundleIdentifier).lowercased()
    #expect(SpotifyLogin.redirect == "\(bundleID).spotify://callback")
    let callback = SpotifyLogin.redirect + "?state=" + login.state
    #expect(try login.code(in: URL(string: callback + "&code=abc")!) == "abc")
    #expect(throws: SpotifyError.cancelled) {
      try login.code(in: URL(string: callback + "&error=access_denied")!)
    }
    for invalid in [
      callback, callback + "&state=other&code=a", callback + "&code=a&code=b",
      callback.replacingOccurrences(of: "callback", with: "elsewhere") + "&code=a",
      callback.replacingOccurrences(of: login.state, with: "wrong") + "&code=a",
    ] {
      #expect(throws: SpotifyError.self) { try login.code(in: URL(string: invalid)!) }
    }
  }

  @Test func normalizeRootAndEmptyFragmentWithoutLosingStateProtection() throws {
    let login = try SpotifyLogin(Fixture.id)
    let base = SpotifyLogin.redirect
    let query = "?code=abc%2B1&state=" + login.state
    for root in [base, base + "/", base.uppercased()] {
      for end in ["", "#"] {
        #expect(try login.code(in: URL(string: root + query + end)!) == "abc+1")
      }
    }
    let failures: [(String, SpotifyError)] = [
      (base + "/another" + query, .callback),
      (base + "/%2F" + query, .callback),
      (base + ":443" + query, .callback),
      (base.replacingOccurrences(of: "//", with: "//other@") + query, .callback),
      (base + query + "#code=bad", .unexpectedFragment),
      (base + "?code=abc", .missingState),
      (base + query + "&state=" + login.state, .differentState),
      (base + "/?state=other&code=abc#", .differentState),
      (base + query + "&code=another", .missingCode),
      (base + query + "&error=invalid_scope", .refused),
    ]
    for (url, failure) in failures {
      #expect(throws: failure) { try login.code(in: URL(string: url)!) }
    }
  }

  @Test func explicitLoginOnlyReadsPlayerAndLogoutRemovesGrant() async throws {
    let f = Fixture()
    f.grant = nil
    f.replies = [(200, Fixture.token), (200, Fixture.track)]
    let model = SpotifyModel(client: f.client())
    model.inspect()
    #expect(!model.saved)
    #expect(f.requests.isEmpty)
    await model.connect(Fixture.id) { url in
      let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
      let state = try #require(items?.first(where: { $0.name == "state" })?.value)
      return try #require(URL(string: SpotifyLogin.redirect + "?code=A%2BB%26&state=" + state))
    }
    #expect(model.active && model.saved)
    #expect(model.playback?.snapshot.song?.artist == "Alice, Bob")
    #expect(model.playback?.url.absoluteString == "https://open.spotify.com/track/abc")
    #expect(f.grant?.refreshToken == "new")
    #expect(f.requests.map(\.httpMethod) == ["POST", "GET"])
    let body = String(decoding: try #require(f.requests.first?.httpBody), as: UTF8.self)
    #expect(body.contains("code=A%2BB%26"))
    #expect(body.contains("code_verifier="))
    #expect(!body.contains("client_secret"))
    #expect(f.requests.last?.value(forHTTPHeaderField: "Authorization") == "Bearer sample")
    model.stop()
    #expect(model.saved && model.playback == nil)
    model.logout()
    #expect(!model.saved && f.grant == nil)
    await model.refresh()
    #expect(f.requests.count == 2)
  }

  @Test func closeDuringAuthorizationCannotResurrectLogin() async {
    let f = Fixture()
    f.grant = nil
    let model = SpotifyModel(client: f.client())
    await model.connect(Fixture.id) { url in
      model.stop()
      return url
    }
    #expect(!model.active && !model.busy && model.error == nil)
    #expect(f.grant == nil && f.requests.isEmpty)
  }

  @Test func tokenRotationAndEarlyExpiry() async throws {
    let f = Fixture()
    let client = f.client()
    let unchanged = #"{"access_token":"two","token_type":"Bearer","expires_in":180}"#
    f.replies = [
      (200, Fixture.token), (200, Fixture.track), (200, Fixture.track), (200, unchanged),
      (200, Fixture.track),
    ]
    _ = try await client.current()
    _ = try await client.current()
    f.now.addTimeInterval(95)
    _ = try await client.current()
    #expect(f.requests.map(\.httpMethod) == ["POST", "GET", "GET", "POST", "GET"])
    let forms = f.requests.compactMap(\.httpBody).map { String(decoding: $0, as: UTF8.self) }
    #expect(forms.first?.contains("refresh_token=fake%2B%2F%3D") == true)
    #expect(forms.last?.contains("refresh_token=new") == true)
    #expect(f.requests.last?.value(forHTTPHeaderField: "Authorization") == "Bearer two")
    #expect(f.grant?.refreshToken == "new")
  }

  @Test func controlsRevalidateAndUseOnlyTheDisplayedDevice() async throws {
    let commands: [(MusicCommand, String, String)] = [
      (.play, "PUT", "play"), (.pause, "PUT", "pause"), (.previous, "POST", "previous"),
      (.next, "POST", "next"),
    ]
    for (command, verb, path) in commands {
      let f = Fixture()
      let track =
        command == .play
        ? Fixture.track.replacingOccurrences(
          of: #""is_playing":true"#, with: #""is_playing":false"#) : Fixture.track
      f.replies = [(200, Fixture.token), (200, track), (204, "")]
      try await f.client().perform(command, shown: f.playback(track))
      #expect(f.requests.map(\.httpMethod) == ["POST", "GET", verb])
      #expect(
        f.requests.last?.url?.absoluteString
          == "https://api.spotify.com/v1/me/player/\(path)?device_id=speaker")
      #expect(f.requests.last?.httpBody == nil)
    }
  }

  @Test func externalChangesBlockCommand() async throws {
    let f = Fixture()
    f.replies = [
      (200, Fixture.token), (200, Fixture.track.replacingOccurrences(of: "speaker", with: "phone")),
    ]
    do {
      try await f.client().perform(.pause, shown: f.playback())
      Issue.record("Unexpected command")
    } catch { #expect(error as? SpotifyError == .changed) }
    #expect(f.requests.map(\.httpMethod) == ["POST", "GET"])
  }

  @Test func restrictionsAndPrivateSession() throws {
    let f = Fixture()
    let privateState = try f.playback(
      Fixture.track.replacingOccurrences(
        of: "is_private_session\":false", with: "is_private_session\":true"))
    #expect(privateState.snapshot.song == nil)
    #expect(privateState.url == SpotifyPlayback.spotify)
    #expect(!privateState.allows(.pause))
    let restricted = try f.playback(
      Fixture.track.replacingOccurrences(of: "pausing\":false", with: "pausing\":true"))
    #expect(!restricted.allows(.pause))
    #expect(restricted.allows(.next))
    let missingID = try f.playback(
      Fixture.track.replacingOccurrences(of: "\"speaker\"", with: "null"))
    #expect(!missingID.allows(.next))
  }

  @Test func rateLimitAndErrorsStopPollingAndClearTitles() async {
    let cases: [(Int, SpotifyError)] = [
      (204, .device), (401, .login), (403, .forbidden), (404, .device), (429, .rate),
      (500, .unavailable), (200, .unavailable),
    ]
    for (status, expected) in cases {
      let f = Fixture()
      f.replies = [(200, Fixture.token), (200, Fixture.track), (status, "")]
      let model = SpotifyModel(client: f.client())
      model.inspect()
      #expect(f.requests.isEmpty && model.saved)
      await model.refresh()
      #expect(model.active && model.playback != nil)
      await model.refresh()
      #expect(model.error == expected)
      #expect(!model.active && model.playback == nil)
      if expected == .rate {
        await model.refresh()
        let reopened = SpotifyModel(client: f.client())
        reopened.inspect()
        await reopened.refresh()
        #expect(reopened.error == .rate)
        #expect(f.requests.count == 3)
        f.now.addTimeInterval(31)
        f.replies = [(200, Fixture.track)]
        await model.refresh()
        #expect(model.active)
      }
    }
  }

  @Test func lockedKeychainAndLateResponseDoNotLeakState() async {
    let f = Fixture()
    let model = SpotifyModel(client: f.client())
    f.locked = true
    model.inspect()
    #expect(model.error == .storage && f.requests.isEmpty)
    f.locked = false
    model.inspect()
    f.replies = [(200, Fixture.token)]
    f.onRequest = { [weak model] in model?.logout() }
    await model.refresh()
    #expect(model.playback == nil && !model.saved && f.grant == nil)
    #expect(f.requests.count == 1)
  }
}

extension SpotifyTests {
  @Test func revokedHandlebarPermissionBlocksMutationAfterStatusRead() async throws {
    let fixture = SpotifyFixture()
    fixture.replies = [(200, SpotifyFixture.token), (200, SpotifyFixture.track)]
    let client = fixture.client()
    let shown = try fixture.playback()
    await #expect(throws: CancellationError.self) {
      try await client.perform(.pause, shown: shown, permitted: { false })
    }
    #expect(fixture.requests.map(\.httpMethod) == ["POST", "GET"])
  }
}

extension SpotifyTests {
  @Test(arguments: [true, false])
  func standButtonTargetsOnlyCurrentDeviceBeforeDeadline(expires: Bool) async throws {
    let fixture = SpotifyFixture()
    fixture.replies = [
      (200, SpotifyFixture.token), (200, SpotifyFixture.track), (200, SpotifyFixture.track),
      (204, ""), (200, SpotifyFixture.track),
    ]
    let spotify = SpotifyModel(client: fixture.client())
    spotify.inspect()
    await spotify.refresh()
    let shown = try #require(spotify.playback)
    let feed = ClusterFeed()
    feed.music = shown.snapshot.clusterLine(spotify: true)
    let bike = SimulatedBTU()
    let display = ClusterDisplay(
      device: UUID(), feed: feed, layout: ClusterLayout(stored: "music,weather,-navigation"))
    let session = Session(simulation: false, projection: display.projection)
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    let deadline = ContinuousClock.now.advanced(by: .seconds(6))
    while display.page == nil, ContinuousClock.now < deadline {
      try await Task.sleep(for: .milliseconds(5))
    }
    try #require(display.page?.stand?.text == "Musik")
    bike.input(.select)
    while display.page?.stand?.musicOpen != true, ContinuousClock.now < deadline {
      try await Task.sleep(for: .milliseconds(5))
    }
    var now = ContinuousClock.now
    let controls = HandlebarMusic(foreground: { true }, now: { now })
    controls.arm(display, player: .spotify(spotify, "another-device"))
    #expect(!controls.armed)
    controls.arm(display, player: .spotify(spotify, "speaker"))
    try #require(controls.armed)
    fixture.onRequest = { if expires { now = now.advanced(by: .seconds(4)) } }
    bike.input(.next)
    while fixture.requests.count < 3 || spotify.busy, ContinuousClock.now < deadline {
      try await Task.sleep(for: .milliseconds(5))
    }
    #expect(!spotify.busy && spotify.active && spotify.error == nil)
    if expires {
      #expect(fixture.requests.map(\.httpMethod) == ["POST", "GET", "GET"])
      #expect(controls.notice?.contains("abgelaufen") == true)
    } else {
      #expect(fixture.requests.map(\.httpMethod) == ["POST", "GET", "GET", "POST", "GET"])
      #expect(
        fixture.requests.dropFirst(3).first?.url?.absoluteString.hasSuffix(
          "/next?device_id=speaker") == true)
    }
    let keep = MusicSession(spotify: spotify, handlebar: controls, feed: feed)
    keep.shareTitle = true
    keep.keep = true
    keep.leave()
    #expect(keep.detached && keep.line == "Spotify Wiedergabe")
    session.stop()
    keep.update()
    #expect(!controls.armed)
    #expect(!keep.detached && !keep.keep && !spotify.active && feed.music == nil)
  }
}

extension SpotifyTests {
  private static let devices = """
    {"devices":[
      {"name":"Lautsprecher","id":"speaker","is_active":true,"is_private_session":false,"is_restricted":false},
      {"name":"Helm","id":"helmet","is_active":false,"is_private_session":false,"is_restricted":false},
      {"name":"Privat","id":"private","is_active":false,"is_private_session":true,"is_restricted":false},
      {"name":"Ohne ID","id":null,"is_active":false,"is_private_session":false,"is_restricted":false},
      {"name":"Gesperrt","id":"locked","is_active":false,"is_private_session":false,"is_restricted":true},
      {"name":"Radio","id":"dup1","is_active":false,"is_private_session":false,"is_restricted":false},
      {"name":"Radio","id":"dup2","is_active":false,"is_private_session":false,"is_restricted":false}
    ]}
    """

  @Test func transferUsesOnlyConfirmedDeviceAndPreservesCurrentPlayback() async throws {
    let f = SpotifyFixture()
    let client = f.client()
    f.replies = [
      (200, Fixture.token), (200, Self.devices), (200, Self.devices),
      (200, Fixture.track), (204, ""),
    ]
    let page = try await client.page(.devices, offset: 0)
    #expect(page.items.map(\.title) == ["Helm"])
    #expect(f.requests.map(\.httpMethod) == ["POST", "GET"])
    let item = try #require(page.items.first)
    try await client.select(item, shown: f.playback(), permitted: { true })
    #expect(f.requests.map(\.httpMethod) == ["POST", "GET", "GET", "GET", "PUT"])
    let transfer = try #require(f.requests.last)
    #expect(transfer.url?.absoluteString == "https://api.spotify.com/v1/me/player")
    let data = try #require(transfer.httpBody)
    let object = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
    #expect(object["device_ids"] as? [String] == ["helmet"])
    #expect(object["play"] as? Bool == false)
  }

  @Test func deviceRenameAfterDialogBlocksTransfer() async throws {
    let f = SpotifyFixture()
    let client = f.client()
    f.replies = [
      (200, Fixture.token), (200, Self.devices),
      (200, Self.devices.replacingOccurrences(of: "Helm", with: "Anderer Name")),
    ]
    let page = try await client.page(.devices, offset: 0)
    let item = try #require(page.items.first)
    await #expect(throws: SpotifyError.changed) {
      try await client.select(item, shown: f.playback(), permitted: { true })
    }
    #expect(f.requests.allSatisfy { $0.httpMethod != "PUT" })
  }

  @Test func optionalReadingScopesLeaveExistingLoginUsable() async throws {
    let f = SpotifyFixture()
    let client = f.client()
    let old = try JSONDecoder().decode(
      SpotifyGrant.self, from: Data(#"{"refreshToken":"legacy","clientID":"app"}"#.utf8))
    #expect(old.library == nil)
    await #expect(throws: SpotifyError.forbidden) {
      _ = try await client.page(.tracks, offset: 0)
    }
    #expect(f.requests.isEmpty)
    let base = try SpotifyLogin(Fixture.id)
    #expect(try !base.url.absoluteString.contains("user-library-read"))
    let model = SpotifyModel(client: client)
    model.inspect()
    f.replies = [(200, Fixture.token), (200, Fixture.track)]
    await model.allowLibrary { url in
      #expect(url.absoluteString.contains("user-library-read"))
      #expect(url.absoluteString.contains("playlist-read-private"))
      let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
      let state = try #require(items?.first(where: { $0.name == "state" })?.value)
      return try #require(URL(string: SpotifyLogin.redirect + "?code=abc&state=" + state))
    }
    #expect(model.library && f.grant?.library == true)
    #expect(model.active)
    model.logout()
    #expect(!model.library && f.grant == nil)
  }

  @Test(arguments: [SpotifyCollection.tracks, .playlists])
  func libraryLinksAndPlaybackStayOnTrustedHosts(kind: SpotifyCollection) async throws {
    let f = SpotifyFixture()
    f.grant?.library = true
    let client = f.client()
    let tracks =
      #"{"items":[null,{"track":null},{"track":{"name":"Übung","id":"abc","artists":[{"name":"Probe"}]}},{"track":{"name":"Lokal","is_local":true,"id":"local"}},{"track":{"name":"Niemals","id":"../x"}}],"next":"https://example.org"}"#
    let playlists =
      #"{"items":[{"name":"Übung","id":"abc"},null,{"name":"Alt","id":null}],"next":"https://example.org"}"#
    f.replies = [
      (200, Fixture.token), (200, kind == .tracks ? tracks : playlists), (200, Fixture.track),
      (204, ""),
    ]
    let page = try await client.page(kind, offset: 20)
    #expect(page.items.map(\.title) == ["Übung"] && page.hasMore)
    let item = try #require(page.items.first)
    let type = kind == .tracks ? "track" : "playlist"
    #expect(item.link?.absoluteString == "https://open.spotify.com/\(type)/abc")
    #expect(
      f.requests.last?.url?.absoluteString
        == "https://api.spotify.com/v1/me/\(type)s?limit=20&offset=20")
    try await client.select(item, shown: f.playback(), permitted: { true })
    #expect(
      f.requests.last?.url?.absoluteString
        == "https://api.spotify.com/v1/me/player/play?device_id=speaker")
    let body = try #require(f.requests.last?.httpBody)
    let json = try #require(try JSONSerialization.jsonObject(with: body) as? [String: Any])
    if kind == .tracks {
      #expect(json["uris"] as? [String] == ["spotify:track:abc"])
    } else {
      #expect(json["context_uri"] as? String == "spotify:playlist:abc")
    }
  }

  @Test func titleAndArtistRemainOptInAndDoNotExposeSpotifyMetadata() {
    let item = MusicSnapshot(playback: .playing, song: .init(title: "Probe", artist: "Duo"))
    #expect(item.clusterLine(spotify: false) == "Musik · Probe")
    #expect(item.clusterLine(spotify: false, artist: true) == "Probe - Duo")
    #expect(item.clusterLine(spotify: true, artist: true) == "Spotify Wiedergabe")
  }
}

extension SpotifyTests {
  @Test func quotaDuringDevicePickerStopsPollingUntilManualRefresh() async throws {
    let fixture = Fixture()
    let model = SpotifyModel(client: fixture.client())
    let quota = #"{"error":{"reason":"QUOTA_EXCEEDED","status":429}}"#
    fixture.replies = [
      (200, Fixture.token), (200, Fixture.track), (429, quota), (200, Fixture.track),
    ]
    model.inspect()
    await model.refresh()
    await #expect(throws: SpotifyError.quota) {
      _ = try await model.page(.devices, offset: 0)
    }
    #expect(model.error == .quota && !model.busy && !model.active && model.playback == nil)
    #expect(model.retryAfter == fixture.now.addingTimeInterval(30))
    let reopened = SpotifyModel(client: fixture.client())
    reopened.inspect()
    #expect(reopened.error == .quota)
    await reopened.allowLibrary { url in
      Issue.record("Authorization should wait for the cooldown")
      return url
    }
    fixture.now.addTimeInterval(29)
    await model.refresh()
    #expect(fixture.requests.count == 3 && !model.active)
    fixture.now.addTimeInterval(1)
    await model.refresh()
    #expect(model.active && model.error == nil && fixture.requests.count == 4)
    #expect(fixture.requests.map(\.httpMethod) == ["POST", "GET", "GET", "GET"])
  }

  @Test func malformedRetryHeadersStayFiniteAndShorterBlocksNeverWin() {
    let fixture = Fixture()
    let start = fixture.now
    for header in ["nan", "inf", "1e90", "-42", ""] {
      let guardrail = SpotifyClient.RateLimit()
      guardrail.block(at: start, header: header, data: Data())
      #expect(guardrail.blockedUntil == start.addingTimeInterval(60))
    }
    let quota = Data(#"{"error":{"reason":"QUOTA_EXCEEDED"}}"#.utf8)
    fixture.limit.block(at: start, header: " 0.1 ", data: Data())
    #expect(fixture.limit.blockedUntil == start.addingTimeInterval(1))
    fixture.limit.block(at: start, header: nil, data: quota)
    fixture.limit.block(at: start, header: "12", data: Data())
    #expect(fixture.limit.blockedUntil == start.addingTimeInterval(3600))
    #expect(fixture.limit.reason == .quota)
  }

  @Test func visuallyAmbiguousDevicesAreExcludedAndRecheckedBeforeTransfer() async throws {
    let fixture = Fixture()
    let client = fixture.client()
    let conflict = Self.devices.replacingOccurrences(of: "Privat", with: "  ｈＥＬｍ ")
    let blank = Self.devices.replacingOccurrences(of: "Helm", with: "   ")
    let duplicate = Self.devices.replacingOccurrences(of: "private\"", with: "helmet\"")
    fixture.replies = [
      (200, Fixture.token), (200, conflict), (200, blank), (200, duplicate),
      (200, Self.devices), (200, conflict),
    ]
    for _ in 0..<3 {
      let page = try await client.page(.devices, offset: 0)
      #expect(page.items.isEmpty)
    }
    let page = try await client.page(.devices, offset: 0)
    let target = try #require(page.items.first)
    await #expect(throws: SpotifyError.changed) {
      try await client.select(target, shown: fixture.playback(), permitted: { true })
    }
    #expect(fixture.requests.allSatisfy { $0.httpMethod != "PUT" })
  }

  @Test func transientPageFailureCanBeRetriedWithoutSwitchingPlayers() async throws {
    let fixture = Fixture()
    let model = SpotifyModel(client: fixture.client())
    fixture.replies = [(200, Fixture.token), (200, Fixture.track), (503, ""), (200, Self.devices)]
    model.inspect()
    await model.refresh()
    let player = model.playback
    await #expect(throws: SpotifyError.unavailable) {
      _ = try await model.page(.devices, offset: 0)
    }
    #expect(model.active && !model.busy && player == model.playback)
    let page = try await model.page(.devices, offset: 0)
    #expect(page.items.map(\.title) == ["Helm"] && model.playback == player)
    #expect(fixture.requests.map(\.httpMethod) == ["POST", "GET", "GET", "GET"])
  }
}

extension SpotifyTests {
  @Test func invalidatedDeviceCannotKeepHandlebarAccess() async throws {
    let fixture = SpotifyFixture()
    let renamed = SpotifyFixture.track.replacingOccurrences(of: "Lautsprecher", with: "   ")
    fixture.replies = [(200, SpotifyFixture.token), (200, SpotifyFixture.track), (200, renamed)]
    let model = SpotifyModel(client: fixture.client())
    model.inspect()
    let player = HandlebarMusic.Player.spotify(model, "speaker")
    await model.refresh()
    #expect(player.snapshot != nil)
    await model.refresh()
    #expect(player.snapshot == nil)
    #expect(fixture.requests.map(\.httpMethod) == ["POST", "GET", "GET"])
  }
}
