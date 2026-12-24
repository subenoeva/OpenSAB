import Foundation
import MediaPlayer

/// Access to the built-in Music app is confined to this adapter. Creating it
/// neither instantiates the system player nor requests media access.
@MainActor final class MusicSystemPlayer: MusicPlayerClient {
  private var player: MPMusicPlayerController?
  private var observers: [NSObjectProtocol] = []

  var access: MusicAccess {
    guard
      let reason = Bundle.main.object(forInfoDictionaryKey: "NSAppleMusicUsageDescription")
        as? String,
      !reason.isEmpty
    else { return .unavailable }
    switch MPMediaLibrary.authorizationStatus() {
    case .authorized: return .allowed
    case .notDetermined: return .undetermined
    case .denied: return .denied
    case .restricted: return .restricted
    @unknown default: return .unavailable
    }
  }

  func requestAccess() async {
    if access == .undetermined { _ = await MPMediaLibrary.requestAuthorization() }
  }

  func begin(onChange: @escaping @MainActor @Sendable () -> Void) {
    let system = MPMusicPlayerController.systemMusicPlayer
    player = system
    let names: [Notification.Name] = [
      .MPMusicPlayerControllerNowPlayingItemDidChange,
      .MPMusicPlayerControllerPlaybackStateDidChange,
    ]
    observers = names.map { name in
      NotificationCenter.default.addObserver(forName: name, object: system, queue: .main) { _ in
        Task { @MainActor in onChange() }
      }
    }
    system.beginGeneratingPlaybackNotifications()
  }

  func end() {
    for token in observers { NotificationCenter.default.removeObserver(token) }
    observers.removeAll()
    player?.endGeneratingPlaybackNotifications()
    player = nil
  }

  func current() -> MusicSnapshot {
    guard let player else { return MusicSnapshot(playback: .stopped, song: nil) }
    let playback: MusicSnapshot.Playback =
      switch player.playbackState {
      case .playing: .playing
      case .paused: .paused
      case .stopped: .stopped
      case .interrupted: .interrupted
      case .seekingForward, .seekingBackward: .seeking
      @unknown default: .interrupted
      }
    let song = player.nowPlayingItem.map {
      MusicSnapshot.Song(title: $0.title, artist: $0.artist)
    }
    return MusicSnapshot(playback: playback, song: song)
  }

  func perform(_ command: MusicCommand) {
    switch command {
    case .play: player?.play()
    case .pause: player?.pause()
    case .previous: player?.skipToPreviousItem()
    case .next: player?.skipToNextItem()
    }
  }
}
