import Foundation
import Observation

@MainActor @Observable final class SpotifyModel {
  private let client: SpotifyClient
  private(set) var saved = false
  private(set) var library = false
  private(set) var playback: SpotifyPlayback?
  private(set) var error: SpotifyError?
  private(set) var active = false
  private(set) var busy = false
  private var generation = UUID()
  var retryAfter: Date { client.retryAfter }

  init(client: SpotifyClient = SpotifyClient()) { self.client = client }

  func inspect() {
    guard !busy else { return }
    do {
      saved = try client.connected()
      library = try client.libraryAllowed()
      error = client.restriction
    } catch { self.error = .storage }
  }

  /// Explicitly opening the view alone never talks to Spotify or starts playback.
  func connect(_ clientID: String, signIn: (URL) async throws -> URL) async {
    guard !saved else { return }
    await run { id in
      let login = try SpotifyLogin(clientID)
      let callback = try await signIn(login.url)
      guard id == generation else { return }
      try await client.authorize(login, callback: callback)
      guard id == generation else { return }
      saved = true
      return try await read(id)
    }
  }

  func allowLibrary(signIn: (URL) async throws -> URL) async {
    guard saved, !library else { return }
    stop()
    await run { id in
      let login = try client.libraryLogin()
      let callback = try await signIn(login.url)
      guard id == generation else { return }
      try await client.authorize(login, callback: callback)
      guard id == generation else { return }
      library = try client.libraryAllowed()
      try await read(id)
    }
  }

  func page(_ collection: SpotifyCollection, offset: Int) async throws -> SpotifyPage {
    guard active, !busy else { throw SpotifyError.device }
    busy = true
    let id = generation
    defer { if id == generation { busy = false } }
    do {
      let page = try await client.page(collection, offset: offset)
      guard id == generation else { throw CancellationError() }
      return page
    } catch {
      guard id == generation else { throw CancellationError() }
      // Closing the sheet would otherwise restart polling on a stale player.
      if let issue = error as? SpotifyError, [.login, .rate, .quota, .device].contains(issue) {
        playback = nil
        active = false
        self.error = issue
      }
      throw error
    }
  }

  func select(_ item: SpotifySelection, shown: SpotifyPlayback, permitted: () -> Bool) async {
    guard active, playback == shown, permitted() else { return }
    await run { id in
      let expires = ContinuousClock.now.advanced(by: .seconds(10))
      try await client.select(item, shown: shown) {
        permitted() && self.generation == id && ContinuousClock.now < expires
      }
      try await Task.sleep(for: .milliseconds(700))
      guard id == generation else { return }
      try await read(id)
      if case .device(let device) = item.destination, playback?.device.id != device.id {
        throw SpotifyError.changed
      }
    }
  }

  func refresh() async {
    guard saved else { return }
    await run { id in try await read(id) }
  }

  func send(_ command: MusicCommand, shown: SpotifyPlayback, permitted: () -> Bool = { true }) async
  {
    guard active, playback == shown, shown.allows(command), permitted() else { return }
    await run { id in
      do {
        try await client.perform(command, shown: shown) { self.generation == id && permitted() }
      } catch is CancellationError {
        // A revoked/expired handlebar command is not a Spotify outage.
        return
      }
      // An accepted command can take a moment to appear on the device.
      try await Task.sleep(for: .milliseconds(700))
      guard id == generation else { return }
      try await read(id)
    }
  }

  private func read(_ id: UUID) async throws {
    let state = try await client.current()
    guard id == generation else { return }
    playback = state
    active = true
  }

  private func run(_ action: (UUID) async throws -> Void) async {
    guard !busy, !Task.isCancelled else { return }
    busy = true
    let id = generation
    error = nil
    defer { if id == generation { busy = false } }
    do {
      if let restriction = client.restriction { throw restriction }
      try await action(id)
    } catch {
      guard id == generation, !Task.isCancelled else { return }
      playback = nil
      active = false
      self.error = error is CancellationError ? .changed : (error as? SpotifyError) ?? .unavailable
    }
  }

  func stop() {
    generation = UUID()
    client.close()
    active = false
    playback = nil
    error = nil
    busy = false
  }

  func logout() {
    stop()
    do {
      try client.forget()
      saved = false
      library = false
    } catch { self.error = .storage }
  }
}
