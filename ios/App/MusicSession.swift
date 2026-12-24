import SwiftUI

/// Only a deliberately retained, already armed session can outlive MusicView.
/// Nothing stored on disk, no background polling, no cross-device continuation.
@MainActor @Observable final class MusicSession {
  static let shared = MusicSession()
  private let feed: ClusterFeed
  let apple: MusicModel
  let spotify: SpotifyModel
  let handlebar: HandlebarMusic
  var shareTitle = false
  var keep = false
  private(set) var detached = false
  private var device: String?

  init(
    apple: MusicModel = MusicModel(player: MusicSystemPlayer()),
    spotify: SpotifyModel = SpotifyModel(), handlebar: HandlebarMusic = HandlebarMusic(),
    feed: ClusterFeed = .shared
  ) {
    self.feed = feed
    self.apple = apple
    self.spotify = spotify
    self.handlebar = handlebar
  }

  var line: String? {
    guard detached, keep, shareTitle, handlebar.armed else { return nil }
    if let device {
      guard spotify.active, let remote = spotify.playback, remote.device.id == device,
        remote.device.controllable
      else { return nil }
      return remote.snapshot.clusterLine(spotify: true)
    }
    return apple.snapshot?.clusterLine(spotify: false, artist: apple.shareArtist)
  }

  func enter() {
    detached = false
    device = nil
  }

  func leave() {
    guard keep, shareTitle, handlebar.armed, !spotify.busy else { return stop() }
    device = spotify.playback?.device.id
    detached = true
    update()
  }

  func update() {
    guard detached else { return }
    guard let line else { return stop() }
    feed.music = line
  }

  func stop() {
    detached = false
    keep = false
    device = nil
    shareTitle = false
    handlebar.disarm()
    spotify.stop()
    apple.disable()
    apple.shareArtist = false
    feed.music = nil
  }
}

struct MusicSessionObserver: ViewModifier {
  @Environment(\.scenePhase) private var phase
  private let session = MusicSession.shared

  func body(content: Content) -> some View {
    content
      .onChange(of: session.line) { session.update() }
      .onChange(of: session.detached) { session.update() }
      .onChange(of: phase) {
        if phase != .active, session.detached { session.stop() }
      }
      .task(id: session.detached && session.spotify.active && phase == .active) {
        while session.detached && session.spotify.active && phase == .active {
          do { try await Task.sleep(for: .seconds(20)) } catch { return }
          guard session.detached, phase == .active else { return }
          await session.spotify.refresh()
        }
      }
      .task(id: session.detached ? session.apple.pending : nil) {
        guard session.detached, let id = session.apple.pending else { return }
        do { try await Task.sleep(for: .seconds(3)) } catch { return }
        if session.detached { session.apple.checkResponse(id) }
      }
  }
}
