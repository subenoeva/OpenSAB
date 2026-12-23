import Testing

@testable import OpenSAB

@MainActor
struct CockpitSpeechTests {
  @MainActor private final class FakeSpeaker: CockpitSpeaker {
    var available = true
    var messages: [String] = []
    var volumes: [Float] = []
    var pending: [String] = []

    func speak(_ text: String, volume: Float) -> Bool {
      guard available else { return false }
      messages.append(text)
      volumes.append(volume)
      pending.append(text)
      return true
    }

    func stop() { pending.removeAll() }
  }

  @Test func speechRequiresOptInAndDisablingStopsImmediately() {
    let output = FakeSpeaker()
    let speech = CockpitSpeech(speaker: output)
    speech.announce("Start", volume: 5)
    #expect(output.messages.isEmpty)
    speech.enabled = true
    speech.announce(" Zuerst  ", volume: 4)
    speech.announce("Dann", volume: 12)
    #expect(output.pending == ["Dann"])
    #expect(output.messages == ["Zuerst", "Dann"])
    #expect(output.volumes == [0.4, 1])
    speech.enabled = false
    #expect(output.pending.isEmpty)
    #expect(!CockpitSpeech(speaker: output).enabled)
  }

  @Test func silenceCancelsPreviousSpeech() {
    let output = FakeSpeaker()
    let speech = CockpitSpeech(speaker: output)
    speech.enabled = true
    speech.announce("Wetter", volume: 1)
    speech.announce("Musik", volume: 0)
    #expect(output.pending.isEmpty)
    speech.announce("Stumm", volume: -1)
    speech.announce("  \n ", volume: 5)
    #expect(output.messages == ["Wetter"])
    #expect(speech.error == nil)
  }

  @Test func unavailableVoiceDoesNotFallBackAndCanRecover() {
    let output = FakeSpeaker()
    let speech = CockpitSpeech(speaker: output)
    speech.enabled = true
    output.available = false
    speech.announce("Test", volume: 6)
    #expect(speech.error?.contains("deutsche Systemstimme") == true)
    #expect(output.messages.isEmpty)
    output.available = true
    speech.announce("Neu", volume: 6)
    #expect(output.pending == ["Neu"])
    #expect(speech.error == nil)
    speech.stop()
    #expect(output.pending.isEmpty && speech.enabled)
  }
}
