import Foundation
import SABProtocol
import SABReceipt

#if canImport(SABSession)
  import SABSession
#endif

/// One timer per KMP token. An unrelated notification must not restart a deadline.
@MainActor
private final class Alarm {
  private var token: SessionTimer?
  private var task: Task<Void, Never>?

  func schedule(_ next: SessionTimer?, onFire: @escaping @MainActor (SessionTimer) -> Void) {
    guard token !== next else { return }
    task?.cancel()
    task = nil
    token = next
    guard let next else { return }
    let due = ContinuousClock.now.advanced(by: .milliseconds(next.delayMillis))
    task = Task {
      do { try await Task.sleep(until: due, clock: .continuous) } catch { return }
      guard !Task.isCancelled else { return }
      onFire(next)
    }
  }

  func cancel() {
    task?.cancel()
    task = nil
    token = nil
  }
}

@MainActor protocol StandMusicRemote: AnyObject {
  func handle(_ key: Input, on receipt: PageConfirmation)
  func disarm()
}

/// Shared by the A/B test, stand test and virtual unit. Emits actions only.
@MainActor
final class KMPProjection: ABMirrorProjection {
  let name = "KMP"
  private var session: SabSession?
  private var output: ((ProjectionAction) -> Void)?
  private let deadline = Alarm()
  private let prompt = Alarm()
  private var active: (token: SessionOperation, operation: GATTOperation)?
  private var mirrored: (source: PageConfirmation, page: ABMirrorPage)?
  var mirrorPage: ABMirrorPage? { mirrored?.page }
  private var lastCommand: String?
  private var lastHint: GrantHint?
  private var lastInput: String?
  private(set) var lastSentCommand: UInt8?
  var observe: ((ProjectionAction) -> Void)?

  private let virtual: Bool
  private let standPages: [StandItem]?
  private var standTest: Bool { standPages != nil }
  private var earliestPage = ContinuousClock.now
  private var delayedPage: Task<Void, Never>?
  var standValues: (() -> (String?, String?, String?))?
  var onStandPage: ((PageConfirmation?, Bool) -> Void)?
  weak var musicRemote: (any StandMusicRemote)?

  init(simulation: SabSession? = nil, standPages: [StandItem]? = nil) {
    self.standPages = simulation == nil ? standPages : nil
    virtual = simulation != nil
    session = simulation
  }

  func refreshSimulation(_ simulation: SabSession) {
    guard virtual else { return }
    reconcile(simulation)
  }

  private func diagnosticPage(_ title: String?) -> String? {
    guard let title else { return nil }
    if virtual && title != "Test A" && title != "Test B" { return "Cockpit" }
    return title
  }

  func prepare(writeLimit: Int, resumeInHondaMenu: Bool) {
    mirrored = nil
    lastCommand = nil
    lastSentCommand = nil
    lastHint = nil
    lastInput = nil
    if session?.phase == .authenticating { return }
    let limit = Int32(clamping: writeLimit)
    if let previous = session, previous.inHondaMenu == resumeInHondaMenu,
      let fresh = previous.reconnected(writeLimit: limit)
    {
      session = fresh
    } else if let standPages {
      session = SabSession.companion.standTestWithPages(
        writeLimit: limit, resumeInHondaMenu: resumeInHondaMenu, pages: standPages)
    } else {
      session = SabSession(
        diagnostic: false, writeLimit: limit, resumeInHondaMenu: resumeInHondaMenu)
    }
  }

  func start(
    series: String, firmware: String?, display: Bytes, output: @escaping (ProjectionAction) -> Void
  ) {
    guard let session, let authentication = session.pending, authentication.kind == .authenticate
    else {
      output(.failed("KMP-Sitzung nicht bereit", nil))
      return
    }
    if standTest {
      guard series == "0536", firmware == "10.01", display == [7] else {
        output(.failed("Cockpit-Standtest nur für Serie 0536, Version 10.01 und Display 07", nil))
        return
      }
      loadStandValues(session)
    }
    self.output = output
    session.authenticated(operation: authentication)
    guard let profile = session.pending, profile.kind == .readProfile else {
      output(.failed("KMP-Profil fehlt", nil))
      return
    }
    session.profileRead(
      operation: profile, series: series, firmware: firmware, display: packet(display))
    reconcile(session)
  }

  private func packet(_ bytes: Bytes) -> KotlinByteArray {
    let result = KotlinByteArray(size: Int32(bytes.count))
    for (i, byte) in bytes.enumerated() {
      result.set(index: Int32(i), value: Int8(bitPattern: byte))
    }
    return result
  }

  func receive(_ event: Event) {
    guard let session, let output else { return }
    switch event {
    case .done(let operation, _):
      guard let active, active.operation == operation else { return }
      self.active = nil
      if standTest, active.token.kind == .writePage {
        earliestPage = .now.advanced(by: .milliseconds(500))
      }
      session.completed(operation: active.token)
      if case .write(.control, let bytes) = operation, bytes.count >= 2 {
        lastSentCommand = bytes[1]
        let kind = bytes[0] == 10 ? "Modus" : bytes[0] == 2 ? "Hinweis" : "Text"
        lastCommand = "\(kind) #\(bytes[1])"
        if bytes[0] == 1, let page = diagnosticPage(session.sentPage) {
          output(.log("Gesendet · " + page))
        } else if bytes[0] == 2 {
          output(.log("Hinweis #\(bytes[1])"))
        } else {
          output(.log("Modusanfrage #\(bytes[1])"))
        }
      } else if active.token.kind == .endAssignment {
        output(.log("Abschluss gesendet"))
      }
    case .notification(.input, let bytes):
      guard let event = Input(bytes) else { return }
      if standTest, let musicRemote, let page = readyPage(session),
        session.consumeMusicKey(payload: packet(bytes), page: page)
      {
        lastInput = event.name
        output(.log(event.name))
        musicRemote.handle(event, on: page)
        reconcile(session)
        return
      }
      if event == .honda || event == .back || event == .menu { musicRemote?.disarm() }
      let granted = session.granted
      let result = session.input(payload: packet(bytes))
      switch event {
      case .grant:
        if !granted && session.granted { output(.log("Freigabe", 9)) }
      case .honda:
        output(
          .log(
            session.phase == .hondaMenu
              ? "Honda-Menü · Verbindung bleibt aktiv" : "Honda-Menü vor Freigabe", 10))
      default:
        if result == .delivered || result == .busy {
          lastInput = event.name
          output(.log(event.name))
        } else if standTest && session.granted {
          output(.log("Keine Aktion · " + event.name))
        } else {
          output(.log("Eingang vor Displayfreigabe · " + event.name))
        }
      }
    case .notification(let channel, let bytes):
      guard channel == .control || channel == .assignment else { return }
      let before = session.deadline
      session.reply(channel: channel == .control ? .control : .assignment, payload: packet(bytes))
      if before !== session.deadline,
        let reply = try? Reply(bytes, assignment: channel == .assignment)
      {
        output(.log("\(channel) #\(reply.id)", reply.status))
        if channel == .control, reply.kind == 1, let page = diagnosticPage(session.confirmedPage) {
          output(.log("Bestätigt · " + page))
        }
      }
    case .failure(let cause):
      output(.failed(cause.rawValue, cause))
      return
    }
    reconcile(session)
  }

  func retry() {
    guard let session, let output, session.hint == .retryAvailable else { return }
    output(.log("Display manuell erneut angefordert"))
    session.retry()
    reconcile(session)
  }

  func press(_ button: FunctionId, on page: PageConfirmation) {
    guard virtual, let session, output != nil else { return }
    _ = session.mirror(button: button, page: page)
    reconcile(session)
  }

  private func readyPage(_ session: SabSession) -> PageConfirmation? {
    guard output != nil, active == nil, session.phase == .running, session.granted,
      session.pending == nil, session.deadline == nil, let source = session.confirmation,
      source.cockpit == nil, source.popup == nil, source.title == session.sentPage
    else { return nil }
    return source
  }

  private func loadStandValues(_ session: SabSession) {
    let (navigation, weather, music) = standValues?() ?? (nil, nil, nil)
    _ = session.updateStand(navigation: navigation, weather: weather, music: music)
  }

  func refreshStand() {
    guard standTest, output != nil, let session else { return }
    loadStandValues(session)
    // Core Bluetooth may still be waiting for write capacity. The transport reports .done
    // synchronously on submission, so only an unsent page can still be active here.
    if let active, active.token.kind == .writePage {
      session.refreshUnsentStand(operation: active.token)
    }
    reconcile(session)
  }

  @discardableResult
  func pressStand(_ input: Input, on page: PageConfirmation) -> Bool {
    guard standTest, let session, let output, let stand = page.stand, readyPage(session) === page,
      input == .previous || input == .next || input == (stand.opened ? .back : .select),
      let button = FunctionId.companion.fromValue(value: Int32(input.rawValue)),
      session.mirror(button: button, page: page) == .delivered
    else { return false }
    let name = "Spiegel · " + input.name
    lastInput = name
    output(.log(name))
    reconcile(session)
    return true
  }

  private func updateMirror(_ session: SabSession) {
    if standTest {
      if session.confirmation?.stand?.musicOpen != true || !session.granted {
        musicRemote?.disarm()
      }
      onStandPage?(session.confirmation, readyPage(session) != nil)
      return
    }
    guard let source = readyPage(session) else {
      mirrored = nil
      return
    }
    if source !== mirrored?.source {
      mirrored = ABMirrorPage(title: source.title).map { (source, $0) }
    }
  }

  func pressMirror(_ input: Input, on page: ABMirrorPage) -> Bool {
    guard input == .previous || input == .next, let session, let output,
      let mirrored, mirrored.page === page, readyPage(session) === mirrored.source,
      let button = FunctionId.companion.fromValue(value: Int32(input.rawValue)),
      session.mirror(button: button, page: mirrored.source) == .delivered
    else { return false }
    self.mirrored = nil
    let name = "Spiegel · " + input.name
    lastInput = name
    output(.log(name))
    reconcile(session)
    return true
  }

  func end(_ cause: LinkFailure?, failed: Bool) {
    musicRemote?.disarm()
    mirrored = nil
    delayedPage?.cancel()
    delayedPage = nil
    onStandPage?(nil, false)
    output = nil
    deadline.cancel()
    prompt.cancel()
    active = nil
    guard let session else { return }
    if cause == .lost || cause == .bluetooth {
      session.linkLost()
    } else if failed, let pending = session.pending {
      session.operationFailed(operation: pending)
    } else {
      session.stop()
    }
  }

  private func state(_ session: SabSession) -> ProjectionState {
    let phase: Session.Phase
    switch session.phase {
    case .subscribing: phase = .subscriptions
    case .assigning: phase = .assignment
    case .requesting: phase = .mode
    case .waiting: phase = .grant
    case .running: phase = .running
    case .hondaMenu:
      phase = .returned
      lastInput = nil
      lastCommand = nil
    default: phase = .failed
    }
    var state = ProjectionState(phase: phase)
    switch session.hint {
    case .automatic: state.hint = .automatic
    case .steeringPad: state.hint = .steeringPad
    case .retryAvailable: state.hint = .retryAvailable
    default: break
    }
    state.count = Int(session.acceptedAssignments)
    state.inputs = Int(session.inputCount)
    state.lastInput = lastInput
    state.command = lastCommand
    state.sent = diagnosticPage(session.sentPage)
    state.confirmed = diagnosticPage(session.confirmedPage)
    return state
  }

  private func failure(_ error: SessionFailure) -> ProjectionAction {
    let kind = error.operation == .writeAssignment ? "assignment" : "control"
    let label = "\(kind) #\(error.requestId)"
    switch error.reason {
    case .missingReply: return .failed("Zeitüberschreitung · " + label, .timeout)
    case .operationTimeout: return .failed("Zeitüberschreitung · Versand oder Abo", .timeout)
    case .writeLimit: return .failed("Schreibgrenze überschritten · " + label, nil)
    case .rejected:
      let code = error.status.map { " · Code \($0)" } ?? ""
      let position = error.position.map { " · Position \($0)" } ?? ""
      return .failed(label + " abgelehnt" + code + position, nil)
    default: return .failed("KMP-Sitzung fehlgeschlagen", .gatt)
    }
  }

  private func reconcile(_ session: SabSession) {
    guard session === self.session, let output else { return }
    if let error = session.failure {
      output(failure(error))
      return
    }
    if let active, active.token !== session.pending {
      guard active.operation.channel == .control else {
        output(.failed("Unerwarteter Auftragswechsel", .gatt))
        return
      }
      self.active = nil
      output(.cancelControl)
      observe?(.cancelControl)
    }
    let fire: @MainActor (SessionTimer) -> Void = { [weak self, weak session] timer in
      guard let self, let session, self.session === session, self.output != nil else { return }
      session.elapsed(timer: timer)
      self.reconcile(session)
    }
    deadline.schedule(session.deadline, onFire: fire)
    prompt.schedule(session.prompt, onFire: fire)
    updateMirror(session)
    let snapshot = state(session)
    output(.state(snapshot))
    if lastHint != session.hint {
      lastHint = session.hint
      if let hint = snapshot.hint {
        switch hint {
        case .automatic: output(.log("Displayfreigabe nach 3 s noch ausstehend"))
        case .steeringPad: output(.log("Displayfreigabe ausstehend · Hinweis zum Steuerkreuz"))
        case .retryAvailable: output(.log("Keine Displayfreigabe · manuelle Anfrage möglich"))
        }
      }
    }
    observe?(.state(snapshot))
    guard active == nil, let pending = session.pending else { return }
    if standTest, pending.kind == .writePage {
      // Count from actual submission, including native backpressure. Delay only the page,
      // never the session handshake, a cancellation or a mode change.
      if ContinuousClock.now < earliestPage {
        guard delayedPage == nil else { return }
        let due = earliestPage
        delayedPage = Task { [weak self, weak session] in
          do { try await Task.sleep(until: due, clock: .continuous) } catch { return }
          guard let self, !Task.isCancelled, let session, self.session === session else { return }
          self.delayedPage = nil
          self.reconcile(session)
        }
        return
      }
      delayedPage?.cancel()
      delayedPage = nil
      session.refreshUnsentStand(operation: pending)
      if pending !== session.pending {
        reconcile(session)
        return
      }
    }
    let operation: GATTOperation
    switch pending.kind {
    case .subscribeControl: operation = .subscribe(.control)
    case .subscribeInput: operation = .subscribe(.input)
    case .subscribeAssignment: operation = .subscribe(.assignment)
    case .writeAssignment, .endAssignment, .requestMode, .writePage, .writePopup, .dismissPopup:
      let popup = pending.kind == .writePopup || pending.kind == .dismissPopup
      let display = pending.kind == .writePage || popup
      guard let data = pending.payload, !display || session.granted, !popup || virtual else {
        output(.failed("Ungültiger Anzeigeauftrag", nil))
        return
      }
      let bytes = (0..<data.size).map { UInt8(bitPattern: data.get(index: $0)) }
      let control = pending.kind == .requestMode || display
      operation = .write(control ? .control : .assignment, bytes)
    default:
      output(.failed("Unerwarteter KMP-Auftrag", .gatt))
      return
    }
    // Core Bluetooth can report .done synchronously. Publish the token before sending.
    active = (pending, operation)
    observe?(.send(operation))
    output(.send(operation))
  }
}
