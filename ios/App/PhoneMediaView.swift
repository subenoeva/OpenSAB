import MediaPlayer
import SwiftUI

struct PhoneMediaView: View {
  let foregroundNavigation: Bool
  let enabled: Bool
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var scenePhase
  @Binding var media: PhoneMedia
  @Binding var setup: Bool

  var body: some View {
    Section {
      HStack(spacing: 0) {
        ForEach(PhoneMedia.Command.allCases, id: \.self) { command in
          Button {
            guard scenePhase == .active, let request = media.begin(command, enabled: enabled)
            else { return }
            openURL(request.url) { accepted in
              if !accepted { media.unavailable(request.id) }
            }
          } label: {
            Label(command.title, systemImage: command.symbol)
              .labelStyle(.iconOnly)
              .font(.title2)
              .frame(maxWidth: .infinity, minHeight: 54)
              .contentShape(Rectangle())
          }
          .accessibilityIdentifier("phone.\(command)")
        }
      }
      .buttonStyle(.borderless)
      .disabled(!enabled || media.pending != nil)
      if let pending = media.pending {
        ProgressView("Warte auf „\(pending.command.rawValue)“ …")
      } else if let notice = media.notice {
        Text(notice).font(.footnote).accessibilityIdentifier("phone.notice")
      }
      Button(
        enabled ? "Kurzbefehle verwalten" : "Kurzbefehle einrichten",
        systemImage: "square.stack.3d.up"
      ) { setup = true }
      .accessibilityIdentifier("phone.setup")
      if foregroundNavigation {
        Label("Ein App-Wechsel kann die GPS-Navigation pausieren.", systemImage: "location.slash")
          .font(.footnote)
      }
    } header: {
      Text("Aktueller Player")
    } footer: {
      Text(
        "Starte zuerst Musik, etwa in YouTube Music. Für die drei Tasten öffnet iOS kurz die App „Kurzbefehle“. Welche Befehle funktionieren, hängt vom Player ab."
      )
      .fixedSize(horizontal: false, vertical: true)
    }
    Section {
      #if targetEnvironment(simulator)
        Label("Lautstärkeregler auf dem iPhone verfügbar", systemImage: "speaker.wave.2")
          .accessibilityIdentifier("phone.simulator")
      #else
        HStack {
          Image(systemName: "speaker.fill").accessibilityHidden(true)
          PhoneVolume().frame(maxWidth: .infinity).frame(height: 44)
          Image(systemName: "speaker.wave.3.fill").accessibilityHidden(true)
        }
        .foregroundStyle(.secondary)
      #endif
    } header: {
      Text("Medienlautstärke")
    } footer: {
      Text(
        "Nutze den Regler oder die Lautstärketasten des iPhones. Bei manchen Ausgaben lässt sich die Lautstärke nur am verbundenen Gerät ändern."
      )
      .fixedSize(horizontal: false, vertical: true)
    }

    Section {
      Label("Ohne Kurzbefehle", systemImage: "switch.2").font(.headline)
      Text(
        "Wische von rechts oben nach unten. Im Kontrollzentrum kannst du den aktiven Player direkt bedienen und die Audioausgabe wählen."
      )
      .font(.subheadline)
    }
  }
}

/// Let iOS own all volume changes, including route-specific availability.
private struct PhoneVolume: UIViewRepresentable {
  func makeUIView(context: Context) -> MPVolumeView {
    let view = MPVolumeView(frame: .zero)
    view.setContentHuggingPriority(.defaultLow, for: .horizontal)
    view.accessibilityIdentifier = "phone.volume"
    return view
  }
  func updateUIView(_ uiView: MPVolumeView, context: Context) {}
}

struct PhoneMediaSetup: View {
  @Binding var enabled: Bool
  @Environment(\.dismiss) private var dismiss
  @State private var exporting = false
  private let templates = PhoneMedia.Command.allCases.compactMap(\.file)

  private var hasTemplates: Bool { templates.count == PhoneMedia.Command.allCases.count }

  var body: some View {
    NavigationStack {
      List {
        Section {
          if hasTemplates {
            Button("Alle Vorlagen sichern", systemImage: "folder.badge.plus") { exporting = true }
              .accessibilityIdentifier("template.export")
            Text(
              "Öffne die drei Dateien einzeln in „Dateien“. Prüfe jede Aktion und füge den Kurzbefehl mit dem angezeigten Namen hinzu."
            )
          } else {
            Text("Lege in „Kurzbefehle“ drei Kurzbefehle an. Übernimm jeweils den Namen und wähle die darunter angegebene Aktion.")
              .accessibilityIdentifier("template.manual")
          }
          ForEach(PhoneMedia.Command.allCases, id: \.self) { command in
            HStack {
              VStack(alignment: .leading, spacing: 5) {
                Text(command.rawValue).font(.headline).textSelection(.enabled)
                Text(command.title).font(.subheadline).foregroundStyle(.secondary)
              }
              Spacer()
              if hasTemplates, let file = command.file {
                ShareLink(item: file, preview: SharePreview(command.rawValue)) {
                  Image(systemName: "square.and.arrow.up").frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Vorlage für \(command.title) teilen")
                .accessibilityIdentifier("template.\(command)")
              }
            }
          }
        } header: {
          Text("1 · Kurzbefehle hinzufügen")
        } footer: {
          Text("Wähle bei „OpenSAB Back“ den vorherigen Titel statt des Titelanfangs.")
            .fixedSize(horizontal: false, vertical: true)
        }

        Section {
          Text(
            "Prüfe die drei Namen und Aktionen. iOS kann auch eigene, gleichnamige Kurzbefehle ausführen. OpenSAB kann deren Inhalt nicht prüfen."
          )
          Toggle("Medientasten verwenden", isOn: $enabled)
            .accessibilityIdentifier("phone.enable")
        } header: {
          Text("2 · Tasten freischalten")
        } footer: {
          Text(
            "Nur Antippen startet einen Kurzbefehl. Die App übergibt keine Musikdaten. Die mittlere Taste wechselt zwischen Wiedergabe und Pause."
          )
          .fixedSize(horizontal: false, vertical: true)
        }
      }
      .navigationTitle("Kurzbefehle")
      .navigationBarTitleDisplayMode(.inline)
      .sheet(isPresented: $exporting) { TemplateExport(files: templates) }
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button("Fertig") { dismiss() }.accessibilityIdentifier("phone.done")
        }
      }
    }
  }
}

private struct TemplateExport: UIViewControllerRepresentable {
  let files: [URL]

  func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
    UIDocumentPickerViewController(forExporting: files, asCopy: true)
  }

  func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}
}
