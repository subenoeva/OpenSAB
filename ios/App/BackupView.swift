import SwiftUI
import UniformTypeIdentifiers

private struct BackupDocument: FileDocument {
  static let readableContentTypes: [UTType] = [.zip, .openSABBackup]
  let archive: Data
  init(_ archive: Data) { self.archive = archive }
  init(configuration: ReadConfiguration) throws { throw BackupError.invalid }
  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: archive)
  }
}

struct BackupView: View {
  @AppStorage("cockpit.menu.v1") private var menu = ""
  @State private var protect = false
  @State private var password = ""
  @State private var confirmation = ""
  @State private var lockedFile: URL?
  @State private var unlock = ""
  @State private var asking = false
  @State private var includeRides = false
  @State private var includePlans = false
  @State private var includeProfiles = false
  @State private var includeBikes = false
  @State private var importing = false
  @State private var exporting = false
  private struct Candidate: Identifiable {
    let id = UUID()
    let archive: LocalBackup
  }
  @State private var document: BackupDocument?
  @State private var candidate: Candidate?
  @State private var busy = false
  @State private var feedback: String?
  @State private var store = BackupStore()

  var body: some View {
    Form {
      Section {
        Toggle("Fahrten einschließen", isOn: $includeRides)
          .accessibilityIdentifier("backup.rides")
          .onChange(of: includeRides) { if !includeRides { includePlans = false } }
        if includeRides {
          Label(
            "Enthält alle Fahrten mit Namen, Wegpunkten, Abbiegehinweisen, Zeiten und vollständigen Koordinaten, auch in privaten Bereichen.",
            systemImage: "eye"
          )
          .font(.subheadline)
          Toggle("Tourpläne mit Halten und Zeiten", isOn: $includePlans)
            .accessibilityIdentifier("backup.plans")
        }
        Toggle("Benannte Cockpit-Profile", isOn: $includeProfiles)
          .accessibilityIdentifier("backup.profiles")
        Toggle("Motorräder und Wartungsaufgaben", isOn: $includeBikes)
          .accessibilityIdentifier("backup.bikes")
        if includeBikes {
          Text("Enthält Namen, Kilometerstände und Wartungsaufgaben. Ohne Belege, Historie, Benachrichtigungen oder Fahrtzuordnung.")
            .font(.subheadline)
        }
        Toggle("Mit Passwort schützen", isOn: $protect)
          .accessibilityIdentifier("backup.protect")
          .onChange(of: protect) { password = ""; confirmation = "" }
        if protect {
          SecureField("Passwort", text: $password).accessibilityIdentifier("backup.password")
          SecureField("Passwort wiederholen", text: $confirmation).accessibilityIdentifier("backup.confirm")
          Text("Mindestens 12 Zeichen. Nutze eine lange, eigene Passphrase. Ohne sie lässt sich die Datei nicht wiederherstellen.")
            .font(.footnote)
          if !password.isEmpty && !BackupProtection.accepts(password) {
            Text("Am Anfang und Ende zählen Leerzeichen nicht zur Mindestlänge. Die gesamte Eingabe darf höchstens 1024 UTF-8-Bytes umfassen.")
              .font(.footnote).foregroundStyle(.secondary)
          }
          if !confirmation.isEmpty && password != confirmation {
            Text("Passwörter stimmen nicht überein.").foregroundStyle(.orange)
          }
        }
        Button(protect ? "Verschlüsselt sichern" : "ZIP sichern", systemImage: "square.and.arrow.up") {
          run {
            let profiles = includeProfiles ? try ClusterProfileStore().load() : nil
            var garage: [BackupBike]?
            if includeBikes {
              guard !MaintenanceStore.shared.unreadable else { throw MaintenanceStore.Failure.unreadable }
              garage = MaintenanceStore.shared.bikes.map(BackupBike.init)
            }
            let secret = protect ? password : nil
            password = ""
            confirmation = ""
            document = BackupDocument(
              try await store.create(menu: menu, includeRides: includeRides,
                includePlans: includeRides && includePlans, profiles: profiles, bikes: garage, password: secret))
            exporting = true
          }
        }
        .disabled(protect && (!BackupProtection.accepts(password) || password != confirmation))
        .accessibilityIdentifier("backup.create")
      } header: {
        Text("Simulationsmenü und optionale Daten")
      } footer: {
        Text(protect
          ? "Verschlüsselte .osab-Datei für OpenSAB iOS ab Build 18. OpenSAB speichert dein Passwort nicht."
          : "Die ZIP-Datei ist unverschlüsselt. Wähle einen privaten Speicherort.")
        Text("Wetter, GPX-Simulation, Fahrtfortschritt, Kontakte, Schlüssel und Protokolle bleiben auf dem iPhone.")
      }
      Section {
        Button("Sicherung auswählen", systemImage: "square.and.arrow.down") {
          importing = true
        }.accessibilityIdentifier("backup.restore")
      } footer: {
        Text(
          "Nur unveränderte OpenSAB-iOS-Sicherungen. Du kannst den Umfang vor der Wiederherstellung prüfen. Bereits vorhandene Fahrten bleiben erhalten."
        )
      }
      if busy { ProgressView("Bitte warten …") }
      if let feedback { Text(feedback).accessibilityIdentifier("backup.result") }
    }
    .navigationTitle("Lokale Sicherung")
    .disabled(busy)
    .fileExporter(
      isPresented: $exporting, document: document, contentType: protect ? .openSABBackup : .zip,
      defaultFilename: "OpenSAB-iOS"
    ) { result in
      document = nil
      switch result {
      case .success: feedback = "Sicherung gespeichert."
      case .failure: feedback = "Die Sicherung konnte nicht gespeichert werden."
      }
    }
    .onChange(of: exporting) { if !exporting { document = nil } }
    .fileImporter(isPresented: $importing, allowedContentTypes: [.zip, .openSABBackup]) { result in
      guard case .success(let url) = result else { feedback = "Datei konnte nicht geöffnet werden."; return }
      if url.pathExtension.lowercased() == "osab" {
        lockedFile = url
        unlock = ""
        asking = true
      } else {
        run { candidate = Candidate(archive: try await store.read(url)) }
      }
    }
    .alert("Sicherung entsperren", isPresented: $asking) {
      SecureField("Passwort", text: $unlock)
      Button("Abbrechen", role: .cancel) { unlock = ""; lockedFile = nil }
      Button("Öffnen") {
        guard let url = lockedFile else { return }
        let secret = unlock
        unlock = ""
        lockedFile = nil
        run { candidate = Candidate(archive: try await store.read(url, password: secret)) }
      }
    }
    .sheet(item: $candidate) { item in
      BackupPreview(backup: item.archive, store: store, menu: $menu)
    }
  }

  private func run(_ action: @escaping @MainActor () async throws -> Void) {
    guard !busy else { return }
    busy = true
    feedback = nil
    Task {
      defer { busy = false }
      do { try await action() } catch {
        feedback = (error as? BackupError)?.rawValue ?? "Datei konnte nicht verarbeitet werden."
      }
    }
  }
}

/// Import each category only on demand. A conflict in one does not prevent
/// restoring another and looking at the preview never changes local files.
private struct BackupPreview: View {
  let backup: LocalBackup
  let store: BackupStore
  @Binding var menu: String
  @Environment(\.dismiss) private var dismiss
  @State private var plans = false
  @State private var checking = true
  @State private var writing = false
  @State private var summary: BackupStore.Preview?
  @State private var issue: String?
  @State private var restored = false
  @State private var profileCount: Int?
  @State private var profileIssue = false
  @State private var garageDone = false
  @State private var replaceMenu = false
  @State private var failure: String?

  var body: some View {
    NavigationStack {
      Form {
        Section {
          Text("OpenSAB iOS · Format \(backup.version)")
          Text("Wähle die Bereiche einzeln aus. Bereits vorhandene Fahrten, Pläne und Profile bleiben erhalten.")
            .font(.subheadline).foregroundStyle(.secondary)
        }
        if !backup.rides.isEmpty { rideSelection }
        if let profiles = backup.profiles {
          Section("Cockpit-Profile") {
            ForEach(profiles.entries) { profile in Text(verbatim: profile.name) }
            if profileIssue {
              Text(BackupError.profiles.rawValue)
            } else if let profileCount, profileCount > 0 {
              Button("Neue Profile ergänzen (\(profileCount))") {
                do {
                  let repo = ClusterProfileStore()
                  let saved = try repo.load()
                  let updated = try backup.mergedProfiles(with: saved)
                  guard updated.entries.count - saved.entries.count == profileCount
                  else { throw BackupError.changed }
                  try repo.save(updated, replacing: saved)
                  self.profileCount = 0
                } catch { failure = error.localizedDescription }
              }
            } else if profileCount == 0 { Label("Alle Profile vorhanden", systemImage: "checkmark") }
          }
        }
        if let bikes = backup.bikes { garage(bikes) }
        Section("Simulationsmenü") {
          Text(CockpitLayout(stored: backup.menu).visible.map { $0.feature.label }.joined(separator: " · "))
          if backup.menu == CockpitLayout(stored: menu).stored {
            Label("Menü bereits vorhanden", systemImage: "checkmark")
          } else {
            Button("Menü ersetzen", role: .destructive) { replaceMenu = true }
              .confirmationDialog("Aktuelles Simulationsmenü ersetzen?", isPresented: $replaceMenu,
                titleVisibility: .visible) {
                Button("Ersetzen", role: .destructive) { menu = backup.menu }
                Button("Abbrechen", role: .cancel) {}
              }
          }
        }
      }
      .disabled(writing)
      .navigationTitle("Vorschau der Sicherung")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button("Fertig") { dismiss() }.disabled(writing)
        }
      }
      .onAppear {
        guard backup.profiles != nil else { return }
        do {
          let saved = try ClusterProfileStore().load()
          profileCount = try backup.mergedProfiles(with: saved).entries.count - saved.entries.count
        } catch { profileIssue = true }
      }
      .alert("Wiederherstellung fehlgeschlagen", isPresented: Binding(
        get: { failure != nil }, set: { if !$0 { failure = nil } })) {
        Button("OK") { failure = nil }
      } message: { Text(failure ?? "") }
    }
    .interactiveDismissDisabled(writing)
    .task(id: plans) {
      guard !restored, !writing, !backup.rides.isEmpty else { return }
      checking = true
      issue = nil
      summary = nil
      do {
        let result = try await store.preview(backup, plans: plans)
        guard !Task.isCancelled else { return }
        summary = result
      } catch {
        guard !Task.isCancelled else { return }
        issue = error.localizedDescription
      }
      checking = false
    }
  }

  private var rideSelection: some View {
    Section("Fahrtenbuch") {
      LabeledContent("Fahrten im Archiv", value: String(backup.rides.count))
      if backup.planCount > 0 {
        Toggle("Tourpläne ergänzen (\(backup.planCount))", isOn: $plans)
          .disabled(restored || checking)
      }
      if checking || writing {
        ProgressView(checking ? "Lokale Dateien vergleichen" : "Ergänze Fahrtenbuch")
      } else if let issue {
        Text(issue)
      } else if let summary {
        LabeledContent("Neue Fahrten", value: String(summary.rides))
        LabeledContent("Neue Tourpläne", value: String(summary.plans))
        if restored || (summary.rides == 0 && summary.plans == 0) {
          Label(restored ? "Fahrtenbuch ergänzt" : "Auswahl bereits vorhanden", systemImage: "checkmark")
        } else {
          Button("Fahrtenbuch ergänzen") {
            writing = true
            let include = plans
            Task {
              defer { writing = false }
              do {
                try await store.merge(backup, plans: include, expected: summary)
                restored = true
              } catch { failure = error.localizedDescription }
            }
          }
        }
      }
      Text("Importierte Fahrten ändern keine Kilometerstände.")
        .font(.footnote).foregroundStyle(.secondary)
    }
  }

  private func garage(_ bikes: [BackupBike]) -> some View {
    Section("Motorräder und Wartung") {
      ForEach(bikes.indices, id: \.self) { i in
        LabeledContent(bikes[i].name, value: "\(bikes[i].kilometers) km")
      }
      if garageDone {
        Label("Wartung übernommen", systemImage: "checkmark")
      } else if !MaintenanceStore.shared.bikes.isEmpty || MaintenanceStore.shared.unreadable
          || MaintenanceReminders.shared.enabled || MaintenanceReminders.shared.asking {
        Text(BackupError.garage.rawValue)
      } else {
        Button("In leere Garage übernehmen") {
          do {
            try MaintenanceStore.shared.restoreEmptyGarage(bikes)
            garageDone = true
          } catch { failure = error.localizedDescription }
        }
      }
    }
  }
}
