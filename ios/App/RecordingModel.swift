import Foundation
import Observation

@MainActor @Observable final class RecordingModel {
  enum Phase {
    case idle, recording, paused, reconnecting, saving, saveFailed, recovering, recoveryFailed
  }

  private enum Request {
    case manual, resume, enableAutomatic, connected
  }

  static let preference = "recording.automatic"
  static let graceSeconds: TimeInterval = 30
  private let gps: any RecordingGPS
  private let preferences: UserDefaults
  private let store: RideStore
  let maintenance: MaintenanceStore
  private(set) var assigned: MaintenanceBike?
  private var credit: (ride: UUID, meters: Double, bike: MaintenanceBike)?
  private(set) var creditError: String?
  private let now: () -> Date
  private let grace: TimeInterval
  private let staleAfter: Duration
  @ObservationIgnored private var timeout: Task<Void, Never>?
  @ObservationIgnored private var signalTimer: Task<Void, Never>?
  @ObservationIgnored private var samples: [RecordingCheckpoint.Sample] = []
  @ObservationIgnored private var checkpointCount = 0
  @ObservationIgnored private var rideID = UUID()
  @ObservationIgnored private var checkpointTimer: Task<Void, Never>?
  private(set) var restored = false
  private(set) var checkpointWarning: String?
  // Only for continuity and speed checks. Sub-threshold fixes never enter the ride.
  @ObservationIgnored private var lastFix: GPXPoint?
  private var foreground = false
  private var request: Request?
  private var startTime = Date.distantPast
  private var segmentStart = Date.distantPast
  private(set) var deadline: Date?
  private(set) var automatic: Bool
  private(set) var automaticRide = false
  private(set) var connected = false
  private(set) var phase: Phase = .idle
  private(set) var count = 0
  private(set) var meters = 0.0
  private(set) var accuracy: Double?
  private(set) var savedID: UUID?
  private(set) var message: String?

  var active: Bool { phase != .idle }
  var pending: Bool { request != nil }
  var status: String {
    if request != nil {
      if !foreground { return "Zum Start App öffnen" }
      return "Standortzugriff bestätigen"
    }
    switch phase {
    case .idle: return automatic ? "Automatik bereit" : "Aus"
    case .recording: return accuracy == nil ? "Warte auf GPS" : "Aufzeichnung läuft"
    case .paused: return restored ? "Fahrt unterbrochen" : "Pausiert"
    case .reconnecting: return "Warte auf Motorrad"
    case .saving: return "Wird gespeichert"
    case .saveFailed: return "Fahrt ungesichert"
    case .recovering: return "Prüfe unterbrochene Fahrt"
    case .recoveryFailed: return "Zwischenstand prüfen"
    }
  }

  init(
    gps: any RecordingGPS = RecordingLocation(),
    preferences: UserDefaults = AppData.preferences, store: RideStore = RideStore(),
    maintenance: MaintenanceStore = .shared, now: @escaping () -> Date = { Date() },
    grace: TimeInterval = RecordingModel.graceSeconds,
    staleAfter: Duration = .seconds(15)
  ) {
    self.gps = gps
    self.preferences = preferences
    self.store = store
    self.maintenance = maintenance
    self.now = now
    self.grace = grace
    self.staleAfter = staleAfter
    automatic = preferences.bool(forKey: Self.preference)
    gps.handler = { [weak self] event in self?.receive(event) }
    if store.checkpoint.needsRecovery { recover() }
  }

  func recover() {
    guard phase == .idle || phase == .recoveryFailed else { return }
    phase = .recovering
    message = nil
    Task {
      do {
        guard let (draft, committed) = try await store.interruptedRecording() else {
          recoveryComplete()
          return
        }
        if committed {
          savedID = draft.id
          message = "Die unterbrochene Fahrt ist bereits im Fahrtenbuch."
          if let bike = draft.assigned {
            credit = (draft.id, draft.meters, bike)
            retryCredit()
          }
          try store.checkpoint.remove()
          recoveryComplete()
          return
        }
        rideID = draft.id
        startTime = draft.start
        automaticRide = draft.automatic
        assigned = draft.assigned
        samples = draft.samples
        checkpointCount = samples.count
        count = samples.count
        meters = draft.meters
        phase = .paused
        restored = true
        message =
          "Lokaler Zwischenstand vom " + startTime.formatted(date: .abbreviated, time: .shortened)
          + ". GPS bleibt aus. Beim Fortsetzen beginnt ein neuer Abschnitt."
      } catch {
        phase = .recoveryFailed
        message =
          "Der Zwischenstand konnte nicht geprüft werden. Entsperre das iPhone und versuche es erneut oder lösche den Zwischenstand."
      }
    }
  }

  private func recoveryComplete() {
    phase = .idle
    // A verified connection can arrive during the off-main lookup. Only a
    // previously enabled automatic recorder may act on it, never a draft.
    if automatic && connected {
      request = .connected
      processRequest()
    }
  }

  private func writeCheckpoint() {
    checkpointTimer?.cancel()
    checkpointTimer = nil
    guard samples.count > checkpointCount else { return }
    do {
      try store.checkpoint.save(
        id: rideID, start: startTime, automatic: automaticRide,
        assigned: assigned, samples: samples, since: checkpointCount)
      checkpointCount = samples.count
      checkpointWarning = nil
    } catch {
      checkpointWarning =
        "Der Zwischenstand ist nicht aktuell. Bitte prüfe den freien Speicherplatz."
    }
  }

  private func scheduleCheckpoint() {
    if count <= 2 || count.isMultiple(of: 8) {
      writeCheckpoint()
    } else if checkpointTimer == nil {
      checkpointTimer = Task { [weak self] in
        do { try await Task.sleep(for: .seconds(10)) } catch { return }
        self?.writeCheckpoint()
      }
    }
  }

  func foregroundChanged(_ value: Bool) {
    foreground = value
    if !value && phase == .recording { writeCheckpoint() }
    guard value else { return }
    if maintenance.unreadable { maintenance.reload() }
    if credit != nil { retryCredit() }
    checkDeadline()
    if phase == .recording && gps.permission != .allowed { permissionLost() }
    processRequest()
  }

  func assign(_ id: UUID?) {
    guard !active, !pending, credit == nil else { return }
    assigned = maintenance.unreadable ? nil : maintenance.bikes.first { $0.id == id }
    assigned?.history = nil
    assigned?.statisticsRides = nil
  }

  func retryCredit() {
    guard let credit else { return }
    do {
      try maintenance.credit(ride: credit.ride, meters: credit.meters, assigned: credit.bike)
      message = "Fahrt gespeichert. GPS-Distanz für \(credit.bike.name) angerechnet."
      dismissCredit()
    } catch {
      let meters = credit.meters.formatted(.number.precision(.fractionLength(1)))
      creditError =
        "Fahrt gespeichert. \(meters) m für \(credit.bike.name) fehlen in der Wartung. "
        + error.localizedDescription
    }
  }

  func dismissCredit() {
    credit = nil
    creditError = nil
  }

  func connectionChanged(_ value: Bool) {
    guard connected != value else { return }
    checkDeadline()
    connected = value
    guard automatic else { return }
    if value {
      if phase == .saving { reconnectAfterSave = true }
      if phase == .idle || phase == .reconnecting {
        cancelDeadline()
        if request == nil {
          request = .connected
          processRequest()
        }
      }
    } else {
      if request == .connected { request = nil }
      guard automaticRide, phase == .recording || phase == .reconnecting else { return }
      stopUpdates()
      phase = .reconnecting
      deadline = now().addingTimeInterval(grace)
      timeout = Task { [weak self, grace] in
        do { try await Task.sleep(for: .seconds(grace)) } catch { return }
        self?.finish()
      }
    }
  }

  private func checkDeadline() {
    // Background execution can be suspended during this interval.
    if let deadline, now() >= deadline { finish() }
  }

  private func cancelDeadline() {
    timeout?.cancel()
    timeout = nil
    deadline = nil
  }

  func setAutomatic(_ enabled: Bool) {
    if enabled {
      guard !automatic, !active else { return }
      askForLocation(.enableAutomatic)
    } else {
      guard automatic else { return }
      setPreference(false)
      if request == .connected { request = nil }
      if automaticRide && (phase == .recording || phase == .reconnecting || phase == .paused) {
        pause()
        message =
          "Automatik aus. Du kannst diese Fahrt speichern, verwerfen oder manuell fortsetzen."
      }
    }
  }

  private func setPreference(_ value: Bool) {
    automatic = value
    preferences.set(value, forKey: Self.preference)
  }

  func start() {
    guard !active else { return }
    askForLocation(.manual)
  }

  func resume() {
    guard phase == .paused, count < GPXReader.maxPoints else { return }
    askForLocation(.resume)
  }

  private func askForLocation(_ intent: Request) {
    guard foreground, request == nil else { return }
    message = nil
    request = intent
    if gps.permission == .unknown {
      gps.request()
    } else {
      processRequest()
    }
  }

  func cancelRequest() {
    request = nil
    if phase == .reconnecting { pause() }
  }

  private func processRequest() {
    guard foreground, let pending = request else { return }
    switch gps.permission {
    case .allowed: break
    case .unknown where pending != .connected: return
    default:
      permissionLost()
      return
    }
    request = nil
    message = nil
    if pending == .enableAutomatic {
      setPreference(true)
      guard connected else { return }
    }
    if pending != .resume {
      automaticRide = pending != .manual
    } else if !automatic || !connected {
      automaticRide = false
    }
    if phase == .idle { startTime = now() }
    segmentStart = now()
    restored = false
    phase = .recording
    gps.start()
  }

  private func permissionLost() {
    request = nil
    if phase == .recording || phase == .reconnecting { pause() }
    if automatic { setPreference(false) }
    message =
      "Bitte in den iOS-Einstellungen für OpenSAB den genauen Standort beim Verwenden erlauben. Die Automatik ist aus."
  }

  func pause() {
    guard phase == .recording || phase == .reconnecting else { return }
    request = nil
    cancelDeadline()
    stopUpdates()
    phase = .paused
  }

  private func stopUpdates() {
    signalTimer?.cancel()
    signalTimer = nil
    lastFix = nil
    accuracy = nil
    if phase == .recording {
      gps.stop()
      writeCheckpoint()
    }
  }

  private func receive(_ event: RecordingEvent) {
    if case .permissionChanged = event {
      if phase == .recording && gps.permission != .allowed { permissionLost() }
      processRequest()
      return
    }
    guard phase == .recording else { return }
    switch event {
    case .point(let point, let horizontal):
      guard point.isValid, let time = point.time, time >= segmentStart,
        (0...15).contains(now().timeIntervalSince(time)), (0...40).contains(horizontal)
      else { return }
      var startsSegment = lastFix == nil
      if let lastFix, let priorTime = lastFix.time {
        let elapsed = time.timeIntervalSince(priorTime)
        guard elapsed > 0, lastFix.leg(to: point).meters <= elapsed * 100 + horizontal
        else { return }
        receivedFix(point, horizontal)
        if elapsed > 30 {
          startsSegment = true
        } else if let previous = samples.last?.point {
          let distance = previous.leg(to: point).meters
          guard distance >= max(5, horizontal / 2) else { return }
          meters += distance
        }
      } else {
        receivedFix(point, horizontal)
      }
      samples.append(.init(point: point, startsSegment: startsSegment))
      count += 1
      scheduleCheckpoint()
      if count >= GPXReader.maxPoints { finish() }
    case .unavailable: accuracy = nil
    case .failed:
      pause()
      message =
        "GPS ausgefallen. Standortzugriff prüfen und die Fahrt manuell fortsetzen oder speichern."
    case .permissionChanged: break
    }
  }

  private func receivedFix(_ point: GPXPoint, _ horizontal: Double) {
    lastFix = point
    accuracy = horizontal
    signalTimer?.cancel()
    signalTimer = Task { [weak self, staleAfter] in
      do { try await Task.sleep(for: staleAfter) } catch { return }
      self?.accuracy = nil
    }
  }

  func discard() {
    guard active, phase != .saving, phase != .recovering else { return }
    let removingUnreadable = phase == .recoveryFailed
    pause()
    do {
      try store.checkpoint.remove()
    } catch {
      message = "Der Zwischenstand konnte nicht gelöscht werden. Bitte erneut versuchen."
      return
    }
    clear()
    message = removingUnreadable ? "Zwischenstand gelöscht." : "Aufzeichnung verworfen."
  }

  private func clear() {
    request = nil
    cancelDeadline()
    stopUpdates()
    checkpointTimer?.cancel()
    checkpointTimer = nil
    checkpointCount = 0
    checkpointWarning = nil
    rideID = UUID()
    restored = false
    samples.removeAll()
    count = 0
    meters = 0
    phase = .idle
    assigned = nil
    automaticRide = false
  }

  func finish() {
    guard active, phase != .saving, phase != .recovering, phase != .recoveryFailed else { return }
    if phase != .saveFailed { pause() }
    request = nil
    guard meters > 0 else {
      if restored {
        message = "Noch keine Strecke. Setze die Fahrt fort oder verwirf den Zwischenstand."
        return
      }
      discard()
      guard !active else { return }
      message =
        "Keine Fahrt gespeichert. Es fehlen zwei unterschiedliche GPS-Punkte in einem Abschnitt."
      return
    }
    phase = .saving
    writeCheckpoint()
    message = nil
    let label = automaticRide ? "GPS · Automatik" : "GPS · Manuell"
    let name = label + " · " + startTime.formatted(date: .abbreviated, time: .shortened)
    let source = GPXSource(name: name, segments: RecordingCheckpoint.Sample.segments(samples))
    Task {
      do {
        let id = try await store.saveRecording(source, id: rideID)
        savedID = id
        if let assigned { credit = (id, meters, assigned) }
        let atLimit = count >= GPXReader.maxPoints
        clear()
        message = (atLimit ? "Punktlimit erreicht. " : "") + "Fahrt im Fahrtenbuch gespeichert."
        if credit?.ride == id { retryCredit() }
        do {
          try store.checkpoint.remove()
        } catch {
          phase = .recoveryFailed
          message = "Fahrt gespeichert. Der Zwischenstand konnte nicht gelöscht werden."
          reconnectAfterSave = false
          return
        }
        if automatic && connected && reconnectAfterSave {
          request = .connected
          processRequest()
        }
      } catch {
        phase = .saveFailed
        message =
          "Die Fahrt bleibt im Arbeitsspeicher. Bitte iPhone entsperren, Speicherplatz prüfen und erneut sichern."
      }
      reconnectAfterSave = false
    }
  }

  private var reconnectAfterSave = false
}
