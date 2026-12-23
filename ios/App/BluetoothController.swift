import CoreBluetooth
import Observation
import SABSession
import UIKit

enum SessionEngine: String, CaseIterable {
  case swift = "Swift"
  case kmp = "KMP"

  @MainActor func makeSession(simulation: Bool) -> Session {
    Session(simulation: simulation, projection: self == .kmp ? KMPProjection() : nil)
  }
}

struct ReconnectPolicy {
  private let defaults: UserDefaults
  init(_ defaults: UserDefaults = AppData.preferences) { self.defaults = defaults }
  var known: UUID? { defaults.string(forKey: "chosen").flatMap(UUID.init(uuidString:)) }
  var intended: UUID? { defaults.bool(forKey: "resume") ? known : nil }
  var engine: SessionEngine {
    guard intended != nil, let raw = defaults.string(forKey: "sessionEngine") else { return .swift }
    return SessionEngine(rawValue: raw) ?? .swift
  }
  var inHondaMenu: Bool { intended != nil && defaults.bool(forKey: "hondaMenu") }
  func setHondaMenu(_ active: Bool) {
    guard intended != nil else { return }
    defaults.set(active, forKey: "hondaMenu")
  }
  func select(
    _ id: UUID, diagnostic: Bool, engine: SessionEngine = .swift, persistIntent: Bool = true
  ) {
    stop()
    defaults.set(id.uuidString, forKey: "chosen")
    if !diagnostic && persistIntent {
      defaults.set(engine.rawValue, forKey: "sessionEngine")
      defaults.set(true, forKey: "resume")
    }
  }
  func stop() {
    defaults.set(false, forKey: "resume")
    defaults.removeObject(forKey: "hondaMenu")
    defaults.removeObject(forKey: "sessionEngine")
  }
}

@Observable @MainActor
final class BluetoothController: NSObject, @preconcurrency CBCentralManagerDelegate {
  private let policy = ReconnectPolicy()
  private var central: CBCentralManager?
  private var device: CBPeripheral?
  private var link: CoreBluetoothTransport?
  private var restored: [CBPeripheral]?
  private var deadline: Task<Void, Never>?
  private var search: Bool?
  private var retry = false
  private var waitingForDisconnect: CBPeripheral?
  private(set) var permission = "Nicht angefragt"
  private(set) var state = "Bereit"
  private(set) var candidates: [CBPeripheral] = []
  var onSessionEnd: (() -> Void)?
  let mediaDiagnostics = MediaDiagnostics()
  private(set) var session = Session(simulation: false)
  private(set) var busy = false
  private(set) var scanning = false
  private(set) var overview = HondaOverviewState.idle
  var overviewAvailable: Bool {
    busy && diagnostic && session.active && session.phase == .diagnosis && link != nil
  }
  private(set) var engine = SessionEngine.swift
  private(set) var clusterEnabled = false
  private(set) var cluster: ClusterDisplay?
  private var intended: UUID? { cluster?.device ?? policy.intended }
  var diagnostic = true {
    didSet {
      if diagnostic {
        engine = .swift
        clusterEnabled = false
      }
    }
  }

  func chooseCluster(_ enabled: Bool) {
    guard canStart, !diagnostic, !session.active, engine == .kmp else { return }
    clusterEnabled = enabled
  }

  func checkOverview() {
    guard overviewAvailable, overview == .idle, UIApplication.shared.applicationState == .active,
      let link
    else { return }
    overview = .checking
    arm(20) { controller in
      guard controller.overview == .checking else { return }
      controller.link?.cancelOverview()
      controller.overview = .failed(.timeout)
    }
    let started = link.startOverview { [weak self, weak link] result in
      guard let self, let link, self.link === link, self.overview == .checking else { return }
      self.deadline?.cancel()
      switch result {
      case .success(let value): self.overview = .finished(value)
      case .failure(let reason): self.overview = .failed(reason)
      }
    }
    if !started {
      deadline?.cancel()
      overview = .failed(.gatt)
    }
  }

  func chooseEngine(_ selection: SessionEngine) {
    guard canStart, !diagnostic, !session.active else { return }
    if selection != .kmp { clusterEnabled = false }
    engine = selection
  }

  private func prepareSelection(_ id: UUID) {
    let choice: SessionEngine = diagnostic ? .swift : engine
    // A stand test may resume only while this process holds the explicit choice.
    if choice == .kmp && clusterEnabled {
      let display = ClusterDisplay(device: id, feed: .shared, layout: .load())
      cluster = display
      session = Session(simulation: false, projection: display.projection)
    } else {
      cluster = nil
      session = choice.makeSession(simulation: false)
    }
    policy.select(id, diagnostic: diagnostic, engine: choice, persistIntent: cluster == nil)
  }

  private func clearIntent() {
    cluster = nil
    clusterEnabled = false
    policy.stop()
  }

  var known: Bool { policy.known != nil }
  var canStart: Bool { !busy && waitingForDisconnect == nil }
  static let restorationID = "com.opensab.ios.diag.central"

  func activate(restoring: Bool = false) {
    if central == nil {
      if restoring, policy.intended != nil {
        diagnostic = false
        engine = policy.engine
        session = engine.makeSession(simulation: false)
        retry = true
        busy = true
        state = "Verbindung wiederherstellen"
      } else {
        policy.stop()
      }
      central = CBCentralManager(
        delegate: self, queue: .main,
        options: [
          CBCentralManagerOptionRestoreIdentifierKey: Self.restorationID,
          CBCentralManagerOptionShowPowerAlertKey: false,
        ])
    }
  }
  func scan(all: Bool) {
    guard canStart, UIApplication.shared.applicationState == .active else { return }
    session = Session(simulation: false)
    candidates = []
    search = all
    activate()
    refresh()
  }
  private func refresh() {
    guard let central else { return }
    switch central.state {
    case .resetting:
      waitingForDisconnect = nil
      if busy { dropped(.lost) }
      stopScan()
      permission = "Bluetooth startet neu"
      return
    case .unknown:
      permission = "Bluetooth wird vorbereitet"
      return
    case .poweredOn: permission = "Erlaubt · Bluetooth an"
    default:
      let reason: LinkFailure = central.state == .unauthorized ? .denied : .bluetooth
      permission = central.state == .unsupported ? "Bluetooth nicht unterstützt" : reason.rawValue
      search = nil
      scanning = false
      waitingForDisconnect = nil
      candidates = []
      if busy { dropped(reason) } else { state = permission }
      return
    }
    if let peers = restored {
      restored = nil
      central.stopScan()
      for peer in peers {
        if peer === device { continue }
        if policy.intended == peer.identifier && device == nil {
          diagnostic = false
          connect(peer)
        } else {
          central.cancelPeripheralConnection(peer)
        }
      }
    }
    if retry, device == nil, let id = intended {
      retry = false
      diagnostic = false
      reconnect(id)
    } else if let all = search, !scanning, UIApplication.shared.applicationState == .active {
      scanning = true
      state = all ? "Suche ohne Filter · 12 s" : "Suche SAB-Dienste · 12 s"
      let services = Service.allCases.filter { $0 != .firmware }.map { CBUUID(string: $0.rawValue) }
      central.scanForPeripherals(withServices: all ? nil : services, options: nil)
      arm(12) { $0.stopScan() }
    }
  }
  private func arm(_ seconds: Int, _ action: @escaping @MainActor (BluetoothController) -> Void) {
    deadline?.cancel()
    deadline = Task { [weak self] in
      do { try await Task.sleep(for: .seconds(seconds)) } catch { return }
      if let self, !Task.isCancelled { action(self) }
    }
  }
  func stopScan() {
    guard search != nil || scanning else { return }
    deadline?.cancel()
    if central?.state == .poweredOn { central?.stopScan() }
    search = nil
    scanning = false
    state = candidates.isEmpty ? "Kein Treffer · bei Bedarf ohne Filter suchen" : "Gerät auswählen"
  }
  func select(_ peer: CBPeripheral) {
    guard canStart, candidates.contains(where: { $0 === peer }), central?.state == .poweredOn else {
      return
    }
    stopScan()
    prepareSelection(peer.identifier)
    connect(peer)
  }
  func useKnown() {
    guard canStart, let id = policy.known else { return }
    guard central?.state == .poweredOn else {
      state = permission
      return
    }
    stopScan()
    prepareSelection(id)
    reconnect(id)
  }
  private func reconnect(_ id: UUID) {
    guard let peer = central?.retrievePeripherals(withIdentifiers: [id]).first else {
      clearIntent()
      engine = .swift
      busy = false
      state = "Gerät nicht verfügbar · erneut suchen"
      session.connectionFailed(.missing)
      return
    }
    connect(peer)
  }
  private func connect(_ peer: CBPeripheral) {
    candidates = []
    device = peer
    busy = true
    retry = false
    SessionHistory.shared.begin(session: session)
    session.connectingToDevice()
    state = "Verbindung wird aufgebaut"
    arm(30) { $0.abort(.timeout) }
    switch peer.state {
    case .connected: inspect(peer)
    case .connecting: break
    default: central?.connect(peer)
    }
  }
  private func inspect(_ peer: CBPeripheral) {
    guard device === peer, link == nil else { return }
    state = "Dienste werden geprüft"
    arm(20) { $0.abort(.timeout) }
    let transport = CoreBluetoothTransport(peer, diagnostic: diagnostic)
    link = transport
    transport.discovered = { [weak self, weak transport] result in
      guard let self, let transport, self.link === transport else { return }
      self.deadline?.cancel()
      switch result {
      case .failure(let reason): self.abort(reason)
      case .success(let profile):
        self.state = "Verbunden"
        self.session.onEnd = { [weak self] cause in self?.ended(cause) }
        self.session.onHondaMenuChange = { [weak self] active in
          if let cluster = self?.cluster {
            cluster.inHondaMenu = active
          } else {
            self?.policy.setHondaMenu(active)
          }
        }
        self.session.begin(
          transport, profile: profile, vault: KeychainStore(peer.identifier),
          diagnostic: self.diagnostic,
          resumeInHondaMenu: self.cluster?.inHondaMenu ?? self.policy.inHondaMenu)
      }
    }
    transport.discover()
  }
  private func ended(_ cause: LinkFailure?) {
    SessionHistory.shared.record(session: session, diagnostic: diagnostic)
    overview = .idle
    mediaDiagnostics.disconnected()
    onSessionEnd?()
    deadline?.cancel()
    link?.close()
    link = nil
    let peer = device
    device = nil
    if let peer, peer.state != .disconnected, central?.state == .poweredOn {
      waitingForDisconnect = peer
      central?.cancelPeripheralConnection(peer)
    }
    if cause == .lost || cause == .bluetooth, intended != nil {
      retry = true
      busy = true
      state = "Unterbrochen · warte auf Wiederverbindung"
      if central?.state == .poweredOn && waitingForDisconnect == nil {
        refresh()
      }
    } else {
      clearIntent()
      retry = false
      busy = false
      state = cause?.rawValue ?? "Getrennt"
      engine = .swift
    }
  }
  private func abort(_ cause: LinkFailure) {
    clearIntent()
    dropped(cause)
  }
  private func dropped(_ cause: LinkFailure) {
    if session.active {
      link?.receive?(.failure(cause))
    } else {
      session.connectionFailed(cause)
      ended(cause)
    }
  }
  func stop() {
    stopScan()
    clearIntent()
    retry = false
    deadline?.cancel()
    if session.active {
      session.stop()
    } else {
      if busy { session.cancelConnection() }
      ended(nil)
    }
    diagnostic = true
    candidates = []
  }
  func centralManagerDidUpdateState(_ central: CBCentralManager) { refresh() }
  func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
    restored = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []
    retry = policy.intended != nil && device == nil
    refresh()
  }
  func centralManager(
    _ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
    advertisementData: [String: Any], rssi _: NSNumber
  ) {
    guard scanning, !candidates.contains(where: { $0.identifier == peripheral.identifier }) else {
      return
    }
    candidates.append(peripheral)
  }
  func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
    if peripheral === device {
      inspect(peripheral)
    } else {
      central.cancelPeripheralConnection(peripheral)
    }
  }
  func centralManager(
    _ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?
  ) {
    if peripheral === waitingForDisconnect {
      waitingForDisconnect = nil
      if retry { refresh() }
      return
    }
    if peripheral === device { abort(.mapped(error, fallback: .missing)) }
  }
  func centralManager(
    _ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?
  ) {
    if peripheral === waitingForDisconnect {
      waitingForDisconnect = nil
      if retry { refresh() }
      return
    }
    if peripheral === device {
      let cause = LinkFailure.mapped(error, fallback: .lost)
      dropped(cause == .timeout ? .lost : cause)
    }
  }
}
