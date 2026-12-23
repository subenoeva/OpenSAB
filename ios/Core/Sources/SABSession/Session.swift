import Foundation
import Observation
import SABProtocol

/// One confirmed A/B frame. Captured taps are compared by identity, never by title.
public final class ABMirrorPage: Sendable {
  public let title: String

  public init?(title: String) {
    guard title == "Test A" || title == "Test B" else { return nil }
    self.title = title
  }
}

/// Optional for projection engines. Other projections remain read-only.
@MainActor public protocol ABMirrorProjection: Projection {
  var mirrorPage: ABMirrorPage? { get }
  func pressMirror(_ input: Input, on page: ABMirrorPage) -> Bool
}

public struct Entry: Codable, Sendable {
  public let ms: Int
  public let phase: String
  public let event: String
  public let code: UInt8?
}
public struct Report: Codable, Sendable {
  public let simulation: Bool
  public var engine: String?
  public var withResponse = 0
  public var withoutResponse = 0
  public var inputs = 0
  public var reason: String?
  public var entries: [Entry] = []
}
@MainActor @Observable public final class Session {
  public enum Phase: String {
    case idle = "Bereit"
    case diagnosis = "Dienstprüfung"
    case status = "Sicherheitsstatus"
    case exchange = "Schlüsselaustausch"
    case validation = "Sitzungsprüfung"
    case vehicle = "Fahrzeugdaten"
    case subscriptions = "Abonnements"
    case assignment = "Tastenbelegung"
    case mode = "Anzeige anfordern"
    case grant = "Warte auf Displayfreigabe"
    case running = "Anzeige freigegeben"
    case returned = "Honda-Menü"
    case failed = "Angehalten"
    case stopped = "Getrennt"
  }
  public private(set) var phase: Phase = .idle
  public private(set) var report: Report
  public private(set) var profile = Profile()
  public private(set) var verified = false
  public enum GrantHint { case automatic, steeringPad, retryAvailable }
  public private(set) var grantHint: GrantHint?
  public private(set) var count = 0
  public private(set) var lastInput = "–"
  public private(set) var sent = "–"
  public private(set) var confirmed = "–"
  public private(set) var mirrorPage: ABMirrorPage?
  public private(set) var lastCommand = "–"
  public private(set) var series = "–"
  public private(set) var firmware: String?
  public private(set) var switches: UInt8?
  public private(set) var display: Bytes = []
  public private(set) var active = false
  public var onEnd: ((LinkFailure?) -> Void)?
  public var onHondaMenuChange: ((Bool) -> Void)?
  /// Transport input before either engine applies display gating. Mirror taps bypass this hook.
  @ObservationIgnored public var onFunctionNotification: (@MainActor (Input) -> Void)?
  private var resumeInHondaMenu = false
  private var startTime = ContinuousClock.now
  private var generation = UUID()
  private var link: (any Transport)?
  private var vault: (any Vault)?
  private var pending: GATTOperation?
  private var timer: Task<Void, Never>?
  private var grantHintTask: Task<Void, Never>?
  private var key = Bytes()
  private var exchange: Compatibility?
  private var reads = 0
  private var validationAttempts = 0
  private var records: [Bytes] = []
  private var recordIndex = 0
  private var firstFailure: String?
  private var connecting = false
  private var ids = RequestIDs()
  private var awaiting: (channel: Channel, kind: UInt8, id: UInt16)?
  private enum ModeRequest { case opening, hondaEcho, timeout, manual }
  private var modeRequest = ModeRequest.opening
  private var openingEcho = false
  private var granted = false
  private var desired = "Test A"

  private let projection: (any Projection)?
  private var projecting = false
  private var projectionPrepared = false
  private var priorInputs = 0

  public init(simulation: Bool, projection: (any Projection)? = nil) {
    self.projection = projection
    report = Report(simulation: simulation)
  }

  public func connectingToDevice() {
    guard !active else { return }
    connecting = true
    phase = .idle
    profile = Profile()
    count = 0
    lastCommand = "–"
    series = "–"
    firmware = nil
    switches = nil
    display = []
    report.reason = nil
    log("Verbindungsaufbau")
  }
  public func cancelConnection() {
    guard !active else { return }
    connecting = false
    phase = .stopped
    log("Manuell getrennt")
    report.reason = "Manuell getrennt"
  }
  public func connectionFailed(_ cause: LinkFailure) {
    guard !active else { return }
    connecting = false
    phase = .failed
    log(cause.rawValue)
    report.reason = cause.rawValue
  }

  public func begin(
    _ transport: any Transport, profile: Profile, vault: any Vault, diagnostic: Bool = false,
    resumeInHondaMenu: Bool = false
  ) {
    if active { stop() }
    self.profile = profile
    self.resumeInHondaMenu = resumeInHondaMenu
    self.vault = vault
    link = transport
    active = true
    if !connecting {
      startTime = .now
      report = Report(simulation: report.simulation)
    }
    connecting = false
    report.engine = diagnostic ? "Dienstprüfung" : projection?.name ?? "Swift"
    priorInputs = report.inputs
    report.withResponse = profile.withResponse
    report.withoutResponse = profile.withoutResponse
    recordIndex = 0
    firstFailure = nil
    generation = UUID()
    let current = generation
    transport.receive = { [weak self] event in
      guard let self, self.generation == current, self.active else { return }
      if self.verified, case .notification(.input, let bytes) = event,
        let observe = self.onFunctionNotification, let input = Input(bytes)
      {
        observe(input)
        // A callback may synchronously replace or stop this connection.
        guard self.generation == current, self.active else { return }
      }
      self.handle(event)
    }
    series = "–"
    firmware = nil
    switches = nil
    display = []
    lastCommand = "–"
    count = 0
    modeRequest = .opening
    openingEcho = false
    reads = 0
    validationAttempts = 0
    desired = "Test A"
    phase = .diagnosis
    for service in Service.allCases where profile.services.contains(service) { log(service.label) }
    log(
      "Schreibgrenzen · mit Antwort \(profile.withResponse), ohne Antwort \(profile.withoutResponse) Byte"
    )
    if let issue = profile.issue {
      fail(issue)
      return
    }
    log("Dienstprüfung bestanden")
    guard !diagnostic else { return }
    if let projection {
      projectionPrepared = true
      projection.prepare(writeLimit: profile.withoutResponse, resumeInHondaMenu: resumeInHondaMenu)
    }
    phase = .status
    perform(.read(.status))
  }

  private func log(_ text: String, _ code: UInt8? = nil) {
    let d = startTime.duration(to: .now).components
    let ms = Int(d.seconds) * 1000 + Int(d.attoseconds / 1_000_000_000_000_000)
    if report.entries.count >= 2000 { report.entries.removeFirst(100) }
    report.entries.append(Entry(ms: ms, phase: phase.rawValue, event: text, code: code))
  }
  public func stop() { if active { finish(.stopped, "Manuell getrennt") } }
  private func fail(_ message: String, _ failure: LinkFailure? = nil) {
    finish(.failed, message, failure)
  }
  private func finish(_ end: Phase, _ message: String, _ failure: LinkFailure? = nil) {
    mirrorPage = nil
    log(message)
    report.reason = message
    phase = end
    clearGrantHint()
    active = false
    generation = UUID()
    projecting = false
    if projectionPrepared {
      projectionPrepared = false
      projection?.end(failure, failed: end == .failed)
    }
    timer?.cancel()
    timer = nil
    pending = nil
    awaiting = nil
    granted = false
    verified = false
    exchange = nil
    key = []
    vault = nil
    lastInput = "–"
    sent = "–"
    confirmed = "–"
    link?.receive = nil
    link?.close()
    link = nil
    onEnd?(failure)
  }
  private func deadline(_ duration: Duration, _ action: @escaping @MainActor (Session) -> Void) {
    timer?.cancel()
    timer = Task { [weak self] in
      do { try await Task.sleep(for: duration) } catch { return }
      guard let self, self.active, !Task.isCancelled else { return }
      action(self)
    }
  }
  // The state machine is the single producer. Start response timers only after
  // the transport actually sent a packet (including Core Bluetooth backpressure).
  private func perform(_ op: GATTOperation) {
    guard active, pending == nil, awaiting == nil else { return }
    if case .write(let c, let b) = op {
      let max = c == .security ? profile.withResponse : profile.withoutResponse
      guard b.count <= max else {
        fail("\(c) · \(b.count) Byte nötig, Grenze \(max) Byte")
        return
      }
      log("\(c) · \(b.count) Byte senden")
    }
    pending = op
    deadline(op.channel == .status || op.channel == .security ? .seconds(30) : .seconds(5)) {
      session in
      session.fail("Zeitüberschreitung · \(op.channel)", .timeout)
    }
    link?.perform(op)
  }

  private func handle(_ event: Event) {
    if projecting {
      if case .failure(let cause) = event {
        fail(cause.rawValue, cause)
      } else {
        projection?.receive(event)
      }
      return
    }
    do {
      switch event {
      case .failure(let cause): fail(cause.rawValue, cause)
      case .done(let op, let b):
        guard op == pending else { return }
        pending = nil
        timer?.cancel()
        try advance(op, b)
      case .notification(let c, let b):
        if c == .input { try input(b) } else { try reply(c, b) }
      }
    } catch Compatibility.Failure.checksum { fail("Prüfsumme ungültig") } catch Compatibility
      .Failure.rejected(let code)
    {
      log("Validierung abgelehnt", code)
      fail(
        report.simulation
          ? "Simulation · Validierung abgelehnt"
          : "Schlüssel abgelehnt · Kopplung nach Honda-Anleitung prüfen")
    } catch Compatibility.Failure.unsupported {
      fail("RSA-Kompatibilität fehlt")
    } catch Compatibility.Failure.invalid {
      fail("Sicherheitsantwort ungültig")
    } catch is PacketError { fail("Ungültiges Paket") } catch {
      fail("Schlüsselbund nicht verfügbar")
    }
  }

  private func advance(_ op: GATTOperation, _ bytes: Bytes) throws {
    switch op {
    case .read(.status):
      guard bytes == [1] || bytes == [0] else {
        fail("Unbekannter Sicherheitsstatus")
        return
      }
      if bytes == [1] {
        guard let saved = try vault?.load(), saved.count == 16 else {
          fail(
            report.simulation
              ? "Simulation · Schlüssel fehlt"
              : "Lokaler Schlüssel fehlt. RoadSync-Zustand sichern und bei Bedarf nach Honda-Anleitung neu koppeln."
          )
          return
        }
        key = saved
        try validate()
      } else {
        phase = .exchange
        let adapter = try Compatibility()
        exchange = adapter
        perform(.write(.security, [2] + adapter.modulus))
      }
    case .write(.security, _): perform(.read(.source))
    case .read(.source):
      log("Antwort · \(bytes.count) Byte")
      if let exchange {
        reads += 1
        if bytes.count == 1 {
          fail("Schlüsselaustausch abgelehnt")
          return
        }
        guard bytes.count == 128 else {
          if reads < 3 {
            deadline(.milliseconds(75)) { $0.perform(.read(.source)) }
          } else {
            fail("Austausch · \(bytes.count) statt 128 Byte")
          }
          return
        }
        key = try exchange.secret(bytes)
        self.exchange = nil
        try validate()
      } else {
        do { _ = try Compatibility.verify(bytes, key: key) } catch Compatibility.Failure.invalid
          where validationAttempts < 2
        {
          try validate()
          return
        }
        if reads > 0 { try vault?.save(key) }
        key = []
        verified = true
        log("Bestätigt", 1)
        phase = .vehicle
        perform(.read(.series))
      }
    case .read(.series):
      guard bytes.count == 2 else {
        fail("Seriencode ungültig")
        return
      }
      series = String(format: "%02X%02X", bytes[1], bytes[0])
      perform(.read(.switches))
    case .read(.switches):
      guard bytes.count == 1 else {
        fail("Schaltertyp ungültig")
        return
      }
      switches = bytes[0]
      perform(.read(.display))
    case .read(.display):
      guard !bytes.isEmpty else {
        fail("Displaydaten fehlen")
        return
      }
      display = bytes
      if profile.properties[.firmware]?.contains(.read) == true {
        perform(.read(.firmware))
      } else {
        subscribe()
      }
    case .read(.firmware):
      if bytes.count >= 2 { firmware = String(format: "%02d.%02d", bytes[0], bytes[1]) }
      subscribe()
    case .subscribe(.control): perform(.subscribe(.input))
    case .subscribe(.input): perform(.subscribe(.assignment))
    case .subscribe(.assignment):
      phase = .assignment
      records = try Assignment.standard()
      perform(.write(.assignment, records[0]))
    case .write(.assignment, let b):
      if b == [3] {
        log("Abschluss gesendet")
        if let firstFailure {
          fail(firstFailure)
        } else if resumeInHondaMenu {
          // A reconnect must not pull the rider out of the Honda menu.
          if granted {
            try render()
          } else {
            phase = .returned
            log("Honda-Menü nach Wiederverbindung")
          }
        } else {
          try request(.opening)
        }
        return
      }
      awaiting = (.assignment, b[0], UInt16(recordIndex + 1))
      deadline(.milliseconds(300)) { $0.expired() }
    case .write(.control, let b):
      awaiting = (.control, b[0], UInt16(b[1]))
      lastCommand = "\(b[0] == 10 ? "Modus" : "Text") #\(b[1])"
      if b[0] == 1 {
        sent = desired
        log("Gesendet · " + sent)
      }
      deadline(.seconds(2)) { $0.expired() }
    default: fail("Unerwarteter GATT-Vorgang")
    }
  }
  private func validate() throws {
    validationAttempts += 1
    phase = .validation
    perform(.write(.security, try Compatibility.validation(key)))
  }
  private func subscribe() {
    phase = .subscriptions
    guard let projection else {
      perform(.subscribe(.control))
      return
    }
    projecting = true
    let current = generation
    log("Sitzungssteuerung · " + projection.name)
    projection.start(series: series, firmware: firmware, display: display) { [weak self] action in
      guard let self, self.active, self.generation == current, self.projecting else { return }
      self.apply(action)
    }
  }

  private func apply(_ action: ProjectionAction) {
    switch action {
    case .state(let state):
      let previous = phase
      phase = state.phase
      grantHint = state.hint
      count = state.count
      sent = state.sent ?? "–"
      confirmed = state.confirmed ?? "–"
      let candidate = (projection as? any ABMirrorProjection)?.mirrorPage
      mirrorPage =
        phase == .running && verified && candidate?.title == confirmed && sent == confirmed
        ? candidate : nil
      lastCommand = state.command ?? "–"
      lastInput = state.lastInput ?? "–"
      report.inputs = priorInputs + state.inputs
      if previous != phase && (phase == .returned || phase == .running) {
        onHondaMenuChange?(phase == .returned)
      }
    case .log(let text, let code): log(text, code)
    case .failed(let reason, let cause): fail(reason, cause)
    case .cancelControl: link?.cancelPendingControl()
    case .send(let op):
      // The projection owns its own deadlines. Keep native reads and security writes unreachable.
      guard verified else {
        fail("Sitzungsprüfung fehlt")
        return
      }
      switch op {
      case .subscribe(.control), .subscribe(.input), .subscribe(.assignment):
        guard phase == .subscriptions else {
          fail("Unerwartetes Abo")
          return
        }
      case .write(let channel, let bytes):
        guard bytes.count <= profile.withoutResponse else {
          fail("Schreibgrenze überschritten")
          return
        }
        switch (channel, phase, bytes.first) {
        case (.assignment, .assignment, 1), (.assignment, .assignment, 2),
          (.assignment, .assignment, 3) where bytes == [3],
          (.control, .mode, 10), (.control, .running, 1):
          break
        case (.control, .running, 2) where report.simulation && link is SimulatedBTU:
          break
        default:
          fail("Unerwarteter Schreibauftrag")
          return
        }
        log("\(channel) · \(bytes.count) Byte senden")
      default:
        fail("Unerwarteter GATT-Vorgang")
        return
      }
      link?.perform(op)
    }
  }

  public func retryDisplayRequest() {
    if projecting {
      projection?.retry()
      return
    }
    guard active, verified, phase == .grant, grantHint == .retryAvailable,
      !granted, pending == nil, awaiting == nil
    else { return }
    clearGrantHint()
    do { try request(.manual) } catch { fail("Modusanfrage ungültig") }
  }

  /// Dispatch through the active engine only. A new receipt is required for every subsequent tap.
  @discardableResult
  public func pressMirror(_ input: Input, on page: ABMirrorPage) -> Bool {
    guard active, verified, phase == .running, link != nil,
      input == .previous || input == .next, page === mirrorPage,
      page.title == confirmed, confirmed == sent, pending == nil, awaiting == nil
    else { return false }
    if projecting {
      guard let engine = projection as? any ABMirrorProjection, engine.mirrorPage === page
      else { return false }
      return engine.pressMirror(input, on: page)
    }
    guard granted else { return false }
    do {
      try self.input([input.rawValue], fromMirror: true)
      return true
    } catch {
      fail("Ungültiges Anzeigepaket")
      return false
    }
  }

  private func request(_ reason: ModeRequest) throws {
    phase = .mode
    modeRequest = reason
    if reason == .hondaEcho { log("Erneute Modusanfrage nach Honda-Status") }
    if reason == .timeout { log("Letzte automatische Modusanfrage nach Wartezeit") }
    if reason == .manual { log("Display manuell erneut angefordert") }
    perform(.write(.control, try Frame.request.encode(ids.next())))
  }
  // The prompt is advisory. It never grants access or changes the retry deadline.
  private func scheduleGrantHint() {
    guard modeRequest != .hondaEcho else { return }
    let showPad = modeRequest == .timeout || modeRequest == .manual
    grantHintTask?.cancel()
    grantHintTask = Task { [weak self] in
      do { try await Task.sleep(for: .seconds(showPad ? 2 : 3)) } catch { return }
      guard let self, !Task.isCancelled, self.active, !self.granted,
        self.phase == .grant || self.phase == .mode
      else { return }
      self.grantHint = showPad ? .steeringPad : .automatic
      self.log(
        showPad
          ? "Displayfreigabe ausstehend · Hinweis zum Steuerkreuz"
          : "Displayfreigabe nach 3 s noch ausstehend")
    }
  }
  private func clearGrantHint() {
    grantHintTask?.cancel()
    grantHintTask = nil
    grantHint = nil
  }
  func expired() {
    if let a = awaiting {
      let message = "Zeitüberschreitung · \(a.channel) #\(a.id)"
      if a.channel == .assignment {
        awaiting = nil
        log(message)
        nextAssignment(failure: message)
      } else {
        fail(message, .timeout)
      }
    } else if phase == .grant && grantHint != .retryAvailable {
      if modeRequest == .opening || modeRequest == .hondaEcho {
        do { try request(.timeout) } catch { fail("Modusanfrage ungültig") }
      } else {
        // Acknowledged request, no 0x09 yet. Stay subscribed without polling.
        timer?.cancel()
        timer = nil
        clearGrantHint()
        grantHint = .retryAvailable
        log("Keine Displayfreigabe · manuelle Anfrage möglich")
      }
    }
  }
  private func nextAssignment(failure: String?) {
    if let failure { firstFailure = firstFailure ?? failure } else { count += 1 }
    recordIndex += 1
    perform(.write(.assignment, records[recordIndex]))
  }
  private func reply(_ c: Channel, _ b: Bytes) throws {
    guard let a = awaiting, a.channel == c,
      let result = try? Reply(b, assignment: c == .assignment), result.id == a.id,
      result.kind == a.kind
    else { return }
    timer?.cancel()
    awaiting = nil
    let label = "\(c) #\(result.id)"
    log(label, result.status)
    let rejection =
      "\(label) abgelehnt · Code \(result.status)"
      + (result.position.map { " · Position \($0)" } ?? "")
    if c == .assignment {
      nextAssignment(failure: result.accepted ? nil : rejection)
    } else if !result.accepted {
      fail(rejection)
    } else if a.kind == 10 {
      phase = .grant
      if granted {
        try render()
      } else {
        scheduleGrantHint()
        if modeRequest == .opening && openingEcho {
          // Answer the initial HU_MODE once, after its request has been acknowledged.
          try request(.hondaEcho)
        } else {
          let finalAttempt = modeRequest == .timeout || modeRequest == .manual
          deadline(.seconds(finalAttempt ? 10 : 5)) { $0.expired() }
        }
      }
    } else {
      confirmed = sent
      log("Bestätigt · " + confirmed)
      if desired != confirmed {
        try render()
      } else if granted && phase == .running {
        mirrorPage = ABMirrorPage(title: confirmed)
      }
    }
  }
  private func returnDisplay() {
    // HU_MODE revokes only the screen. Retire the entire previous display transaction.
    mirrorPage = nil
    clearGrantHint()
    timer?.cancel()
    timer = nil
    awaiting = nil
    if case .write(.control, _) = pending {
      link?.cancelPendingControl()
      pending = nil
    }
    granted = false
    phase = .returned
    desired = "Test A"
    sent = "–"
    confirmed = "–"
    lastInput = "–"
    lastCommand = "–"
    onHondaMenuChange?(true)
    log("Honda-Menü · Verbindung bleibt aktiv", 10)
  }

  private func input(_ b: Bytes, fromMirror: Bool = false) throws {
    guard verified, let event = Input(b) else { return }
    if resumeInHondaMenu && (phase == .subscriptions || phase == .assignment) {
      // Only a new notification in this session may grant the screen again.
      if event == .grant || event == .honda {
        granted = event == .grant
        log("Modus beim Wiederverbinden", event.rawValue)
      }
      return
    }
    if event == .honda {
      // The BTU can push its initial HU_MODE while arming notifications.
      if granted {
        returnDisplay()
      } else if phase != .returned {
        log("Honda-Menü vor Freigabe", 10)
        // The CB650R reports HU_MODE between the opening write and its receipt.
        // Ignore subscription snapshots, further echoes and deliberate menu returns.
        if phase == .mode, modeRequest == .opening, awaiting?.kind == 10,
          series == "0536", firmware == "10.01", display == [7]
        {
          openingEcho = true
        }
      }
      return
    }
    if event == .grant {
      // The previous request was acknowledged. A queued retry is now redundant.
      if phase == .mode, modeRequest != .opening, case .write(.control, _) = pending {
        link?.cancelPendingControl()
        pending = nil
        phase = .grant
      }
      guard !granted,
        phase == .returned || phase == .grant || (phase == .mode && awaiting?.kind == 10)
      else { return }
      granted = true
      clearGrantHint()
      log("Freigabe", 9)
      if phase == .grant || phase == .returned { try render() }
      return
    }
    if (phase == .grant || phase == .mode) && !granted {
      log("Eingang vor Displayfreigabe · " + event.name)
      return
    }
    guard phase == .running, granted else { return }
    lastInput = fromMirror ? "Spiegel · " + event.name : event.name
    report.inputs += 1
    log(lastInput)
    guard event == .previous || event == .next, pending == nil, awaiting == nil, confirmed == sent
    else { return }
    desired = confirmed == "Test A" ? "Test B" : "Test A"
    try render()
  }
  private func render() throws {
    guard granted, verified, awaiting == nil else { return }
    mirrorPage = nil
    if phase != .running { onHondaMenuChange?(false) }
    phase = .running
    // This build targets the user's confirmed colour TFT only.
    let policy = VehicleFramePolicy(series: series, firmware: firmware, color: true)
    perform(.write(.control, try policy.page("OpenSAB iOS", desired).encode(ids.next())))
  }
}
