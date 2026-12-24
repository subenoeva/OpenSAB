import SwiftUI
import UniformTypeIdentifiers

struct MediaDiagnosticsView: View {
  let radio: BluetoothController
  @Environment(\.scenePhase) private var phase
  @State private var activation: Task<Void, Never>?
  @State private var document: Export?
  @State private var exporting = false
  @State private var unavailable = false
  @State private var failed = false
  private var monitor: MediaDiagnostics { radio.mediaDiagnostics }

  var body: some View {
    List {
      if let trace = monitor.trace {
        summary(trace)
        if monitor.running {
          Section {
            Button("Messung beenden") { monitor.stop() }.accessibilityIdentifier("trace.stop")
            if trace.source == .motorcycle {
              Button("Kurz drücken") { monitor.mark(.brief) }
              Button("Gedrückt halten") { monitor.mark(.hold) }
              Button("iPhone-Taste") { monitor.mark(.control) }
            }
          } footer: {
            Text(
              trace.source == .phone
                ? "Bei laufender Musik einmal leiser und nach zwei Sekunden wieder lauter drücken. Bleibt der Wert gleich, ist die Messung nicht aussagekräftig."
                : "Vor jedem Versuch die passende Markierung antippen. Dann die Taste am Lenker oder iPhone betätigen. Zwei Sekunden Abstand lassen. Die Haltedauer wird nicht gemessen."
            )
          }
        } else {
          Section {
            Button("JSON sichern", systemImage: "square.and.arrow.up") {
              do {
                document = try Export(trace)
                exporting = true
              } catch { failed = true }
            }.accessibilityIdentifier("trace.export")
            Button("Messung verwerfen", role: .destructive) {
              document = nil
              monitor.clear()
            }.accessibilityIdentifier("trace.clear")
          } footer: {
            Text(
              "Nur eindeutige Paare innerhalb von ±500 ms zählen. Zeitliche Nähe allein belegt keine HID-Steuerung."
            )
          }
        }
        Section("Zeitverlauf · Neueste zuerst") {
          ForEach(trace.entries.reversed()) { event in
            row(event, trace: trace)
          }
        }
      } else {
        Section {
          if MediaDiagnostics.ready(radio.session) {
            Button("Mit Lenker messen", systemImage: "motorcycle") {
              start(withBike: true)
            }.accessibilityIdentifier("trace.bike")
          }
          Button("Nur iPhone messen", systemImage: "iphone") {
            start(withBike: false)
          }
          .accessibilityIdentifier("trace.phone")
          Button("Beispiel ansehen", systemImage: "list.bullet.rectangle") { monitor.example() }
            .accessibilityIdentifier("trace.example")
        } header: {
          Text("Lautstärke & Lenkertasten")
        } footer: {
          Text(
            "Nur im Stand. OpenSAB aktiviert kurzzeitig die Audioausgabe zur Messung. Es spielt keinen Ton ab und ändert die Lautstärke nicht. Für den Lenkertest das Motorrad mit ausgeschaltetem „Nur Dienste prüfen“ verbinden und die Sitzungsprüfung abwarten."
          )
        }
        .disabled(monitor.starting)
        Section("So misst du") {
          Text(
            "Starte Musik bei niedriger Lautstärke. Prüfe zuerst mit den iPhone-Tasten, ob sich der Messwert ändert."
          )
          Text(
            "Am Motorrad die Richtungen einzeln kurz und lang drücken. 05 und 06 stehen für Lauter und Leiser. 01 ist PREVIOUS, 02 NEXT und 03 BACK."
          )
          Text(
            "Maximal zwei Minuten oder 256 Einträge. Beim Verlassen oder Wechsel der Audioausgabe endet die Messung. Sie bleibt bis zum Verwerfen oder App-Ende im Speicher. JSON enthält relative Zeiten, Tasten und Pegel, keine Gerätenamen oder Musiktitel."
          )
        }
      }
    }
    .navigationTitle("Mediendiagnose")
    .navigationBarTitleDisplayMode(.inline)
    .onDisappear { leave() }
    .onChange(of: phase) { _, value in if value != .active { leave() } }
    .fileExporter(
      isPresented: $exporting, document: document, contentType: .json,
      defaultFilename: monitor.trace?.source == .example
        ? "OpenSAB-Medien-Beispiel" : "OpenSAB-Medien"
    ) {
      if case .failure = $0 { failed = true }
      document = nil
    }
    .alert("Messung nicht verfügbar", isPresented: $unavailable) {
      Button("OK") {}
    } message: {
      Text("Bitte Audioausgabe und Verbindung prüfen und erneut starten.")
    }
    .alert("JSON konnte nicht gesichert werden", isPresented: $failed) { Button("OK") {} }
  }

  private func start(withBike: Bool) {
    guard activation == nil, !monitor.starting else { return }
    let session = withBike ? radio.session : nil
    let engine = withBike ? radio.engine : nil
    activation = Task { @MainActor in
      await monitor.start(session: session, engine: engine)
      guard !Task.isCancelled else { return }
      activation = nil
      unavailable = !monitor.running
    }
  }

  private func leave() {
    activation?.cancel()
    activation = nil
    monitor.stop(.inactive)
  }

  private func summary(_ trace: MediaTrace) -> some View {
    Section {
      Label(
        trace.source == .example
          ? "Beispiel · simulierte Werte" : trace.end?.rawValue ?? "Messung läuft",
        systemImage: monitor.running ? "waveform" : "checkmark.circle"
      )
      .foregroundStyle(monitor.running ? Color.orange : .secondary)
      LabeledContent(
        trace.source == .example ? "Lautstärke" : trace.output, value: "\(trace.level) %"
      )
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(trace.source == .example ? "Lautstärke" : trace.output)
      .accessibilityValue("\(trace.level) %")
      .accessibilityIdentifier("trace.level")
      if let engine = trace.engine {
        LabeledContent("Sitzung", value: engine)
      }
      LabeledContent("Pegeländerungen", value: "\(trace.changes)")
      if trace.source != .phone {
        LabeledContent("Tastenmeldungen", value: "\(trace.buttons)")
        if let key = trace.entries.last(where: { $0.kind == .button }) {
          LabeledContent("Letzte Taste", value: key.label)
        }
        if !monitor.running {
          DisclosureGroup("Zeitliche Paare (\(trace.pairs.count))") {
            LabeledContent(
              "05/06 · passende Richtung",
              value: "\(trace.pairs.filter { $0.direction == .matching }.count)")
            LabeledContent(
              "05/06 · Gegenrichtung",
              value: "\(trace.pairs.filter { $0.direction == .opposite }.count)")
            LabeledContent(
              "Andere Tasten", value: "\(trace.pairs.filter { $0.direction == .otherKey }.count)")
          }
        }
      }
    } header: {
      Text(
        trace.source == .motorcycle
          ? "Motorrad & iPhone" : trace.source == .phone ? "Nur iPhone" : "Beispiel")
    }
  }

  private func row(_ event: MediaTrace.Entry, trace: MediaTrace) -> some View {
    HStack(alignment: .firstTextBaseline) {
      Text(String(format: "%.3f s", Double(event.ms) / 1000)).monospacedDigit().foregroundStyle(
        .secondary)
      VStack(alignment: .leading) {
        Text((event.code.map { String(format: "%02X · ", $0) } ?? "") + event.label)
        if let interval = event.repeatMS {
          Text("Wiederholung nach \(interval) ms").font(.caption)
        }
        if let pair = trace.pairs.first(where: { $0.volumeID == event.id }) {
          Text(String(format: "%+d ms zur Taste", pair.offsetMS)).font(.caption)
        }
      }
      Spacer()
      if let value = event.volume { Text("\(value) %").monospacedDigit() }
    }.font(.subheadline)
  }
}
