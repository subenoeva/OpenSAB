import Foundation
import Observation

enum MusicAccess {
  case undetermined, allowed, denied, restricted, unavailable
}

enum MusicCommand {
  case play, pause, previous, next
}

struct MusicSnapshot: Equatable {
  enum Playback {
    case playing, paused, stopped, interrupted, seeking
  }

  struct Song: Equatable {
    let title: String
    let artist: String?

    init(title: String?, artist: String?) {
      let cleanTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
      let cleanArtist = artist?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
      self.title = cleanTitle.isEmpty ? "Unbekannter Titel" : cleanTitle
      self.artist = cleanArtist.isEmpty ? nil : cleanArtist
    }
  }

  let playback: Playback
  let song: Song?

  /// Only the iPhone can provide a direct link to the current Spotify item.
  func clusterLine(spotify: Bool, artist: Bool = false) -> String? {
    guard let song else { return nil }
    if spotify { return playback == .playing ? "Spotify Wiedergabe" : "Spotify Pause" }
    let prefix = playback == .playing ? "Musik" : "Musik Pause"
    if artist, let name = song.artist { return "\(song.title) - \(name)" }
    return "\(prefix) · \(song.title)"
  }

  func allows(_ command: MusicCommand) -> Bool {
    switch command {
    case .pause:
      playback == .playing
    case .play:
      song != nil && (playback == .paused || playback == .stopped)
    case .previous, .next:
      // Skipping in a paused queue can start playback on some players.
      playback == .playing && song != nil
    }
  }
}

/// Only explicit transport commands are exposed. No queue or audio-session API.
@MainActor protocol MusicPlayerClient: AnyObject {
  var access: MusicAccess { get }
  func requestAccess() async
  func begin(onChange: @escaping @MainActor @Sendable () -> Void)
  func end()
  func current() -> MusicSnapshot
  func perform(_ command: MusicCommand)
}

@MainActor @Observable final class MusicModel {
  var shareArtist = false
  private let player: any MusicPlayerClient
  private var session: UUID?
  private(set) var access: MusicAccess?
  private(set) var snapshot: MusicSnapshot?
  private(set) var pending: UUID?
  private(set) var message: String?

  init(player: any MusicPlayerClient) {
    self.player = player
  }

  func enable() async {
    guard session == nil, !Task.isCancelled else { return }
    let id = UUID()
    session = id
    access = .undetermined
    if player.access == .undetermined { await player.requestAccess() }
    guard session == id else { return }
    guard !Task.isCancelled else { return disable() }
    guard authorized() else { return }
    access = .allowed
    player.begin { [weak self] in
      guard let self, self.session == id else { return }
      self.refresh()
    }
    refresh()
  }

  func disable() {
    session = nil
    if access == .allowed { player.end() }
    access = nil
    snapshot = nil
    pending = nil
    message = nil
  }

  private func authorized() -> Bool {
    let value = player.access
    guard value != .allowed else { return true }
    disable()
    access = value == .undetermined ? .unavailable : value
    return false
  }

  func refresh() {
    guard access == .allowed, authorized() else { return }
    let updated = player.current()
    if updated != snapshot {
      snapshot = updated
      pending = nil
      message = nil
    }
  }

  func send(_ command: MusicCommand, shown: MusicSnapshot) {
    guard pending == nil, shown.allows(command) else { return }
    refresh()
    guard let snapshot else { return }
    // Headphones or another app may have changed playback since rendering.
    guard shown == snapshot else {
      message = "Die Wiedergabe hat sich geändert. Bitte prüfe die Anzeige."
      return
    }
    message = nil
    pending = UUID()
    player.perform(command)
    refresh()
  }

  /// MediaPlayer transport calls return no error or completion. Re-read once,
  /// without retries, if no state change was reported after the tap.
  func checkResponse(_ id: UUID) {
    guard pending == id else { return }
    refresh()
    guard pending == id else { return }
    pending = nil
    message = "Keine Änderung erkennbar. Prüfe die Wiedergabe in der Musik-App."
  }
}
