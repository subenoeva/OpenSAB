import WatchConnectivity
import Observation

@MainActor @Observable final class WristLink: NSObject, WCSessionDelegate {
  static let shared = WristLink()
  private(set) var message = ""
  private var pending: WristSnapshot?
  private var latest: WristSnapshot?
  private var last: WristSnapshot?
  private var owner: UUID?
  private var channel: WCSession?

  func send(_ state: WristSnapshot?, owner id: UUID) {
    guard WCSession.isSupported() else { message = "Watch-Verbindung nicht verfügbar."; return }
    if state == nil {
      guard id == owner else { return }
      owner = nil
    } else {
      if owner != id { last = nil }
      owner = id
    }
    latest = state
    let fresh = state ?? WristSnapshot(mode: .end, updated: .now, example: false)
    if let last, fresh.mode == last.mode, fresh.updated.timeIntervalSince(last.updated) < 5,
      fresh.example == last.example, state != nil { return }
    pending = fresh
    if channel == nil {
      let session = WCSession.default
      channel = session
      session.delegate = self
    }
    guard let channel else { return }
    if channel.activationState == .activated { flush() }
    else { message = "Watch-Verbindung wird geprüft …"; channel.activate() }
  }

  private func flush() {
    guard let channel, let pending else { return }
    guard channel.isPaired, channel.isWatchAppInstalled else {
      message = "Keine gekoppelte Watch mit OpenSAB verfügbar."
      return
    }
    do {
      try channel.updateApplicationContext(["tour": try JSONEncoder().encode(pending)])
      last = pending
      self.pending = nil
      message = "Bereitgestellt. Die Übertragung kann sich verzögern."
    } catch { message = "Übertragung momentan nicht möglich." }
  }

  nonisolated func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState,
    error: Error?) {
    Task { @MainActor in
      if state == .activated { self.flush() }
      else { self.message = "Verbindung zur Uhr nicht verfügbar." }
    }
  }
  // WCSession guarantees a one-shot reply, dispatched only once on the main actor.
  private final class Reply: @unchecked Sendable {
    let send: (Data) -> Void
    init(_ send: @escaping (Data) -> Void) { self.send = send }
  }

  nonisolated func session(_ session: WCSession, didReceiveMessageData data: Data,
    replyHandler: @escaping (Data) -> Void) {
    let reply = Reply(replyHandler)
    Task { @MainActor in
      let active = self.channel?.activationState == .activated && self.owner != nil
      reply.send(WristSnapshot.reply(to: data, current: active ? self.latest : nil, at: .now))
    }
  }

  nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}
  nonisolated func sessionDidDeactivate(_ session: WCSession) {
    Task { @MainActor in
      self.pending = nil
      self.latest = nil
      self.last = nil
      self.owner = nil
      self.channel?.activate()
    }
  }
}
