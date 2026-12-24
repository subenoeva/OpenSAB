import Foundation
import SABProtocol
import SABReceipt
import SABSession
import Testing

@testable import OpenSAB

@MainActor private final class FakeMusicPlayer: MusicPlayerClient {
  var status = MusicAccess.undetermined
  var answer = MusicAccess.allowed
  var onRequest: (() -> Void)?
  var onChange: (@MainActor @Sendable () -> Void)?
  var checks = 0
  var requests = 0
  var starts = 0
  var stops = 0
  var reads = 0
  var commands: [MusicCommand] = []
  var value = MusicSnapshot(
    playback: .paused, song: .init(title: "Probe", artist: "Beispiel"))

  var access: MusicAccess {
    checks += 1
    return status
  }

  func requestAccess() async {
    requests += 1
    onRequest?()
    status = answer
  }

  func begin(onChange: @escaping @MainActor @Sendable () -> Void) {
    starts += 1
    self.onChange = onChange
  }

  func end() {
    stops += 1
    onChange = nil
  }

  func current() -> MusicSnapshot {
    reads += 1
    return value
  }

  func perform(_ command: MusicCommand) {
    commands.append(command)
  }
}

@MainActor struct MusicTests {
  @Test func explicitOptInAndDisablingLeavePlaybackAlone() async {
    let player = FakeMusicPlayer()
    let model = MusicModel(player: player)
    model.refresh()
    model.send(.play, shown: player.value)
    #expect(player.checks == 0)
    #expect(player.reads == 0)
    #expect(player.requests == 0)
    #expect(player.starts == 0)
    await model.enable()
    await model.enable()
    #expect(player.requests == 1)
    #expect(player.starts == 1)
    #expect(model.snapshot == player.value)
    let delayed = player.onChange
    model.disable()
    model.disable()
    let previousReads = player.reads
    delayed?()
    #expect(player.stops == 1)
    #expect(player.reads == previousReads)
    #expect(model.snapshot == nil)
    #expect(model.access == nil)
    #expect(player.commands.isEmpty)
    await model.enable()
    #expect(player.requests == 1)
    #expect(player.starts == 2)
    let freshReads = player.reads
    delayed?()
    #expect(player.reads == freshReads)
  }

  @Test func unavailableAccessNeverInstantiatesPlayer() async {
    for reason: MusicAccess in [.denied, .restricted, .unavailable, .undetermined] {
      let player = FakeMusicPlayer()
      player.status = reason
      player.answer = .denied
      let model = MusicModel(player: player)
      await model.enable()
      #expect(model.access == (reason == .undetermined ? .denied : reason))
      #expect(player.requests == (reason == .undetermined ? 1 : 0))
      #expect(player.starts == 0)
      #expect(player.reads == 0)
      #expect(model.snapshot == nil)
      #expect(player.commands.isEmpty)
    }
  }

  @Test func leavingDuringPermissionPromptIgnoresLateGrant() async {
    let player = FakeMusicPlayer()
    let model = MusicModel(player: player)
    player.onRequest = { [weak model] in model?.disable() }
    await model.enable()
    #expect(player.requests == 1)
    #expect(player.starts == 0)
    #expect(player.reads == 0)
    #expect(model.access == nil)
  }

  @Test func revokedAccessForgetsMetadataBeforeActing() async {
    let player = FakeMusicPlayer()
    let model = MusicModel(player: player)
    await model.enable()
    let earlier = player.reads
    player.status = .denied
    model.send(.play, shown: player.value)
    #expect(model.access == .denied)
    #expect(model.snapshot == nil)
    #expect(player.stops == 1)
    #expect(player.reads == earlier)
    #expect(player.commands.isEmpty)
  }

  @Test func explicitCommandsAwaitActualPlayerChanges() async {
    let player = FakeMusicPlayer()
    let model = MusicModel(player: player)
    await model.enable()
    model.send(.previous, shown: player.value)
    model.send(.next, shown: player.value)
    #expect(player.commands.isEmpty)
    model.send(.play, shown: player.value)
    model.send(.play, shown: player.value)
    #expect(player.commands == [.play])
    #expect(model.snapshot?.playback == .paused)
    player.value = MusicSnapshot(playback: .playing, song: player.value.song)
    player.onChange?()
    #expect(model.pending == nil)
    #expect(model.snapshot?.playback == .playing)
    for command: MusicCommand in [.next, .previous] {
      model.send(command, shown: player.value)
      let title = command == .next ? "Zwei" : "Eins"
      player.value = MusicSnapshot(playback: .playing, song: .init(title: title, artist: nil))
      player.onChange?()
      #expect(model.snapshot?.song?.title == title)
    }
    model.send(.pause, shown: player.value)
    #expect(player.commands == [.play, .next, .previous, .pause])
    player.value = MusicSnapshot(playback: .paused, song: player.value.song)
    player.onChange?()
    #expect(model.snapshot?.playback == .paused)
    #expect(model.pending == nil)
  }

  @Test func missingItemOrInterruptionCannotStartPlayback() async {
    let player = FakeMusicPlayer()
    let model = MusicModel(player: player)
    await model.enable()
    let unknown = MusicSnapshot.Song(title: "  ", artist: "\n")
    #expect(unknown.title == "Unbekannter Titel")
    #expect(unknown.artist == nil)
    for state: MusicSnapshot.Playback in [.paused, .stopped, .interrupted, .seeking] {
      player.value = MusicSnapshot(
        playback: state, song: state == .paused || state == .stopped ? nil : unknown)
      player.onChange?()
      for command: MusicCommand in [.play, .pause, .previous, .next] {
        model.send(command, shown: player.value)
      }
    }
    #expect(player.commands.isEmpty)
    player.value = MusicSnapshot(playback: .playing, song: nil)
    player.onChange?()
    model.send(.pause, shown: player.value)
    #expect(player.commands == [.pause])
  }

  @Test func staleViewAndMissingAcknowledgementDoNotCauseRetries() async throws {
    let player = FakeMusicPlayer()
    let model = MusicModel(player: player)
    await model.enable()
    let old = player.value
    player.value = MusicSnapshot(
      playback: .paused, song: .init(title: "Anderer Titel", artist: nil))
    model.send(.play, shown: old)
    #expect(model.message != nil)
    #expect(player.commands.isEmpty)
    model.send(.play, shown: player.value)
    let id = try #require(model.pending)
    model.checkResponse(id)
    #expect(player.commands == [.play])
    #expect(model.message != nil)
    #expect(model.pending == nil)
    model.send(.play, shown: player.value)
    let retry = try #require(model.pending)
    model.checkResponse(id)
    #expect(model.pending == retry)
    player.value = MusicSnapshot(playback: .playing, song: player.value.song)
    model.checkResponse(retry)
    #expect(model.pending == nil)
    #expect(model.message == nil)
    #expect(player.commands == [.play, .play])
  }
}

@MainActor struct HandlebarTests {
  private func wait(_ condition: () -> Bool) async throws {
    let end = ContinuousClock.now.advanced(by: .seconds(5))
    while !condition(), ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(5)) }
    try #require(condition())
  }

  @Test(arguments: [true, false])
  func onlyConfirmedForegroundDetailCanControlPlayer(hasDevice: Bool) async throws {
    let bike = SimulatedBTU()
    let feed = ClusterFeed()
    let fake = FakeMusicPlayer()
    let apple = MusicModel(player: fake)
    await apple.enable()
    feed.music = apple.snapshot?.clusterLine(spotify: false)
    let display = ClusterDisplay(
      device: hasDevice ? UUID() : nil, feed: feed,
      layout: ClusterLayout(stored: "music,weather,-navigation"))
    let session = Session(simulation: false, projection: display.projection)
    session.begin(bike, profile: bike.profile, vault: bike.vault)
    defer { session.stop() }
    var active = true
    let controls = HandlebarMusic(foreground: { active })
    try await wait { display.page?.stand?.text == "Musik" }
    let menu = try #require(display.page)
    controls.arm(display, player: .apple(apple))
    #expect(!controls.armed)
    bike.input(.select)
    try await wait { display.page?.stand?.musicOpen == true }
    controls.arm(display, player: .apple(apple))
    #expect(controls.armed == hasDevice)
    guard hasDevice else { return }
    controls.handle(.select, on: menu)
    #expect(fake.commands.isEmpty)
    bike.input(.select)
    try await wait { fake.commands == [.play] }
    bike.input(.select)
    #expect(display.page?.stand?.musicOpen == true)
    #expect(fake.commands == [.play])
    active = false
    bike.input(.next)
    try await wait { !controls.armed }
    #expect(fake.commands == [.play])
    active = true
    controls.arm(display, player: .apple(apple))
    #expect(controls.armed)
    bike.input(.back)
    try await wait { !controls.armed && display.page?.stand?.text == "Musik" }
    #expect(fake.commands == [.play])
  }
}
