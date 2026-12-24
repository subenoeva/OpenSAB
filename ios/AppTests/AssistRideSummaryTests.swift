import Foundation
import Testing

@testable import OpenSAB

@MainActor
struct AssistRideSummaryTests {
  @Test func onlyFiniteNumericDistanceAndDurationAreAccepted() throws {
    for invalid in ["", "450;11;Ort", "12;NaN", "inf;5", "-1;3", "50;0", "Ort;5", "1e90;4"] {
      #expect(RideFacts(invalid) == nil)
    }
    let facts = try #require(RideFacts("42340.1;3900.0"))
    #expect(facts.fallback == "Die Tour führte über 42,3 km und dauerte 1 h 5 min.")
    #expect(RideFacts("675;65")?.duration == "1 min 5 s")
  }

  @Test func generationRequiresExplicitRequestAndAvailableModel() async throws {
    let facts = try #require(RideFacts("12500;600"))
    var calls = 0
    var unavailable: String? = "Deutsch ist nicht verfügbar."
    let summary = RideSummary(
      engine: RideSummaryEngine(unavailable: { unavailable }) { input in
        calls += 1
        #expect(input == facts)
        return "In 10 min hast du 12,5 km zurückgelegt."
      })
    #expect(calls == 0 && summary.generated == nil)
    await summary.create(facts)
    #expect(calls == 0 && summary.unavailable != nil)
    unavailable = nil
    await summary.create(facts)
    #expect(calls == 1)
    #expect(summary.generated == "In 10 min hast du 12,5 km zurückgelegt.")
    #expect(!summary.busy && summary.error == nil)
  }

  @Test func cannotReleaseAddedLocationAdviceOrChangedFigures() throws {
    let facts = try #require(RideFacts("5;300"))
    #expect(facts.validated("Du bist 5 m in 5 min gefahren.") != nil)
    for invalid in [
      "Du bist 5 min gefahren.", "Die Tour führte 5 m in 5 min durch Berlin.",
      "Du bist 5 m in 5 min gefahren. Fahr schneller.", "Du bist 50 m in 5 min gefahren.",
      "Für 5 m und 5 m warst du 5 min unterwegs.",
    ] {
      #expect(facts.validated(invalid) == nil)
    }
  }

  @Test func failureAndIncorrectResponseKeepFallback() async throws {
    let facts = try #require(RideFacts("42000;45"))
    for fails in [false, true] {
      let summary = RideSummary(
        engine: RideSummaryEngine(unavailable: { nil }) { _ in
          if fails { throw CocoaError(.coderValueNotFound) }
          return "Du bist 18 km gefahren."
        })
      await summary.create(facts)
      #expect(summary.generated == nil)
      #expect(!summary.busy && summary.error != nil)
      #expect(facts.fallback.contains("42 km"))
    }
  }
}
