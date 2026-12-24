import Foundation
import FoundationModels
import Observation
import SwiftUI

/// The only input accepted from the ride log is a distance in metres and a duration in seconds.
struct RideFacts: Equatable {
  let distance: String
  let duration: String

  init?(_ metrics: String) {
    guard metrics.utf8.count <= 80 else { return nil }
    let parts = metrics.split(separator: ";", omittingEmptySubsequences: false)
    guard parts.count == 2, let meters = Double(parts[0]), let seconds = Double(parts[1]),
      meters > 0, meters <= 1_000_000_000, seconds > 0, seconds <= 1_000_000_000
    else { return nil }
    if meters < 1000 {
      distance = "\(max(1, Int(meters.rounded()))) m"
    } else {
      let km = (meters / 1000).formatted(
        .number.locale(Locale(identifier: "de_DE")).precision(.fractionLength(0...1)))
      distance = "\(km) km"
    }
    let total = max(1, Int(seconds.rounded()))
    let pieces = [(total / 3600, "h"), ((total / 60) % 60, "min"), (total % 60, "s")]
    duration = pieces.compactMap { value, unit in
      value > 0 ? "\(value) \(unit)" : nil
    }.joined(separator: " ")
  }

  var fallback: String { "Die Tour führte über \(distance) und dauerte \(duration)." }

  /// Accept a single neutral sentence. Reject altered figures, invented details and advice.
  func validated(_ response: String) -> String? {
    let sentence = response.trimmingCharacters(in: .whitespacesAndNewlines)
    guard sentence.count <= 180, sentence.hasSuffix(".") else { return nil }
    var rest = String(sentence.dropLast())
    // Match duration first so that "5 m" cannot consume the beginning of "5 min".
    guard let time = rest.range(of: duration) else { return nil }
    rest.replaceSubrange(time, with: " dauer ")
    guard let length = rest.range(of: distance) else { return nil }
    rest.replaceSubrange(length, with: " strecke ")
    let words = rest.lowercased().split { $0 == " " || $0 == "," }
    let allowed: Set<Substring> = [
      "die", "der", "den", "eine", "einer", "einen", "deine", "deiner", "dein", "du",
      "tour", "fahrt", "strecke", "fahrstrecke", "distanz", "dauer", "fahrzeit", "zeit",
      "betrug", "dauerte", "umfasste", "führte", "verlief", "hast", "bist", "warst", "war",
      "gefahren", "zurückgelegt", "zurück", "gelegt", "legtest", "brauchtest", "benötigtest",
      "unterwegs", "lang", "insgesamt", "dabei", "in", "und", "mit", "auf", "von", "für", "über",
    ]
    guard words.count >= 5, words.allSatisfy(allowed.contains) else { return nil }
    return sentence
  }
}

@MainActor
struct RideSummaryEngine {
  var unavailable: () -> String?
  var generate: (RideFacts) async throws -> String

  static let local = Self(
    unavailable: {
      let model = SystemLanguageModel.default
      switch model.availability {
      case .available:
        return model.supportsLocale(Locale(identifier: "de_DE"))
          ? nil : "Das lokale Modell unterstützt hier kein Deutsch."
      case .unavailable(.appleIntelligenceNotEnabled):
        return "Apple Intelligence ist ausgeschaltet."
      case .unavailable(.deviceNotEligible):
        return "Dieses Gerät unterstützt das lokale Sprachmodell nicht."
      case .unavailable(.modelNotReady): return "Das lokale Sprachmodell ist noch nicht bereit."
      case .unavailable: return "Das lokale Sprachmodell ist gerade nicht verfügbar."
      }
    },
    generate: { facts in
      let session = LanguageModelSession(
        model: SystemLanguageModel.default,
        instructions: """
          Formuliere genau einen kurzen, neutralen deutschen Satz über eine Motorradfahrt.
          Übernimm beide Werte samt Einheiten exakt. Verwende keine weiteren Angaben, Empfehlungen,
          Wertungen, Überschriften oder Formatierungen. Beende den Satz mit einem Punkt.
          """)
      let response = try await session.respond(
        to: "Strecke \(facts.distance), Dauer \(facts.duration)",
        options: GenerationOptions(maximumResponseTokens: 90))
      return response.content
    })
}

@MainActor @Observable final class RideSummary {
  private let engine: RideSummaryEngine
  private(set) var generated: String?
  private(set) var error: String?
  private(set) var busy = false
  var unavailable: String? { engine.unavailable() }

  init(engine: RideSummaryEngine = .local) { self.engine = engine }

  func create(_ facts: RideFacts) async {
    guard !busy, unavailable == nil, !Task.isCancelled else { return }
    busy = true
    defer { busy = false }
    generated = nil
    error = nil
    do {
      let response = try await engine.generate(facts)
      guard !Task.isCancelled else { return }
      generated = facts.validated(response)
      if generated == nil {
        error = "Der KI-Text passte nicht zu den Fahrtdaten. Du siehst die berechneten Werte."
      }
    } catch {
      guard !Task.isCancelled else { return }
      self.error = "Der KI-Text konnte nicht erstellt werden. Du siehst die berechneten Werte."
    }
  }
}

struct RideSummaryView: View {
  let metrics: String

  var body: some View {
    if let facts = RideFacts(metrics) {
      SummarySection(facts: facts).id(metrics)
    }
  }

  private struct SummarySection: View {
    let facts: RideFacts
    @State private var summary = RideSummary()
    @State private var request: Task<Void, Never>?

    var body: some View {
      Section {
        Text(summary.generated ?? facts.fallback)
          .accessibilityIdentifier("ride.summary")
        if summary.busy {
          ProgressView("Rückblick wird erstellt …")
        } else if summary.unavailable == nil {
          Button("Mit Apple Intelligence formulieren", systemImage: "sparkles") {
            request = Task { await summary.create(facts) }
          }
          .accessibilityIdentifier("ride.generate")
        }
      } header: {
        Text(summary.generated == nil ? "Tour im Überblick" : "Tour im Überblick · KI-Text")
      } footer: {
        if let message = summary.unavailable ?? summary.error {
          Text(message)
        } else {
          Text(
            "Auf Wunsch formuliert das iPhone den Rückblick lokal. Das Modell erhält nur Strecke und Dauer."
          )
        }
      }
      .onDisappear { request?.cancel() }
    }
  }
}
