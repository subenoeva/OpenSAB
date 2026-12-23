import Foundation
import Testing

@testable import OpenSAB

@MainActor struct HelmetAudioTests {
  private let helmet = HelmetRoute(kind: .bluetooth, name: "Headset", id: "unit-A")
  private let speaker = HelmetRoute(kind: .speaker, name: "Telefon", id: "speaker")

  @MainActor private final class Fake: CockpitSpeaker {
    var output: HelmetRoute?
    var available = true
    var pending: String?
    var messages: [String] = []
    var resets = 0
    var completions: [@MainActor () -> Void] = []
    func preview(_ text: String, completion: @escaping @MainActor () -> Void) -> Bool {
      completions.append(completion)
      return speak(text, volume: 0.8)
    }

    func speak(_ text: String, volume: Float) -> Bool {
      guard available else { return false }
      #expect(volume == 0.8)
      pending = text
      messages.append(text)
      return true
    }

    func stop() { pending = nil }
    func reset() {
      resets += 1
      stop()
    }

    func makeAudio(_ route: HelmetRoute?) -> HelmetAudio {
      output = route
      let audio = HelmetAudio(speech: CockpitSpeech(speaker: self)) { self.output }
      audio.setForeground(true)
      return audio
    }
  }

  @Test func onlyCurrentSampleCanFinish() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setChecking(true)
    audio.test()
    audio.test()
    source.completions[0]()
    #expect(audio.sampleRequested)
    source.completions[1]()
    #expect(!audio.sampleRequested)
    source.output = speaker
    audio.refresh()
    #expect(audio.status == nil)
  }

  @Test func explicitRecheckAfterMissingEndNeverSpeaks() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setEnabled(true)
    audio.interruption(true)
    audio.setChecking(true)
    audio.setForeground(false)
    audio.recheck()
    audio.setForeground(true)
    #expect(!audio.available)
    audio.recheck()
    #expect(audio.available && !audio.enabled && source.messages.isEmpty)
    audio.test()
    #expect(source.messages == [CockpitSpeech.phrase])
  }

  @Test func openingAndClosingCheckNeverOptInOrPlay() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    #expect(audio.route?.label == "Bluetooth-Audio · Headset")
    #expect(speaker.label == "iPhone-Lautsprecher")
    audio.test()
    audio.setChecking(true)
    audio.announce("Hinweis")
    audio.setChecking(false)
    #expect(source.messages.isEmpty && !audio.enabled)
  }

  @Test func testIsExplicitAndCanBeStoppedWhileGuidanceIsOff() {
    let source = Fake()
    let audio = source.makeAudio(speaker)
    audio.setChecking(true)
    audio.test()
    #expect(source.pending == CockpitSpeech.phrase && !audio.enabled)
    audio.stopTest()
    #expect(source.pending == nil && !audio.sampleRequested)
    audio.test()
    audio.setChecking(false)
    audio.announce("Stumm")
    #expect(source.pending == nil && source.messages.count == 2 && !audio.enabled)
  }

  @Test func navigationRetainsOptInButNeverReplaysDuringOrAfterPreview() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setEnabled(true)
    audio.announce("Vorher")
    audio.setChecking(true)
    #expect(source.pending == nil)
    audio.test()
    audio.announce("Überspringen")
    #expect(source.pending == CockpitSpeech.phrase)
    audio.setChecking(false)
    #expect(audio.enabled && source.pending == nil)
    audio.announce("Aktuell")
    audio.announce(nil)
    #expect(source.messages == ["Vorher", CockpitSpeech.phrase, "Aktuell"])
    #expect(source.pending == nil)
    audio.reset()
    audio.announce("Zu spät")
    #expect(!audio.enabled && source.pending == nil)
  }

  @Test func routeChangeBetweenTapAndNotificationSuppressesSpeech() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setEnabled(true)
    audio.announce("Helm")
    source.output = speaker
    audio.announce("Privater Hinweis")
    #expect(source.pending == nil && !audio.enabled && audio.route == speaker)
    audio.refresh()
    #expect(source.messages == ["Helm"] && audio.status != nil)
    source.output = helmet
    audio.setEnabled(true)
    #expect(!audio.enabled)
    audio.setEnabled(true)
    audio.announce("Neu")
    #expect(source.pending == "Neu")
  }

  @Test func disconnectAndReplacementRequireNewConsent() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setEnabled(true)
    audio.announce("Eins")
    audio.refresh()
    #expect(source.pending == "Eins" && audio.enabled)
    source.output = HelmetRoute(kind: .bluetooth, name: "Headset", id: "unit-B")
    audio.refresh()
    #expect(!audio.enabled && source.pending == nil)
    audio.setChecking(true)
    audio.test()
    source.output = nil
    audio.refresh()
    audio.test()
    #expect(source.pending == nil && !audio.available)
    source.output = speaker
    audio.test()
    #expect(source.messages == ["Eins", CockpitSpeech.phrase])
  }

  @Test func rapidReconnectCancelsEvenWhenOutputLooksIdenticalAgain() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setEnabled(true)
    audio.announce("Hinweis")
    audio.refresh(previousOutputLost: true)
    #expect(audio.route == helmet && source.pending == nil)
    #expect(!audio.enabled && audio.available)
    audio.announce("Nach Wiederverbindung")
    #expect(source.messages == ["Hinweis"])
  }

  @Test func interruptionsAndBackgroundNeverAutoResume() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setEnabled(true)
    audio.announce("Erster Hinweis")
    audio.interruption(true)
    audio.setEnabled(true)
    #expect(!audio.enabled && !audio.available && source.pending == nil)
    audio.interruption(false)
    audio.announce("Veraltet")
    #expect(audio.available && !audio.enabled && source.pending == nil)
    audio.setChecking(true)
    audio.test()
    audio.setForeground(false)
    audio.test()
    #expect(source.pending == nil && !audio.sampleRequested && !audio.available)
    audio.setForeground(true)
    audio.setChecking(false)
    #expect(!audio.enabled && source.messages == ["Erster Hinweis", CockpitSpeech.phrase])
  }

  @Test func missingVoiceAndMediaServicesResetCanRecoverExplicitly() {
    let source = Fake()
    let audio = source.makeAudio(helmet)
    audio.setChecking(true)
    source.available = false
    audio.test()
    #expect(!audio.sampleRequested && audio.status?.contains("Systemstimme") == true)
    source.available = true
    audio.test()
    #expect(audio.status == nil)
    audio.mediaServices(lost: true)
    audio.test()
    #expect(!audio.available && source.pending == nil && source.resets == 1)
    audio.mediaServices(lost: false)
    #expect(audio.available && source.pending == nil && source.resets == 2)
    audio.test()
    #expect(source.pending == CockpitSpeech.phrase)
  }
}
