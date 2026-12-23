import Foundation
import Observation
import SABSession
import SwiftUI

@MainActor @Observable final class SessionHistory {
  static let shared = SessionHistory()
  static let capacity = 25

  enum Kind: String, Codable {
    case simulation = "Simulation"
    case services = "Dienstprüfung"
    case motorcycle = "Motorrad"
  }

  enum Outcome: String, Codable {
    case reached = "Prüfung erreicht"
    case cancelled = "Vorzeitig beendet"
    case failure = "Fehler"
  }

  /// The on-disk allowlist. No report, timestamps, engine strings or peripheral identifiers.
  struct Summary: Codable, Equatable {
    let build: Int
    let kind: Kind
    let seconds: Int
    let outcome: Outcome
    let inputs: Int

    var sharedText: String {
      let source = switch kind {
      case .simulation: "simulation"
      case .services: "service discovery"
      case .motorcycle: "motorcycle"
      }
      let result = switch outcome {
      case .reached: "protocol checkpoint reached"
      case .cancelled: "ended early"
      case .failure: "failed"
      }
      return "OpenSAB iOS build \(build) · \(source) · \(seconds) s · \(inputs) inputs · \(result)"
    }
  }

  struct Row: Identifiable {
    let id = UUID()  // never persisted
    let value: Summary
  }

  private struct Attempt {
    weak var session: Session?
    let start: ContinuousClock.Instant
    let inputs: Int
  }

  private let file: URL
  private let settings: UserDefaults
  private let build: Int
  private let now: () -> ContinuousClock.Instant
  private static let key = "diagnosis.history.enabled"
  @ObservationIgnored private var attempts: [ObjectIdentifier: Attempt] = [:]
  // Keep only completed allowlisted summaries in RAM while iOS protects the file.
  private var deferred: [Row] = []
  var pendingCount: Int { deferred.count }
  private(set) var rows: [Row] = []
  private(set) var enabled: Bool
  private(set) var unavailable = false
  private(set) var message: String?

  init(
    file: URL = AppData.support.appending(path: "OpenSAB-Diagnose/attempts-v1.json"),
    settings: UserDefaults = AppData.preferences,
    build: Int = Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "")
      ?? 0,
    now: @escaping () -> ContinuousClock.Instant = { .now }
  ) {
    self.file = file
    self.settings = settings
    self.build = build
    self.now = now
    enabled = settings.bool(forKey: Self.key)
    reload()
  }

  func setEnabled(_ value: Bool) {
    if !value { attempts.removeAll(); deferred.removeAll() }
    settings.set(value, forKey: Self.key)
    enabled = value
  }

  func begin(session: Session) {
    guard enabled, !session.active else { return }
    attempts = attempts.filter { $0.value.session != nil }
    attempts[ObjectIdentifier(session)] = Attempt(
      session: session, start: now(), inputs: session.report.inputs)
  }

  func record(session: Session, diagnostic: Bool) {
    guard enabled, !session.active, session.phase == .failed || session.phase == .stopped,
      let attempt = attempts.removeValue(forKey: ObjectIdentifier(session)),
      attempt.session === session
    else { return }
    let kind: Kind = session.report.simulation ? .simulation : diagnostic ? .services : .motorcycle
    // Session.finish logs the last phase before clearing it. A stopped
    // connection alone is not proof of a successful service check or display grant.
    let phase = session.report.entries.last?.phase
    let done =
      diagnostic
      ? phase == Session.Phase.diagnosis.rawValue
      : phase == Session.Phase.running.rawValue || phase == Session.Phase.returned.rawValue
    let summary = Summary(
      build: build, kind: kind,
      seconds: max(0, Int(attempt.start.duration(to: now()).components.seconds)),
      outcome: session.phase == .failed ? .failure : done ? .reached : .cancelled,
      inputs: max(0, session.report.inputs - attempt.inputs))
    deferred.insert(Row(value: summary), at: 0)
    if deferred.count > Self.capacity { deferred.removeLast() }
    if unavailable { reload() } else { flush() }
  }

  private func flush() {
    guard !deferred.isEmpty, !unavailable, enabled else { return }
    if save(deferred + rows.prefix(Self.capacity - deferred.count)) { deferred.removeAll() }
  }

  func retryAfterUnlock() {
    if unavailable || !deferred.isEmpty { reload() }
  }

  func reload() {
    do {
      let handle = try FileHandle(forReadingFrom: file)
      defer { try? handle.close() }
      guard let data = try handle.read(upToCount: 16385), data.count <= 16384 else {
        throw CocoaError(.fileReadCorruptFile)
      }
      let values = try JSONDecoder().decode([Summary].self, from: data)
      guard values.count <= Self.capacity,
        values.allSatisfy({ $0.seconds >= 0 && $0.inputs >= 0 && $0.build >= 0 })
      else { throw CocoaError(.fileReadCorruptFile) }
      rows = values.map { Row(value: $0) }
    } catch let error as CocoaError
      where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile
    {
      rows = []
    } catch {
      unavailable = true
      message = "Verlauf nicht lesbar. Die vorhandene Datei bleibt erhalten."
      return
    }
    unavailable = false
    message = nil
    flush()
  }

  func delete(_ id: UUID) {
    guard !unavailable, rows.contains(where: { $0.id == id }) else { return }
    save(rows.filter { $0.id != id })
  }

  func erase() { deferred.removeAll(); save([]) }

  @discardableResult private func save(_ updated: [Row]) -> Bool {
    do {
      if updated.isEmpty {
        do { try FileManager.default.removeItem(at: file) } catch CocoaError.fileNoSuchFile {}
      } else {
        var folder = file.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var policy = URLResourceValues()
        policy.isExcludedFromBackup = true
        try folder.setResourceValues(policy)
        let data = try JSONEncoder().encode(updated.map(\.value))
        try data.write(to: file, options: [.atomic, .completeFileProtection])
      }
      rows = updated
      unavailable = false
      message = nil
      return true
    } catch {
      message = "Verlauf konnte nicht geändert werden. Bitte nach dem Entsperren erneut versuchen."
      return false
    }
  }
}

struct SessionHistoryView: View {
  private let store = SessionHistory.shared
  @State private var removing = false
  @Environment(\.scenePhase) private var phase

  var body: some View {
    List {
      Section {
        Toggle(
          "Diagnoseverlauf speichern", isOn: Binding(get: { store.enabled }, set: store.setEnabled)
        )
        .accessibilityIdentifier("history.enabled")
      } footer: {
        Text(
          "Nur neue Versuche. Bis zu 25 Zusammenfassungen bleiben auf diesem iPhone. Ausschalten beendet die Erfassung. Vorhandene Einträge bleiben bis zum Löschen erhalten."
        )
      }
      if store.pendingCount > 0 {
        Label("Ausstehende Einträge · \(store.pendingCount)", systemImage: "clock")
      }
      if let message = store.message {
        Section {
          Label(message, systemImage: "exclamationmark.triangle")
          Button("Erneut laden") { store.reload() }
        }
      }
      if !store.unavailable {
        Section {
          if store.rows.isEmpty && store.pendingCount == 0 {
            Text("Noch keine abgeschlossenen Versuche").foregroundStyle(.secondary)
          }
          ForEach(store.rows) { row in
            let item = row.value
            VStack(alignment: .leading, spacing: 5) {
              Text("\(item.kind.rawValue) · Build \(String(item.build))").font(.headline)
              Text(item.outcome.rawValue)
              Text("\(item.seconds) s · \(item.inputs) Eingaben").font(.footnote).foregroundStyle(
                .secondary)
            }
            .accessibilityElement(children: .combine)
            .contextMenu {
              ShareLink(item: item.sharedText) {
                Label("Nur diesen Versuch teilen", systemImage: "square.and.arrow.up")
              }
            }
            .swipeActions(edge: .leading, allowsFullSwipe: false) {
              ShareLink(item: item.sharedText) { Label("Teilen", systemImage: "square.and.arrow.up") }
            }
            .swipeActions {
              Button("Löschen", role: .destructive) { store.delete(row.id) }
            }
          }
        } header: {
          Text("Neueste zuerst")
        } footer: {
          if !store.rows.isEmpty {
            Text("Zum Teilen eines einzelnen Versuchs nach rechts wischen oder gedrückt halten. Der englische Text enthält nur die fünf angezeigten Angaben.")
          }
          Text(
            "„Prüfung erreicht“ bedeutet Trennung nach Dienstprüfung oder im freigegebenen Anzeige- bzw. Honda-Menü. Die tatsächliche Darstellung ist damit nicht überprüft."
          )
        }
      }
      if store.unavailable || !store.rows.isEmpty || store.pendingCount > 0 {
        Button("Verlauf löschen", role: .destructive) { removing = true }
          .confirmationDialog(
            "Alle Einträge endgültig löschen?", isPresented: $removing, titleVisibility: .visible
          ) {
            Button("Alle löschen", role: .destructive) { store.erase() }
          }
      }
    }
    .navigationTitle("Diagnoseverlauf")
    .navigationBarTitleDisplayMode(.inline)
    .onChange(of: phase, initial: true) {
      if phase == .active { store.retryAfterUnlock() }
    }
  }
}
