import Foundation
import Observation

#if os(iOS)
  import AVFAudio
#endif

/// Volatile identity distinguishes two headsets with the same advertised name.
struct HelmetRoute: Equatable {
  enum Kind: String {
    case speaker = "iPhone-Lautsprecher"
    case receiver = "iPhone-Hörer"
    case bluetooth = "Bluetooth-Audio"
    case wired = "Kopfhörer"
    case airPlay = "AirPlay"
    case external = "Externe Ausgabe"
  }

  let kind: Kind
  let name: String
  let id: String

  var label: String {
    switch kind {
    case .speaker, .receiver: return kind.rawValue
    default: return name.isEmpty ? kind.rawValue : "\(kind.rawValue) · \(name)"
    }
  }

  @MainActor static func current() -> HelmetRoute? {
    #if os(iOS)
      let outputs = AVAudioSession.sharedInstance().currentRoute.outputs
      guard outputs.count == 1, let port = outputs.first else { return nil }
      let kind: Kind =
        switch port.portType {
        case .bluetoothA2DP, .bluetoothLE, .bluetoothHFP: .bluetooth
        case .builtInSpeaker: .speaker
        case .builtInReceiver: .receiver
        case .headphones: .wired
        case .airPlay: .airPlay
        default: .external
        }
      return HelmetRoute(kind: kind, name: port.portName, id: port.uid)
    #else
      return nil
    #endif
  }
}

/// Speech is scoped to an active guidance view. The test only speaks its fixed phrase.
/// No media session, recording, output override or volume change is required.
@MainActor @Observable final class HelmetAudio {
  private let speech: CockpitSpeech
  private let readRoute: @MainActor () -> HelmetRoute?
  private(set) var route: HelmetRoute?
  private(set) var notice: String?
  private(set) var checking = false
  private var sampleID: UUID?
  var sampleRequested: Bool { sampleID != nil }
  private var foreground = false
  private var interrupted = false
  private var servicesLost = false
  @ObservationIgnored private var recent: (hint: GPXGuidance.Hint, time: ContinuousClock.Instant)?

  init(
    speech: CockpitSpeech = CockpitSpeech(),
    route: @escaping @MainActor () -> HelmetRoute? = HelmetRoute.current
  ) {
    self.speech = speech
    readRoute = route
  }

  var available: Bool { foreground && !interrupted && !servicesLost && route != nil }
  var enabled: Bool { speech.enabled }
  var status: String? {
    if servicesLost { return "Die Audioausgabe ist vorübergehend nicht verfügbar." }
    if interrupted { return "Die Audioausgabe ist unterbrochen." }
    if route == nil { return "Bitte im Kontrollzentrum eine einzelne Audioausgabe wählen." }
    return speech.error ?? notice
  }

  func setForeground(_ active: Bool) {
    foreground = active
    if active { refresh() } else { cancel("Sprachhinweise aus. Bei Bedarf erneut einschalten.") }
  }

  func reset() {
    setEnabled(false)
    checking = false
  }

  func refresh(previousOutputLost: Bool = false) {
    guard !servicesLost else { return }
    let current = readRoute()
    if previousOutputLost || current != route {
      cancel("Audioausgabe gewechselt. Prüfe das Ziel vor der nächsten Ansage.")
      route = current
    }
  }

  /// Some interruptions have no matching end event. Recovery is an explicit action.
  func recheck() {
    guard checking, foreground, !servicesLost else { return }
    interrupted = false
    notice = nil
    refresh()
  }

  func interruption(_ began: Bool) {
    interrupted = began
    if began { cancel("Audio unterbrochen. Bei Bedarf erneut einschalten.") } else { refresh() }
  }

  func mediaServices(lost: Bool) {
    servicesLost = lost
    interrupted = false
    cancel("Audio neu gestartet. Prüfe die Ausgabe erneut.")
    speech.reset()
    route = nil
    if !lost { refresh() }
  }

  func setEnabled(_ on: Bool) {
    if on {
      guard !checking, verified() else { return }
    }
    notice = nil
    speech.enabled = on
    recent = nil
    sampleID = nil
  }

  func setChecking(_ visible: Bool) {
    checking = visible
    stopTest()
    if visible { refresh() }
  }

  func test() {
    guard checking, verified() else { return }
    notice = nil
    let id = UUID()
    sampleID = id
    speech.preview { [weak self] in
      guard self?.sampleID == id else { return }
      self?.sampleID = nil
    }
  }

  func stopTest() {
    speech.stop()
    sampleID = nil
  }

  /// No queue. Re-evaluate the current hint for each event or explicit tap.
  /// GPS jitter around the 70 m threshold must not oscillate between two prompts.
  func guide(
    _ hint: GPXGuidance.Hint?, repeatNow: Bool = false,
    now: ContinuousClock.Instant = .now
  ) {
    guard enabled, !checking, verified() else { return }
    guard let hint else {
      recent = nil
      speech.stop()
      return
    }
    if !repeatNow, let recent {
      let elapsed = recent.time.duration(to: now)
      if hint.identity == recent.hint.identity {
        if hint.near == recent.hint.near || (recent.hint.near && elapsed < .seconds(8)) {
          return
        }
      } else if hint.identity == "follow", elapsed < .seconds(3) {
        // Avoid talking over a just-announced maneuver with a generic all-clear.
        // Cancel obsolete speech but never queue a delayed instruction.
        speech.stop()
        return
      }
    }
    recent = (hint, now)
    speech.announce(hint.text, volume: 8)
  }

  func announce(_ cue: String?) {
    guide(cue.map { GPXGuidance.Hint($0) }, repeatNow: true)
  }

  /// A route change may be queued on the main run loop at the moment of a tap.
  private func verified() -> Bool {
    let shown = route
    refresh()
    guard shown == route else {
      notice = "Audioausgabe gewechselt. Bitte das neue Ziel prüfen."
      return false
    }
    return available
  }

  private func cancel(_ reason: String) {
    guard enabled || sampleRequested else { return }
    setEnabled(false)
    notice = reason
  }
}
