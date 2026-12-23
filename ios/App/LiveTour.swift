import ActivityKit
import SwiftUI

extension TourAttributes.ContentState {
  @MainActor static func snapshot(_ model: GPXGuidance) -> Self? {
    guard let state = model.state else { return nil }
    let left = max(0, model.route.length - state.match.meters)
    let phase: Phase
    let distance: String
    if model.paused {
      phase = .paused
      distance = ""
    } else if model.position == nil {
      phase = .noGPS
      distance = ""
    } else if let target = model.target {
      phase = model.joining ? .approach : .rejoin
      distance = GPXModel.distance(target.distance)
    } else if state.phase == .arrived {
      phase = .arrived
      distance = ""
    } else {
      phase = .tracking
      distance = GPXModel.distance(left)
    }
    let start = model.start?.meters ?? 0
    let span = model.route.length - start
    let progress = phase == .arrived ? 1 : span > 0 ? min(1, max(0, 1 - left / span)) : 0
    let estimate = phase == .tracking ? model.estimate : nil
    return Self(phase: phase, distance: distance, progress: progress, example: !model.live,
      nextHalt: estimate?.ahead.map(GPXModel.distance),
      remainingMinutes: estimate?.remaining.map { Int(ceil($0 / 60)) })
  }

  @MainActor func wrist(_ model: GPXGuidance, at date: Date) -> WristSnapshot {
    let mode: WristSnapshot.Mode = switch phase {
    case .tracking: .route
    case .approach: .entry
    case .rejoin: .rejoin
    case .paused: .paused
    case .noGPS: .waiting
    case .arrived: .end
    }
    let distance = phase == .tracking
      ? model.state.map { max(0, model.route.length - $0.match.meters) }
      : (phase == .approach || phase == .rejoin ? model.target?.distance : nil)
    return WristSnapshot(mode: mode, updated: date, example: example,
      meters: distance.map { Int($0.rounded()) },
      halt: phase == .tracking ? model.estimate?.ahead.map { Int($0.rounded()) } : nil,
      minutes: remainingMinutes, progress: phase == .tracking ? progress : nil)
  }
}

@MainActor @Observable final class LiveTour {
  typealias Snapshot = TourAttributes.ContentState
  private var activity: Activity<TourAttributes>?
  private var previous: Snapshot?
  private var lastUpdate = Date.distantPast
  private(set) var error: String?
  @ObservationIgnored private var updateTask: Task<Void, Never>?
  @ObservationIgnored private var lifecycle: Task<Void, Never>?
  var shareWithCluster = false
  var shareWithWatch = false
  private let wristID = UUID()
  var enabled: Bool { activity != nil }

  static func clearOrphans() {
    for old in Activity<TourAttributes>.activities {
      end(old.id)
    }
  }

  // Activity itself is not Sendable. Only pass the identifier between executors.
  private static func end(_ id: String) {
    Task { await finish(id) }
  }

  private nonisolated static func finish(_ id: String) async {
    let old = Activity<TourAttributes>.activities.first { $0.id == id }
    await old?.end(nil, dismissalPolicy: .immediate)
  }

  private nonisolated static func send(_ value: ActivityContent<Snapshot>, to id: String) async {
    let current = Activity<TourAttributes>.activities.first { $0.id == id }
    await current?.update(value)
  }

  private func content(_ state: Snapshot) -> ActivityContent<Snapshot> {
    ActivityContent(state: state, staleDate: .now.addingTimeInterval(state.example ? 600 : 90))
  }

  func enable(_ model: GPXGuidance) {
    guard !enabled, let state = Snapshot.snapshot(model) else { return }
    guard ActivityAuthorizationInfo().areActivitiesEnabled else {
      error = "Live-Aktivitäten sind auf diesem iPhone deaktiviert."
      return
    }
    do {
      let active = try Activity.request(attributes: TourAttributes(), content: content(state))
      activity = active
      error = nil
      previous = state
      lastUpdate = .now
      lifecycle = Task { [weak self] in
        for await status in active.activityStateUpdates {
          guard !Task.isCancelled, self?.activity?.id == active.id else { return }
          if status == .dismissed || status == .ended {
            self?.disable()
            return
          }
        }
      }
    } catch { self.error = "Live-Aktivität nicht verfügbar. Öffne OpenSAB und versuche es erneut." }
  }

  static func clusterCue(_ model: GPXGuidance) -> String? {
    guard model.live, !model.paused, model.position != nil, let state = model.state else {
      return nil
    }
    if state.phase == .offTrack {
      guard let target = model.target else { return nil }
      let prefix = model.joining ? "Einstieg" : "Zurueck"
      return "\(prefix) \(GPXModel.distance(target.distance)) Luftlinie"
    }
    return model.cue
  }

  func update(_ model: GPXGuidance) {
    if !model.live || model.start == nil { shareWithCluster = false }
    ClusterFeed.shared.navigation = shareWithCluster ? Self.clusterCue(model) : nil
    let snapshot = Snapshot.snapshot(model)
    if snapshot == nil || snapshot?.phase == .arrived { shareWithWatch = false }
    if shareWithWatch, let snapshot {
      WristLink.shared.send(snapshot.wrist(model, at: .now), owner: wristID)
    } else {
      WristLink.shared.send(nil, owner: wristID)
    }
    guard let state = snapshot else {
      disable()
      return
    }
    guard let active = activity else { return }
    if state.phase == .arrived {
      disable()
      return
    }
    let elapsed = Date.now.timeIntervalSince(lastUpdate)
    guard
      previous?.phase != state.phase || elapsed >= 45
        || (previous != state && (state.example || elapsed >= 5))
    else { return }
    previous = state
    lastUpdate = .now
    let value = content(state)
    let prior = updateTask
    updateTask = Task { [id = active.id] in
      await prior?.value
      guard !Task.isCancelled else { return }
      await Self.send(value, to: id)
    }
  }

  func disable() {
    lifecycle?.cancel()
    lifecycle = nil
    updateTask?.cancel()
    updateTask = nil
    if let old = activity { Self.end(old.id) }
    activity = nil
    previous = nil
    error = nil
  }
}

struct GuidanceExtras: ViewModifier {
  let model: GPXGuidance
  @State private var live = LiveTour()

  func body(content: Content) -> some View {
    content.environment(live)
      .onAppear { [model, live] in
        model.onGuidanceChange = { [weak model, weak live] in
          if let model { live?.update(model) }
        }
        live.update(model)
      }
      .onChange(of: model.cue) { live.update(model) }
      .onChange(of: live.shareWithWatch) { live.update(model) }
      .onChange(of: live.shareWithCluster) { live.update(model) }
  }
}

struct GuidanceOptions: View {
  @Bindable var model: GPXGuidance
  @Environment(LiveTour.self) private var live

  var body: some View {
    @Bindable var controls = live
    if model.live {
      Toggle("Bei Sperre weiter navigieren", isOn: $model.background)
        .accessibilityIdentifier("guidance.background")
      Toggle("Hinweise im Cockpit-Test", isOn: $controls.shareWithCluster)
        .accessibilityIdentifier("guidance.cluster")
    }
    Toggle(
      "Live-Aktivität",
      isOn: Binding(
        get: { live.enabled },
        set: {
          if $0 { live.enable(model) } else { live.disable() }
        })
    ).accessibilityIdentifier("guidance.activity")
    Text(
      "Zeigt Status und Entfernung auf dem Sperrbildschirm, in der Dynamic Island und auf unterstützten Apple Watches. Straßennamen bleiben in der App."
    )
    .font(.footnote).foregroundStyle(.secondary)
    Toggle("An Watch senden", isOn: $controls.shareWithWatch)
      .accessibilityIdentifier("guidance.wrist")
    Text("Nur für diese Tour. Sendet Fortschritt, Entfernungen und Restzeit ohne Namen an die gekoppelte Uhr.")
      .font(.footnote).foregroundStyle(.secondary)
    if live.shareWithWatch { Text(WristLink.shared.message).font(.footnote) }
    if let error = live.error { Text(error).font(.footnote) }
  }
}
