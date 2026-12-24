import AVFAudio
import Combine
import Foundation
import Observation
import SABSession

// Keep activation and restoration ordered, including a fast stop/restart.
// Other OpenSAB speech uses a separate session.
private enum MeasurementAudio {
  static let queue = DispatchQueue(label: "OpenSAB.MediaDiagnostics.audio", qos: .userInitiated)

  static func acquire() async throws -> @Sendable () -> Void {
    try await withCheckedThrowingContinuation { continuation in
      queue.async {
        let audio = AVAudioSession.sharedInstance()
        let category = audio.category
        let mode = audio.mode
        let options = audio.categoryOptions
        let policy = audio.routeSharingPolicy
        let restore: @Sendable () -> Void = {
          try? audio.setCategory(category, mode: mode, policy: policy, options: options)
        }
        do {
          try audio.setCategory(.ambient, mode: .default)
          try audio.setActive(true)
          continuation.resume(returning: {
            queue.async {
              try? audio.setActive(false)
              restore()
            }
          })
        } catch {
          restore()
          continuation.resume(throwing: error)
        }
      }
    }
  }
}

@MainActor @Observable final class MediaDiagnostics {
  private(set) var starting = false
  private(set) var trace: MediaTrace?
  var running: Bool { trace != nil && trace?.end == nil }
  @ObservationIgnored private weak var session: Session?
  @ObservationIgnored private var tokens = Set<AnyCancellable>()
  @ObservationIgnored private var generation: UUID?
  @ObservationIgnored private var started = 0.0
  @ObservationIgnored private var output: HelmetRoute?
  @ObservationIgnored private var releaseAudio: (() -> Void)?
  private let acquireAudio: @MainActor () async throws -> () -> Void
  private let notifications: NotificationCenter
  private let now: () -> TimeInterval
  private let route: () -> HelmetRoute?
  private let volume: () -> Float

  convenience init() {
    self.init(
      volume: { AVAudioSession.sharedInstance().outputVolume },
      acquireAudio: { try await MeasurementAudio.acquire() })
  }

  init(
    notifications: NotificationCenter = .default,
    now: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
    route: @escaping () -> HelmetRoute? = { HelmetRoute.current() },
    volume: @escaping () -> Float,
    acquireAudio: @escaping @MainActor () async throws -> () -> Void = { {} }
  ) {
    self.notifications = notifications
    self.now = now
    self.route = route
    self.volume = volume
    self.acquireAudio = acquireAudio
  }

  static func ready(_ session: Session) -> Bool {
    session.active && session.verified && !session.report.simulation
  }

  private var ms: Int { Int(((now() - started) * 1000).rounded()) }
  private var level: Int? {
    let v = volume()
    return (0...1).contains(v) ? Int((v * 100).rounded()) : nil
  }

  func start(session: Session? = nil, engine: SessionEngine? = nil) async {
    guard !starting, trace == nil, !Task.isCancelled else { return }
    if let session, !Self.ready(session) || session.onFunctionNotification != nil { return }
    starting = true
    self.session = session
    let id = UUID()
    generation = id
    defer {
      starting = false
      if !running {
        generation = nil
        self.session = nil
      }
    }
    guard let release = try? await acquireAudio() else { return }
    guard generation == id, !Task.isCancelled, let level else {
      release()
      return
    }
    if let session, !Self.ready(session) || session.onFunctionNotification != nil {
      release()
      return
    }
    releaseAudio = release
    output = route()
    started = now()
    trace = MediaTrace(
      source: session == nil ? .phone : .motorcycle,
      engine: session == nil ? nil : engine, output: output?.kind, initialMode: session?.phase,
      volume: level)
    session?.onFunctionNotification = { [weak self] input in
      guard let self, self.generation == id, self.validate() else { return }
      let t = self.ms
      self.trace?.record(input, at: t)
      self.cleanupIfEnded()
    }

    // Read the current value on the main queue. A queued KVO value may already
    // belong to an old route. No playback or volume commands are issued.
    let audio = AVAudioSession.sharedInstance()
    audio.publisher(for: \.outputVolume, options: [.new])
      .receive(on: DispatchQueue.main)
      .sink { [weak self] _ in
        if self?.generation == id { self?.sample() }
      }.store(in: &tokens)
    Timer.publish(every: 0.2, on: .main, in: .common).autoconnect()
      .sink { [weak self] _ in
        if self?.generation == id { self?.sample() }
      }.store(in: &tokens)
    notifications.publisher(for: AVAudioSession.routeChangeNotification)
      .receive(on: DispatchQueue.main)
      .sink { [weak self] _ in
        guard let self, self.generation == id else { return }
        if self.output == nil { self.stop(.route) } else { self.sample() }
      }.store(in: &tokens)
    var interruptions = [
      AVAudioSession.interruptionNotification, AVAudioSession.mediaServicesWereLostNotification,
      AVAudioSession.mediaServicesWereResetNotification,
    ]
    if #available(iOS 27, *) { interruptions.append(AVAudioSession.didBecomeInactiveNotification) }
    for name in interruptions {
      notifications.publisher(for: name).receive(on: DispatchQueue.main)
        .sink { [weak self] _ in
          if self?.generation == id { self?.stop(.interrupted) }
        }.store(in: &tokens)
    }
  }

  private func validate() -> Bool {
    guard running else { return false }
    if ms >= MediaTrace.maxMS {
      stop(.timeout)
      return false
    }
    if trace?.source == .motorcycle, session?.active != true || session?.verified != true {
      stop(.disconnected)
      return false
    }
    let current = route()
    if current?.id != output?.id || current?.kind != output?.kind {
      stop(.route)
      return false
    }
    return true
  }

  func sample() {
    guard validate(), let level, level != trace?.level else { return }
    let t = ms
    trace?.volume(level, at: t)
    cleanupIfEnded()
  }

  func mark(_ marker: MediaTrace.Marker) {
    guard validate() else { return }
    let t = ms
    trace?.mark(marker, at: t)
    cleanupIfEnded()
  }

  func disconnected() {
    if (starting && session != nil) || trace?.source == .motorcycle { stop(.disconnected) }
  }

  func stop(_ reason: MediaTrace.End = .manual) {
    guard running else {
      generation = nil
      return
    }
    let t = ms
    trace?.finish(reason, at: t)
    cleanupIfEnded()
  }

  private func cleanupIfEnded() {
    guard !running else { return }
    generation = nil
    session?.onFunctionNotification = nil
    session = nil
    output = nil
    tokens.removeAll()
    releaseAudio?()
    releaseAudio = nil
  }

  func example() { if !starting && trace == nil { trace = .example } }
  func clear() { if !running { trace = nil } }
}
