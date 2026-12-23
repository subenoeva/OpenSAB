import SwiftUI
import WatchConnectivity

@MainActor @Observable private final class Receiver: NSObject, WCSessionDelegate {
  var snapshot: WristSnapshot?
  func start() {
    guard WCSession.isSupported() else { return }
    let channel = WCSession.default
    channel.delegate = self
    channel.activate()
  }

  var fetching = false
  var feedback = ""
  private var requestID: UUID?

  func refresh() {
    guard !fetching else { return }
    guard WCSession.isSupported(), WCSession.default.activationState == .activated,
      WCSession.default.isReachable else {
      feedback = "iPhone nicht erreichbar."
      return
    }
    let id = UUID()
    fetching = true
    requestID = id
    feedback = ""
    WCSession.default.sendMessageData(WristSnapshot.request, replyHandler: { [weak self] data in
      Task { @MainActor in self?.finish(id, data) }
    }, errorHandler: { [weak self] _ in
      Task { @MainActor in self?.finish(id, nil) }
    })
    Task { [weak self] in
      try? await Task.sleep(for: .seconds(8))
      self?.finish(id, nil)
    }
  }

  private func finish(_ id: UUID, _ data: Data?) {
    guard id == requestID else { return }
    requestID = nil
    fetching = false
    guard WristSnapshot.decode(data, after: nil, at: .now) != nil else {
      feedback = "Keine aktuelle Antwort."
      return
    }
    accept(data)
  }

  private func accept(_ data: Data?) {
    guard let update = WristSnapshot.decode(data, after: snapshot, at: .now) else { return }
    feedback = ""
    snapshot = update
  }
  nonisolated private func receive(_ data: Data?) {
    Task { @MainActor in self.accept(data) }
  }
  nonisolated func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState,
    error: Error?) {
    if state == .activated { receive(session.receivedApplicationContext["tour"] as? Data) }
  }
  nonisolated func session(_ session: WCSession, didReceiveApplicationContext context: [String: Any]) {
    receive(context["tour"] as? Data)
  }
}

@main struct OpenSABWatch: App {
  @Environment(\.scenePhase) private var phase
  @State private var receiver = Receiver()
  @State private var sample = false
  @AppStorage("wrist.halt.v1") private var haptics = false
  @State private var alert = WristHaltAlert()
  @State private var pulse = false

  var body: some Scene {
    WindowGroup {
      TimelineView(.periodic(from: .now, by: 5)) { context in
        ScrollView {
          if let value = receiver.snapshot, value.usable(at: context.date) {
            WristCard(value: value)
          } else if sample {
            WristCard(value: WristSnapshot(mode: .route, updated: context.date, example: true,
              meters: 32400, halt: 720, minutes: 38, progress: 0.62))
            Button("Beenden") { sample = false }
          } else {
            VStack(spacing: 8) {
              Image(systemName: "motorcycle").font(.title).foregroundStyle(.orange)
              Text(receiver.snapshot == nil ? "OpenSAB" : "Keine aktuellen Daten").bold()
              Text("Aktiviere in der GPX-Navigation auf dem iPhone „An Watch senden“.").font(.footnote)
              Button("Beispiel") { sample = true }
            }
          }
          if !sample {
            Button(receiver.fetching ? "Abruf läuft …" : "Stand abrufen") { receiver.refresh() }
              .disabled(receiver.fetching)
            if !receiver.feedback.isEmpty { Text(receiver.feedback).font(.footnote) }
            Toggle("Impuls vor Halt", isOn: $haptics)
            if haptics {
              Text("Bei Annäherung an einen geplanten Halt ab 300 m. Nur bei aktuellen Daten und geöffneter Ansicht.").font(.footnote)
            }
          }
        }
      }
      .task { receiver.start() }
      .onChange(of: receiver.snapshot) {
        sample = false
        if let state = receiver.snapshot, alert.receive(state, at: .now, enabled: haptics && phase == .active) {
          pulse.toggle()
        }
      }
      .onChange(of: phase) { alert = WristHaltAlert() }
      .onChange(of: haptics) { alert = WristHaltAlert() }
      .sensoryFeedback(.success, trigger: pulse)
    }
  }
}

private struct WristCard: View {
  let value: WristSnapshot
  var title: String {
    switch value.mode {
    case .route: "GPX verbleibend"
    case .entry: "Einstieg · Luftlinie"
    case .rejoin: "Rückkehr · Luftlinie"
    case .waiting: "Warte auf GPS"
    case .paused: "Pausiert"
    case .end: "Beendet"
    }
  }
  func distance(_ meters: Int) -> String {
    meters < 1000 ? "\(meters) m" : (Double(meters) / 1000).formatted(.number.precision(.fractionLength(1))) + " km"
  }
  var body: some View {
    VStack(alignment: .leading, spacing: 5) {
      Label(value.example ? "Übung" : "OpenSAB", systemImage: "motorcycle")
        .foregroundStyle(.mint)
      Text(title).font(.footnote)
      if let meters = value.meters { Text(distance(meters)).font(.title2.bold()) }
      if let progress = value.progress { ProgressView(value: progress).tint(.mint) }
      if let halt = value.halt { Text("Halt in " + distance(halt)).foregroundStyle(.orange) }
      if let minutes = value.minutes { Text("Noch ca. \(minutes) min").font(.footnote) }
      Text("Stand \(value.updated, style: .time)").font(.caption2).foregroundStyle(.secondary)
    }
  }
}
