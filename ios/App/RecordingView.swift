import SwiftUI

struct RecordingView: View {
  let model: RecordingModel
  @State private var confirmAutomatic = false
  @State private var confirmDiscard = false
  @State private var confirmDismiss = false

  var body: some View {
    Form {
      Section {
        Label(model.status, systemImage: model.phase == .recording ? "record.circle" : "location")
          .font(.headline)
          .foregroundStyle(model.phase == .recording ? Color.orange : .primary)
          .accessibilityIdentifier("recording.status")
        if model.active && model.phase != .recovering && model.phase != .recoveryFailed {
          LabeledContent("Start", value: model.automaticRide ? "Automatisch" : "Manuell")
          LabeledContent(
            "Distanz",
            value: Measurement(value: model.meters, unit: UnitLength.meters)
              .formatted(.measurement(width: .abbreviated, usage: .road)))
          LabeledContent("GPS-Punkte", value: model.count.formatted())
          if let accuracy = model.accuracy {
            LabeledContent("Genauigkeit", value: "± \(Int(accuracy.rounded())) m")
          }
          if let deadline = model.deadline {
            LabeledContent("Automatischer Stopp") {
              Text(
                timerInterval: deadline.addingTimeInterval(-RecordingModel.graceSeconds)...deadline,
                countsDown: true
              )
              .monospacedDigit()
              .multilineTextAlignment(.trailing)
            }
          }
        }
        if let message = model.message { Text(message).font(.callout) }
        if let warning = model.checkpointWarning {
          Label(warning, systemImage: "exclamationmark.triangle")
            .font(.callout).accessibilityIdentifier("recording.checkpointWarning")
        }
      } footer: {
        if model.phase == .reconnecting {
          Text(
            "GPS pausiert. Verbindet sich das Motorrad rechtzeitig wieder, beginnt ein neuer Abschnitt. Öffne dafür bei Bedarf die App."
          )
        }
      }

      maintenance

      Section {
        controls
      } footer: {
        Text(
          "Start erfasst den genauen Standort, Höhe und Uhrzeit auch bei gesperrtem iPhone. Pause beendet die GPS-Erfassung. Ein privater Zwischenstand bleibt bis zum Speichern oder Verwerfen auf diesem iPhone. Bei einem Abbruch können die letzten Punkte fehlen."
        )
      }

      Section {
        Toggle(
          "Automatisch aufzeichnen",
          isOn: Binding(
            get: { model.automatic },
            set: { enabled in
              if enabled { confirmAutomatic = true } else { model.setAutomatic(false) }
            })
        )
        .disabled(!model.automatic && (model.active || model.pending))
        .accessibilityIdentifier("recording.auto")
      } footer: {
        Text(
          "Start nur bei bestätigter Motorradsitzung und geöffneter App. Bei Trennung pausiert GPS sofort. Nach 30 Sekunden ohne Wiederverbindung wird gespeichert. Die Simulation startet keine Fahrt."
        )
      }

      Section("Datenschutz") {
        Text(
          "Im Fahrtenbuch kannst du Fahrten einzeln löschen. Bereits angerechnete Kilometer bleiben erhalten. Privatzonen wirken beim Teilen. Die lokale Aufzeichnung enthält die vollständige Strecke."
        )
        .font(.callout)
      }
    }
    .navigationTitle("Fahrt aufzeichnen")
    .navigationBarTitleDisplayMode(.inline)
    .alert("Auf Anrechnung verzichten?", isPresented: $confirmDismiss) {
      Button("Nicht anrechnen", role: .destructive) { model.dismissCredit() }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text(
        "Die Fahrt bleibt im Fahrtenbuch. Den Kilometerstand kannst du in der Wartung manuell korrigieren."
      )
    }
    .alert("Automatik einschalten?", isPresented: $confirmAutomatic) {
      Button("Einschalten") { model.setAutomatic(true) }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text(
        "Bei jeder bestätigten Motorradsitzung erfasst OpenSAB deinen genauen Standort auch bei gesperrtem iPhone und speichert die Fahrt lokal. Ist das Motorrad bereits verbunden, beginnt die Aufnahme sofort."
      )
    }
    .alert(
      model.phase == .recoveryFailed ? "Zwischenstand löschen?" : "Aktuelle Fahrt verwerfen?",
      isPresented: $confirmDiscard
    ) {
      Button("Verwerfen", role: .destructive) { model.discard() }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text(
        "Alle noch ungesicherten GPS-Punkte dieser Fahrt werden gelöscht. Gespeicherte Fahrten bleiben erhalten."
      )
    }
  }

  @ViewBuilder private var maintenance: some View {
    if let error = model.creditError {
      Section {
        Text(error).font(.callout)
        Button("Anrechnung erneut versuchen") { model.retryCredit() }
        Button("Nicht anrechnen", role: .destructive) { confirmDismiss = true }
      } header: {
        Text("Wartung")
      } footer: {
        Text(
          "Die Zuordnung ist bis zum Beenden der App vorgemerkt. Weitere Fahrten erhöhen den Kilometerstand erst nach erneuter Auswahl."
        )
      }
    } else if model.active || model.pending {
      if let bike = model.assigned {
        Section("Wartung") { LabeledContent("Zuordnung", value: bike.name) }
      }
    } else if model.maintenance.unreadable {
      Section("Wartung") { Text("Wartungsdaten nicht lesbar. Keine automatische Anrechnung.") }
    } else if !model.maintenance.bikes.isEmpty || model.assigned != nil {
      Section {
        Picker(
          "Wartung",
          selection: Binding(
            get: { model.assigned?.id }, set: { model.assign($0) }
          )
        ) {
          Text("Nicht anrechnen").tag(UUID?.none)
          ForEach(model.maintenance.bikes) { bike in
            Text(bike.name).tag(Optional(bike.id))
          }
          if let assigned = model.assigned,
            !model.maintenance.bikes.contains(where: { $0.id == assigned.id })
          {
            Text("Motorrad gelöscht").tag(Optional(assigned.id))
          }
        }
        .accessibilityIdentifier("recording.bike")
      } footer: {
        Text(
          "Optional für die nächste Fahrt. Erst nach dem Speichern erhöht die GPS-Distanz den Wartungsstand. Die Auswahl wird danach zurückgesetzt und bleibt außerhalb der GPX-Datei."
        )
      }
    } else {
      Section("Wartung") {
        Text("Lege in der Wartung ein Motorrad an, um ihm die nächste Fahrt zuzuordnen.").font(
          .footnote)
      }
    }
  }

  @ViewBuilder private var controls: some View {
    if model.pending {
      Button("Start abbrechen") { model.cancelRequest() }
    } else if model.phase == .idle {
      Button {
        model.start()
      } label: {
        Label("GPS-Aufzeichnung starten", systemImage: "record.circle")
      }
      .accessibilityIdentifier("recording.start")
    } else if model.phase == .recovering {
      ProgressView("Zwischenstand prüfen")
    } else if model.phase == .recoveryFailed {
      Button("Erneut prüfen", systemImage: "arrow.clockwise") { model.recover() }
        .accessibilityIdentifier("recording.retryRecovery")
      Button("Zwischenstand löschen", systemImage: "trash", role: .destructive) {
        confirmDiscard = true
      }.accessibilityIdentifier("recording.discard")
    } else if model.phase == .saving {
      ProgressView("Fahrt speichern")
    } else {
      if model.phase == .recording {
        Button {
          model.pause()
        } label: {
          Label("Pause", systemImage: "pause")
        }
        .accessibilityIdentifier("recording.pause")
      } else if model.phase == .paused && model.count < GPXReader.maxPoints {
        Button {
          model.resume()
        } label: {
          Label("Fortsetzen", systemImage: "play")
        }
        .accessibilityIdentifier("recording.resume")
      }
      if model.restored && model.meters == 0 {
        Text(
          "Noch keine Strecke. Zum Speichern braucht ein Abschnitt mindestens zwei unterschiedliche GPS-Punkte."
        )
      }
      Button {
        model.finish()
      } label: {
        Label(
          model.phase == .saveFailed
            ? "Erneut speichern" : model.restored ? "Fahrt speichern" : "Stoppen und speichern",
          systemImage: "stop.circle")
      }
      .disabled(model.restored && model.meters == 0)
      .accessibilityIdentifier("recording.stop")
      Button(role: .destructive) {
        confirmDiscard = true
      } label: {
        Label("Fahrt verwerfen", systemImage: "trash")
      }
      .accessibilityIdentifier("recording.discard")
    }
  }
}
