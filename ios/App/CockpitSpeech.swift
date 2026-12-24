import AVFAudio
import Foundation
import Observation

@MainActor
protocol CockpitSpeaker {
  func speak(_ text: String, volume: Float) -> Bool
  func preview(_ text: String, completion: @escaping @MainActor () -> Void) -> Bool
  func stop()
  func reset()
}

extension CockpitSpeaker {
  func preview(_ text: String, completion: @escaping @MainActor () -> Void) -> Bool {
    speak(text, volume: 0.8)
  }

  func reset() { stop() }
}

@MainActor @Observable final class CockpitSpeech {
  static let phrase = "OpenSAB. Das ist eine Testansage."
  private let speaker: any CockpitSpeaker
  private(set) var error: String?
  var enabled = false {
    didSet { if !enabled { stop() } }
  }

  init(speaker: any CockpitSpeaker = LocalGermanSpeaker()) {
    self.speaker = speaker
  }

  func announce(_ text: String, volume: Int) {
    guard enabled else { return }
    play(text, volume: volume)
  }

  func preview(completion: @escaping @MainActor () -> Void) {
    stop()
    if !speaker.preview(Self.phrase, completion: completion) {
      error = "Auf diesem Gerät ist keine deutsche Systemstimme verfügbar."
      completion()
    }
  }

  func reset() {
    enabled = false
    speaker.reset()
  }

  private func play(_ text: String, volume: Int) {
    stop()
    let message = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard volume > 0, !message.isEmpty else { return }
    if !speaker.speak(message, volume: Float(min(10, volume)) / 10) {
      error = "Auf diesem Gerät ist keine deutsche Systemstimme verfügbar."
    }
  }

  func stop() {
    speaker.stop()
    error = nil
  }
}

@MainActor
private final class LocalGermanSpeaker: NSObject, CockpitSpeaker, AVSpeechSynthesizerDelegate {
  private var sample: (id: ObjectIdentifier, completion: @MainActor () -> Void)?
  private var synthesizer: AVSpeechSynthesizer?

  func speak(_ text: String, volume: Float) -> Bool {
    enqueue(text, volume: volume, completion: nil)
  }

  func preview(_ text: String, completion: @escaping @MainActor () -> Void) -> Bool {
    enqueue(text, volume: 0.8, completion: completion)
  }

  private func enqueue(_ text: String, volume: Float, completion: (@MainActor () -> Void)?) -> Bool
  {
    // Limit speech to installed system voices. Never fall back to a speech provider extension.
    let voices = AVSpeechSynthesisVoice.speechVoices().filter {
      $0.identifier.hasPrefix("com.apple.") && $0.language.hasPrefix("de-")
        && $0.voiceTraits.isEmpty
    }
    guard
      let voice = voices.first(where: { $0.language == "de-DE" && $0.quality == .default })
        ?? voices.first(where: { $0.language == "de-DE" }) ?? voices.first
    else { return false }

    let engine = synthesizer ?? AVSpeechSynthesizer()
    if synthesizer == nil {
      #if os(iOS)
        engine.usesApplicationAudioSession = false
      #endif
      engine.delegate = self
      synthesizer = engine
    }
    let utterance = AVSpeechUtterance(string: text)
    utterance.voice = voice
    utterance.volume = volume
    if let completion { sample = (ObjectIdentifier(utterance), completion) }
    engine.speak(utterance)
    return true
  }

  nonisolated func speechSynthesizer(
    _ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance
  ) {
    ended(ObjectIdentifier(utterance))
  }

  nonisolated func speechSynthesizer(
    _ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance
  ) {
    ended(ObjectIdentifier(utterance))
  }

  private nonisolated func ended(_ id: ObjectIdentifier) {
    Task { @MainActor [weak self] in
      guard let self, let sample, sample.id == id else { return }
      self.sample = nil
      sample.completion()
    }
  }

  func reset() {
    stop()
    synthesizer = nil
  }

  func stop() {
    sample = nil
    synthesizer?.stopSpeaking(at: .immediate)
  }
}
