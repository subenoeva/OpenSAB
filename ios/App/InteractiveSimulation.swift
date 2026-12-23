import Foundation
import Observation
import SABProtocol
import SABReceipt
import SABSession

/// A snapshot is replaced only by driver events. Views don't poll Kotlin or start timers.
struct SimulationStatus {
  var phase: SessionPhase = .stopped
  var page: PageConfirmation?
  var hint: GrantHint?
  var assignments = 0
  var presses = 0
  var command: UInt8?
  var failure: String?
  var busy = false
  var countdown: Int?
  var test: SosTest?

  var active: Bool { phase != .failed && phase != .stopped && phase != .lost }
  var canRestartLink: Bool { phase == .running || phase == .hondaMenu || phase == .waiting }

  var title: String {
    if let page { return page.title }
    switch phase {
    case .failed: return "Test angehalten"
    case .running: return "Warte auf Antwort"
    case .waiting: return "Freigabe fehlt"
    case .requesting: return "Anzeige anfordern"
    case .hondaMenu: return "Honda-Menü"
    case .stopped: return "Simulation beendet"
    case .assigning: return "Tasten & Farben"
    default: return "Verbinden …"
    }
  }

  var detail: String {
    if let failure { return failure }
    if let page { return page.cockpit?.detail ?? "Anzeige bestätigt" }
    switch phase {
    case .hondaMenu: return "Die virtuelle Verbindung bleibt aktiv."
    case .waiting:
      if hint == .retryAvailable { return "Automatische Anfragen beendet." }
      if hint == .steeringPad { return "Die letzte Anfrage wurde bestätigt." }
      if hint == .automatic { return "KMP fragt das Display erneut an." }
      return "Die virtuelle Einheit hat die Anzeige noch nicht freigegeben."
    case .stopped: return "Wähle einen Testfall und starte neu."
    case .running: return "Die virtuelle Einheit hat die Seite noch nicht bestätigt."
    default: return "Virtuelle Bluetooth-Einheit"
    }
  }
}

@MainActor @Observable
final class InteractiveSimulation {
  enum Mode: String, CaseIterable {
    case cockpit = "Cockpit"
    case diagnostic = "Test A/B"
  }

  var mode = Mode.cockpit
  var scenario = SimulatedBTU.Scenario.normal
  private(set) var status = SimulationStatus()
  private(set) var sources = CockpitSources()
  var speak: ((String, Int) -> Void)?
  @ObservationIgnored private var countdownTask: Task<Void, Never>?
  @ObservationIgnored private var noticeTask: Task<Void, Never>?
  @ObservationIgnored private var garageTask: Task<Void, Never>?
  @ObservationIgnored private var driver: SimulationDriver?

  func start() {
    stop()
    let bike = SimulatedBTU()
    bike.scenario = scenario
    connect(SimulationDriver(bike: bike, cockpit: mode == .cockpit))
  }

  private func connect(_ newDriver: SimulationDriver) {
    driver = newDriver
    if mode == .cockpit { sources.configure(newDriver.session) }
    newDriver.onChange = { [weak self] in self?.update() }
    update()
    newDriver.start()
  }

  func stop() {
    countdownTask?.cancel()
    noticeTask?.cancel()
    garageTask?.cancel()
    driver?.onChange = nil
    driver?.stop()
    driver = nil
    status = SimulationStatus()
  }

  func reconnect() {
    guard let previous = driver, status.canRestartLink else { return }
    previous.onChange = nil
    previous.bike.interrupt(.lost)
    connect(SimulationDriver(bike: previous.bike, reconnecting: previous.session))
  }

  func press(_ input: Input, on page: PageConfirmation) {
    guard status.page === page, !status.busy || (input == .back && status.test != nil),
      let key = FunctionId.companion.fromValue(value: Int32(input.rawValue))
    else { return }
    driver?.press(key, on: page)
    if input == .select, page.popup == nil, status.page !== page,
      let snapshot = status.page?.cockpit, let text = snapshot.announcement
    {
      speak?(text, Int(snapshot.volume))
    }
  }

  func configure(_ sources: CockpitSources) {
    guard self.sources != sources else { return }
    self.sources = sources
    guard mode == .cockpit, let driver, status.active else { return }
    sources.configure(driver.session)
    driver.refresh()
  }

  func showPopup(on page: PageConfirmation) {
    guard let driver, mode == .cockpit, status.page === page, !status.busy else { return }
    _ = driver.session.showPopup(page: page)
    driver.refresh()
  }

  func showNotice(_ notice: DemoNotice, on page: PageConfirmation) {
    guard let driver, mode == .cockpit, status.page === page, !status.busy,
      driver.session.showNotice(notice: notice, page: page) == .delivered else { return }
    driver.refresh()
  }

  func open(_ item: CockpitItem, on page: PageConfirmation) {
    guard let driver, mode == .cockpit, status.page === page, !status.busy else { return }
    _ = driver.session.openDemo(feature: item.feature, page: page)
    driver.refresh()
  }

  func stepSample(forward: Bool, on page: PageConfirmation) {
    guard let driver, mode == .cockpit, status.page === page, !status.busy else { return }
    _ = driver.session.stepSample(forward: forward, page: page)
    driver.refresh()
  }

  func returnToHonda() {
    guard status.phase == .running else { return }
    driver?.bike.input(.honda)
  }

  func grant() {
    guard status.phase == .waiting || status.phase == .hondaMenu else { return }
    driver?.bike.input(.grant)
  }

  func retry() { driver?.retry() }

  func cancel(_ test: SosTest) {
    guard let driver, driver.session.cancelSosTest(test: test) else { return }
    driver.refresh()
  }

  private func syncTimers(_ state: SimulationStatus) {
    if status.page !== state.page {
      noticeTask?.cancel()
      if let receipt = state.page, let notice = receipt.notice {
        noticeTask = Task { [weak self] in
          do { try await Task.sleep(for: .seconds(Int(notice.seconds))) } catch { return }
          guard !Task.isCancelled, let driver = self?.driver,
            driver.session.expireNotice(page: receipt) else { return }
          driver.refresh()
        }
      }
    }
    if status.test !== state.test {
      countdownTask?.cancel()
      if let test = state.test {
        let start = ContinuousClock.now
        countdownTask = Task { [weak self] in
          for i in 1...10 {
            do {
              try await Task.sleep(until: start.advanced(by: .seconds(i)), clock: .continuous)
            } catch { return }
            guard !Task.isCancelled, let driver = self?.driver, driver.session.sosTest === test
            else { return }
            let elapsed = Int32(clamping: start.duration(to: .now).components.seconds)
            if driver.session.advanceSosTest(test: test, elapsedSeconds: elapsed) {
              driver.refresh()
            }
          }
        }
      }
    }
    let confirming = state.page?.cockpit?.garageConfirming == true
    if (status.page?.cockpit?.garageConfirming == true) != confirming {
      garageTask?.cancel()
      if confirming {
        garageTask = Task { [weak self] in
          do { try await Task.sleep(for: .seconds(10)) } catch { return }
          guard !Task.isCancelled, let driver = self?.driver,
            driver.session.expireGarage(page: driver.session.confirmation)
          else { return }
          driver.refresh()
        }
      }
    }
  }

  private func update() {
    guard let driver else { return }
    let session = driver.session
    var state = SimulationStatus()
    state.phase = session.phase
    state.page = session.confirmation
    state.hint = session.hint
    state.assignments = Int(session.acceptedAssignments)
    state.presses = Int(session.inputCount)
    state.busy = session.pending != nil || session.deadline != nil
    state.command = driver.lastSentCommand
    if let issue = session.failure {
      let target = issue.operation == .writeAssignment ? "Zuweisung" : "Befehl"
      let label = "\(target) #\(issue.requestId)"
      switch issue.reason {
      case .missingReply: state.failure = "\(label) blieb ohne Antwort."
      case .operationTimeout: state.failure = "Zeitüberschreitung beim Senden."
      case .rejected: state.failure = "\(label) wurde abgelehnt."
      case .writeLimit: state.failure = "Das Paket überschreitet die Schreibgrenze."
      default:
        state.failure = "Simulation fehlgeschlagen · \(driver.bike.scenario.rawValue)"
      }
    }
    state.test = session.sosTest
    state.countdown = state.test.map { Int($0.secondsLeft) }
    syncTimers(state)
    status = state
  }
}
