import Foundation
import Observation

@MainActor @Observable final class GPXGuidance {
  private let original: GPXRoute
  private(set) var route: GPXRoute
  private(set) var reversed = false
  var useTurns = false { didSet { onGuidanceChange?() } }
  private var plan: TourPlan?
  private var checkedPlan = false
  private(set) var planIssue: String?
  private(set) var schedule: TourSchedule?
  var estimate: TourSchedule.Estimate? {
    guard !paused, position != nil, let state, state.phase == .onTrack else { return nil }
    return schedule?.estimate(at: state.match)
  }
  private let bookmarks: TourProgressStore?
  private(set) var saved: TrackMatch?
  private(set) var hasProgress = false
  private(set) var progressIssue: String?
  private var pendingMark: TrackMatch?
  @ObservationIgnored var onGuidanceChange: (() -> Void)?
  var background = false {
    didSet {
      guard oldValue != background else { return }
      if live && locating { (gps as? RecordingLocation)?.setBackground(background) }
      onGuidanceChange?()
    }
  }
  private var matcher: TrackMatcher
  private let gps: any RecordingGPS
  private let router: any RoadRouting
  private let now: () -> Date
  @ObservationIgnored private var timeout: Task<Void, Never>?
  @ObservationIgnored private var lookup: Task<Void, Never>?
  private(set) var position: GPXPoint?
  private(set) var choices: [TrackMatch] = []
  private(set) var start: TrackMatch?
  private(set) var live = false
  private(set) var locating = false
  private(set) var paused = false
  private(set) var joining = false
  private(set) var signal: String?
  private(set) var road: RoadApproach?
  private(set) var retryApproach = false
  private var foreground = false
  let routeWeather: RouteWeather

  func requestWeather() {
    guard foreground, let weatherMatch else { return }
    let date = now()
    let points = RouteWeather.points(
      route: route, from: weatherMatch, schedule: schedule, now: date)
    routeWeather.refresh(points, now: date)
  }

  private func advanceWeather(from old: TrackMatch?) {
    guard let weatherMatch else {
      if routeWeather.requested != nil { routeWeather.clear() }
      return
    }
    if let old, old.index < weatherMatch.index,
      route.legs[(old.index + 1)...weatherMatch.index].contains(where: { $0.startsSegment })
    {
      routeWeather.clear()
    }
    if live && foreground && routeWeather.due(at: now()) { requestWeather() }
  }

  func allowRetry(_ value: Bool) {
    retryApproach = value && foreground && live && locating && target != nil && road != nil
  }

  func setForeground(_ active: Bool) {
    foreground = active
    if !active {
      retryApproach = false
      routeWeather.cancel()
    }
  }
  private(set) var routing = false
  private(set) var error: String?
  private var accuracy = 5.0
  private var course: Double?
  private var lastTime: Date?
  var state: TrackState? { start == nil ? nil : matcher.state }
  var target: TrackMatch? { state?.rejoin }

  /// A north-referenced bearing to the selected point. Never an instruction
  /// to ride a straight line or an estimate of street distance.
  var returnBearing: String? {
    guard !paused, road == nil, let position, let target else { return nil }
    let direct = position.leg(to: target.point)
    guard direct.meters > max(10, accuracy), abs(position.lat) < 90 else { return nil }
    return GPXModel.compass(direct.bearing).name
  }

  init(
    route: GPXRoute, gps: any RecordingGPS = RecordingLocation(background: false),
    router: any RoadRouting = AppleRoadRouting(), now: @escaping () -> Date = Date.init,
    progressFile: URL? = nil, weatherClient: WeatherClient = WeatherClient()
  ) {
    routeWeather = RouteWeather(client: weatherClient)
    original = route
    self.route = route
    bookmarks = (progressFile ?? route.storedFile).map { TourProgressStore(route: route, file: $0) }
    self.gps = gps
    self.router = router
    self.now = now
    matcher = TrackMatcher(route: route)
  }

  func at(_ meters: Double) -> TrackMatch { matcher.match(at: meters) }
  func nearest(_ point: GPXPoint) -> TrackMatch? {
    matcher.candidates(near: point, limit: 1).first
  }

  func demo() {
    stop()
    loadProgress()
    // Start partway along the tour, so the suggested entry is distinct from the start.
    receive(at(route.length * 0.35).point, accuracy: 5)
  }

  func simulate(_ point: GPXPoint) {
    guard !live else { return }
    receive(point, accuracy: 5)
  }

  func detour() {
    guard let position else { return }
    // Try several directions for straight north/south roads and dense tracks.
    for delta in [0.003, 0.01, 0.05, 0.2] {
      for sign in [1.0, -1.0] {
        let lat = min(90, max(-90, position.lat + delta * sign))
        let lon = (position.lon + delta / max(0.01, cos(position.lat * .pi / 180))).remainder(
          dividingBy: 360)
        for candidate in [
          GPXPoint(lat: lat, lon: position.lon), GPXPoint(lat: position.lat, lon: lon),
          GPXPoint(lat: lat, lon: lon),
        ] {
          if let nearest = nearest(candidate), nearest.distance > 110 {
            simulate(candidate)
            return
          }
        }
      }
    }
  }

  func useGPS() {
    stop()
    live = true
    loadProgress()
    activateGPS()
  }

  /// A draft from preparation takes precedence over the stored itinerary.
  /// Load only on navigation entry, never on a view redraw or a GPS fix.
  func prepareSchedule(_ draft: TourPlan? = nil) {
    guard !checkedPlan, start == nil else { return }
    checkedPlan = true
    do {
      var candidate = draft
      if candidate == nil, let file = original.storedFile {
        candidate = try TourPlanStore(route: original, file: file).load()
      }
      guard let candidate else { return }
      guard candidate.isValid(on: original) else { throw GPXError.read }
      setReversed(candidate.reversed)
      plan = candidate
      updateSchedule()
    } catch {
      planIssue = "Tourplan nicht lesbar. Die Navigation ist ohne Zeitplan verfügbar."
    }
  }

  private func updateSchedule() {
    guard let plan else { return }
    schedule = TourSchedule(plan: plan, original: original, route: route, reversed: reversed)
  }

  func setReversed(_ value: Bool) {
    guard start == nil, value != reversed else { return }
    defer { onGuidanceChange?() }
    do {
      route = value ? try original.reversedForGuidance() : original
    } catch {
      progressIssue = "Die Strecke konnte nicht umgekehrt werden."
      return
    }
    reversed = value
    useTurns = false
    updateSchedule()
    matcher = TrackMatcher(route: route)
    clearRoad()
    if live || position != nil { loadProgress() }
    if let position { receive(position, accuracy: accuracy) }
  }

  private func loadProgress() {
    progressIssue = nil
    saved = nil
    do {
      saved = try bookmarks?.load(reversed: reversed, live: live, matcher: matcher)
    } catch {
      progressIssue = "Der gespeicherte Fortschritt ist nicht lesbar."
    }
  }

  func continueTour() {
    guard start == nil, let saved else { return }
    begin(saved)
  }

  /// Also allow deleting GPS progress before requesting location permission.
  func refreshProgressStatus() {
    hasProgress = bookmarks?.hasProgress == true
  }

  func forgetAllProgress() {
    guard !live, position == nil else { return }
    do {
      try bookmarks?.removeAll()
      hasProgress = false
      progressIssue = nil
    } catch {
      progressIssue = "Der Fortschritt konnte nicht vollständig gelöscht werden."
    }
  }

  func forgetProgress() {
    pendingMark = nil
    do {
      try bookmarks?.save(nil, reversed: reversed, live: live)
      saved = nil
      progressIssue = nil
    } catch {
      progressIssue = "Der Fortschritt konnte nicht gelöscht werden."
    }
  }

  private func saveProgress() {
    guard let bookmarks, let pendingMark else { return }
    do {
      try bookmarks.save(pendingMark, reversed: reversed, live: live)
      saved = pendingMark
      self.pendingMark = nil
      progressIssue = nil
    } catch {
      progressIssue = "Der Fortschritt konnte nicht gesichert werden."
    }
  }

  func pause() {
    guard live, state?.phase != .arrived else { return }
    defer { onGuidanceChange?() }
    stopGPS()
    expire()
    paused = true
    signal = "Navigation pausiert"
  }

  func resume() {
    guard paused else { return }
    paused = false
    activateGPS()
    onGuidanceChange?()
  }

  private func activateGPS() {
    gps.handler = { [weak self] event in self?.event(event) }
    if gps.permission == .unknown {
      signal = "Standortzugriff bestätigen"
      gps.request()
    } else {
      authorize()
    }
  }

  private func authorize() {
    switch gps.permission {
    case .allowed:
      guard !locating else { return }
      signal = "Warte auf GPS …"
      locating = true
      (gps as? RecordingLocation)?.setBackground(background)
      gps.start()
    case .denied, .imprecise:
      stop()
      signal = "Aktiviere in den Einstellungen den genauen Standort für OpenSAB."
    case .unknown: break
    }
  }

  private func event(_ event: RecordingEvent) {
    guard live, !paused else { return }
    switch event {
    case .permissionChanged: authorize()
    case .failed:
      stop()
      signal = "Standort nicht verfügbar. Versuche es erneut."
    case .unavailable: if position == nil { signal = "Warte auf GPS …" }
    case .point(let point, let accuracy):
      guard locating, point.isValid, let time = point.time, time > (lastTime ?? .distantPast) else {
        return
      }
      let age = now().timeIntervalSince(time)
      guard (-2..<15).contains(age), (0...65).contains(accuracy) else {
        if position == nil { signal = "Warte auf ein genaueres GPS-Signal …" }
        return
      }
      lastTime = time
      signal = nil
      timeout?.cancel()
      timeout = Task { [weak self] in
        do { try await Task.sleep(for: .seconds(15 - age)) } catch { return }
        self?.expire()
      }
      receive(point, accuracy: accuracy)
    }
  }

  func expire() {
    guard live else { return }
    routeWeather.clear()
    defer { onGuidanceChange?() }
    saveProgress()
    position = nil
    course = nil
    choices = []
    clearRoad()
    signal = "GPS-Signal fehlt · Navigation pausiert"
  }

  private func receive(_ point: GPXPoint, accuracy: Double) {
    let oldMatch = weatherMatch
    defer {
      advanceWeather(from: oldMatch)
      onGuidanceChange?()
    }
    if let previous = position {
      let delta = previous.leg(to: point)
      if delta.meters >= max(10, accuracy) { course = delta.bearing }
    }
    self.accuracy = accuracy
    position = point
    guard start != nil else {
      choices = matcher.candidates(near: point, course: course)
      return
    }
    let old = target?.point
    let current = matcher.update(point, accuracy: accuracy, course: course)
    if current?.phase != .offTrack { joining = false }
    if old != target?.point { clearRoad() }
    if road?.follow(point, accuracy: accuracy) == false {
      let retry = retryApproach && foreground && target != nil
      clearRoad()
      if retry {
        directions()
      } else {
        error = "Anfahrt verlassen. Du kannst die Straßenroute neu berechnen."
      }
    }
    guard let current else { return }
    switch current.phase {
    case .onTrack:
      // Avoid rewriting on every fix. Flush smaller advances when pausing or leaving.
      guard bookmarks != nil else { return }
      pendingMark = current.match
      if let saved,
        abs(saved.meters - current.match.meters) < 50,
        saved.index == current.match.index || !route.legs[current.match.index].startsSegment
      {
        return
      }
      saveProgress()
    case .offTrack:
      // A chosen entry or return point is a destination, not confirmed progress.
      saveProgress()
    case .arrived:
      forgetProgress()
      stopGPS()
    }
  }

  func begin(_ entry: TrackMatch) {
    guard start == nil, let position, matcher.start(at: entry) else { return }
    clearRoad()
    start = entry
    joining = true
    receive(position, accuracy: accuracy)
  }

  func chooseAgain() {
    routeWeather.clear()
    defer { onGuidanceChange?() }
    saveProgress()
    pendingMark = nil
    clearRoad()
    start = nil
    joining = false
    background = false
    if live && !locating { useGPS() } else if let position { receive(position, accuracy: accuracy) }
  }

  func clearRoad() {
    retryApproach = false
    lookup?.cancel()
    lookup = nil
    routing = false
    road = nil
    error = nil
  }

  func directions() {
    guard live, locating, let from = position, let to = target?.point else { return }
    clearRoad()
    routing = true
    lookup = Task { [weak self, router] in
      defer { if !Task.isCancelled { self?.onGuidanceChange?() } }
      guard !Task.isCancelled else { return }
      do {
        var path = try await router.calculate(from: from, to: to)
        guard !Task.isCancelled, let self, self.target?.point == to, let fix = self.position else {
          return
        }
        self.routing = false
        if path.follow(fix, accuracy: self.accuracy) {
          self.road = path
        } else {
          self.error = "Anfahrt beginnt zu weit entfernt. Bitte neu berechnen."
        }
      } catch {
        guard !Task.isCancelled else { return }
        self?.routing = false
        self?.error =
          "Keine Straßenroute verfügbar. Prüfe das Netz oder wähle einen anderen Einstieg."
      }
    }
  }

  private func stopGPS() {
    timeout?.cancel()
    timeout = nil
    gps.handler = nil
    if locating {
      gps.stop()
      (gps as? RecordingLocation)?.setBackground(false)
    }
    locating = false
  }

  func stop() {
    routeWeather.clear()
    defer { onGuidanceChange?() }
    saveProgress()
    pendingMark = nil
    saved = nil
    stopGPS()
    clearRoad()
    start = nil
    choices = []
    position = nil
    lastTime = nil
    course = nil
    live = false
    background = false
    paused = false
    joining = false
    signal = nil
  }
}

extension GPXGuidance {
  struct Hint {
    let text: String
    let identity: String
    let near: Bool
    var key: String { identity + (near ? "-near" : "") }

    init(_ text: String, key: String? = nil, ahead: Double? = nil) {
      self.text = text
      // Repeat once near the turn. Adjacent turns may have identical text.
      identity = key ?? text
      near = (ahead ?? .infinity) <= 70
    }
  }

  var cue: String? { hint?.text }

  /// A planned break never interrupts a turn, a reroute or a gap warning.
  /// Its key survives distance updates, and no free-form name reaches the speaker.
  func spokenHint(compact: Bool, stops: Bool) -> Hint? {
    guard let hint = currentHint(includeBends: !compact) else { return nil }
    if hint.key == "follow" {
      if stops, let estimate, estimate.approaching, let stop = estimate.next,
        let ahead = estimate.ahead
      {
        return Hint("Geplanter Halt in " + GPXModel.distance(ahead), key: "stop-\(stop.number)")
      }
      return compact ? nil : hint
    }
    return hint
  }

  var hasTurns: Bool { original.source.markers?.contains { $0.turn != nil } == true }

  private func nextMarker(turn: Bool) -> GPXMarker? {
    guard !paused, position != nil, let state, state.phase == .onTrack,
      let marker = route.source.markers?.first(where: {
        ($0.turn != nil) == turn && $0.leg >= state.match.index
          && $0.meters(on: route) > state.match.meters + 0.1
      })
    else { return nil }
    let distance = marker.meters(on: route) - state.match.meters
    guard distance <= (turn ? 500 : 1_000),
      !route.legs[(state.match.index + 1)..<(marker.leg + 1)].contains(where: { $0.startsSegment })
    else { return nil }
    return marker
  }

  var place: String? {
    guard let marker = nextMarker(turn: false), let label = marker.label, let state else {
      return nil
    }
    return label + " · " + GPXModel.distance(marker.meters(on: route) - state.match.meters)
  }

  /// Private names remain in the phone view. The cue is a fixed vocabulary.
  var maneuver: GPXMarker? {
    guard useTurns, !reversed else { return nil }
    return nextMarker(turn: true)
  }

  /// Only describe changes of the line unless a turn was explicitly supplied and enabled.
  var hint: Hint? { currentHint(includeBends: true) }

  // Compact speech still looks past a muted bend for an approaching gap or finish.
  private func currentHint(includeBends: Bool) -> Hint? {
    guard position != nil, let state else { return nil }
    switch state.phase {
    case .arrived: return Hint("Ziel erreicht")
    case .offTrack:
      if let road {
        if let distance = road.distanceToStart {
          return Hint(
            "Zum Straßenstart · \(GPXModel.distance(distance)) Luftlinie", key: "approach")
        }
        if road.remaining <= 12 {
          return Hint("Ende der Straßenroute · GPX-Punkt noch nicht erreicht")
        }
        guard let step = road.next, let ahead = road.upcoming else {
          return Hint("Der Straßenroute folgen")
        }
        let text = ahead > 12 ? "In \(GPXModel.distance(ahead)) · \(step.text)" : step.text
        return Hint(text, key: "road-\(step.meters)-\(step.text)", ahead: ahead)
      }
      return Hint(joining ? "Zum Einstieg" : "Zurück zur Strecke")
    case .onTrack:
      let match = state.match
      if let marker = maneuver, let turn = marker.turn {
        let ahead = marker.meters(on: route) - match.meters
        let text = turn.description + " in " + GPXModel.distance(ahead)
        return Hint(text, key: "gpx-turn-\(marker.leg)", ahead: ahead)
      }
      let legs = route.legs
      for i in (match.index + 1)..<legs.count {
        let leg = legs[i]
        let ahead = max(0, leg.start - match.meters)
        if ahead > 500 { break }
        let distance = GPXModel.distance(ahead)
        if leg.startsSegment {
          return Hint("GPX-Lücke in \(distance)", key: "gap-\(i)", ahead: ahead)
        }
        let turn = (leg.bearing - match.bearing).remainder(dividingBy: 360)
        if includeBends && abs(turn) >= 35 {
          let direction = abs(turn) > 155 ? "Kehre" : turn > 0 ? "Rechtskurve" : "Linkskurve"
          return Hint("\(direction) in \(distance)", key: "bend-\(i)", ahead: ahead)
        }
      }
      let remaining = route.length - match.meters
      if remaining <= 500 {
        return Hint("Ziel in \(GPXModel.distance(remaining))", key: "end", ahead: remaining)
      }
      return Hint("Strecke folgen · \(GPXModel.compass(match.bearing).abbreviation)", key: "follow")
    }
  }
}
