import Foundation
import Observation
import SABProtocol
import SABReceipt
import UIKit

/// Ephemeral permission for one foreground player and one confirmed stand display.
/// The simulation has no device identifier and cannot acquire this permission.
@MainActor @Observable final class HandlebarMusic: StandMusicRemote {
  @MainActor enum Player {
    case apple(MusicModel)
    case spotify(SpotifyModel, String)

    var snapshot: MusicSnapshot? {
      switch self {
      case .apple(let model): return model.snapshot
      case .spotify(let model, let id):
        if model.active, let remote = model.playback, remote.device.id == id,
          remote.device.isActive, remote.device.controllable
        {
          return remote.snapshot
        }
        return nil
      }
    }

    var line: String? {
      switch self {
      case .apple(let model):
        ClusterFeed.line(snapshot?.clusterLine(spotify: false, artist: model.shareArtist))
      case .spotify: ClusterFeed.line(snapshot?.clusterLine(spotify: true))
      }
    }
  }

  private let foreground: () -> Bool
  private let now: () -> ContinuousClock.Instant
  private weak var display: ClusterDisplay?
  private var player: Player?
  private var nextAllowed: ContinuousClock.Instant?
  private var request: Task<Void, Never>?
  private(set) var notice: String?
  var armed: Bool { player != nil }

  init(
    foreground: @escaping () -> Bool = { UIApplication.shared.applicationState == .active },
    now: @escaping () -> ContinuousClock.Instant = { .now }
  ) {
    self.foreground = foreground
    self.now = now
  }

  func canArm(_ display: ClusterDisplay?, player: Player) -> Bool {
    guard let display, display.device != nil, let page = display.page?.stand, page.musicOpen,
      let line = player.line, line == page.text, let value = player.snapshot
    else { return false }
    return value.playback == .playing || value.playback == .paused || value.playback == .stopped
  }

  func arm(_ display: ClusterDisplay?, player: Player) {
    guard let display, foreground(), canArm(display, player: player),
      display.projection.musicRemote == nil
    else { return }
    self.display = display
    self.player = player
    notice = nil
    display.projection.musicRemote = self
  }

  func disarm() {
    if display?.projection.musicRemote === self { display?.projection.musicRemote = nil }
    request?.cancel()
    request = nil
    nextAllowed = nil
    player = nil
    display = nil
    notice = nil
  }

  func handle(_ key: Input, on receipt: PageConfirmation) {
    guard let player, let display, display.page === receipt,
      display.projection.musicRemote === self
    else { return }
    guard foreground(), canArm(display, player: player), let shown = player.snapshot
    else { return disarm() }
    let time = now()
    guard nextAllowed.map({ time >= $0 }) ?? true else { return }
    let command: MusicCommand
    switch key {
    case .previous: command = .previous
    case .next: command = .next
    case .select: command = shown.playback == .playing ? .pause : .play
    default: return
    }
    guard shown.allows(command) else {
      notice = "Titelwechsel nur während der Wiedergabe."
      return
    }
    nextAllowed = time.advanced(by: .milliseconds(850))
    notice = nil
    switch player {
    case .apple(let apple):
      apple.send(command, shown: shown)
    case .spotify(let spotify, _):
      guard let remote = spotify.playback, !spotify.busy, remote.allows(command) else {
        notice = "Spotify ist beschäftigt oder sperrt diesen Befehl."
        return
      }
      let expires = time.advanced(by: .seconds(3))
      request?.cancel()
      request = Task { [weak self, weak display] in
        await spotify.send(command, shown: remote) { [weak self, weak display] in
          guard let self, let display else { return false }
          guard !Task.isCancelled, self.foreground(), display.projection.musicRemote === self,
            display.page === receipt
          else { return false }
          guard self.now() < expires else {
            self.notice = "Zeit abgelaufen. Der Befehl wurde nicht gesendet."
            return false
          }
          return true
        }
      }
    }
  }
}
