import SABProtocol
import SABReceipt
import SwiftUI

/// A private, independent virtual BTU. It never uses the production feed or the player's controls.
struct CockpitLabView: View {
  @State private var demo = InteractiveSimulation()
  @State private var profiles: [ClusterProfiles.Profile] = []
  @State private var selection: UUID?
  @State private var reversedKeys: Set<UUID?> = []
  @State private var profileError = false
  @Environment(\.dynamicTypeSize) private var size

  private var status: SimulationStatus { demo.status }
  private var reversed: Bool { reversedKeys.contains(selection) }

  static func source(for layout: ClusterLayout) -> CockpitSources {
    // Limit this lab to the same three pages as the text-mode stand test.
    let pages = layout.stored + ",-volume,-garage,-sosTest"
    return CockpitSources(layout: CockpitLayout(stored: pages))
  }

  private func restart() {
    let custom = profiles.first { $0.id == selection }
    demo.stop()
    demo.configure(Self.source(for: custom?.layout ?? .load()))
    demo.start()
  }

  var body: some View {
    List {
      Section {
        panel
          .listRowInsets(EdgeInsets())
          .listRowBackground(Color.clear)
        if let page = status.page, let snapshot = page.cockpit {
          controls(page, snapshot)
            .disabled(status.busy)
        } else if status.phase == .hondaMenu {
          Button("Handymenü öffnen", systemImage: "arrow.uturn.backward") { demo.grant() }
            .accessibilityIdentifier("lab.grant")
        } else if !status.active {
          Button("Übung neu starten", systemImage: "arrow.clockwise") { restart() }
        }
      } header: {
        Label("Simulation · CB650R", systemImage: "motorcycle")
      } footer: {
        Text("Nur Beispieldaten. Die virtuelle Einheit bestätigt die Pakete. Symbole und Layout sind angenähert.")
      }

      if let page = status.page {
        Section {
          HStack(spacing: 8) {
            hint(.rest, "Pause", "flag.fill", page)
            hint(.rain, "Regen", "cloud.rain.fill", page)
            hint(.turn, "Abbiegen", "arrow.turn.up.right", page)
          }
          .disabled(status.busy)
          if let notice = page.notice {
            Text("Rückkehr nach \(notice.seconds) s oder mit Schließen.")
              .font(.subheadline)
              .foregroundStyle(.secondary)
          }
        } header: {
          Text("Hinweis einblenden")
        } footer: {
          Text("Abbiegen hat Vorrang vor Regen, Regen vor der Pause. Das Regen-Symbol liegt außerhalb des gemessenen Bereichs der Hinweisleiste und entfällt dort.")
        }
      }

      Section {
        Picker("Seitenprofil", selection: $selection) {
          Text("Aktuelle Auswahl").tag(nil as UUID?)
          ForEach(profiles) { profile in Text(verbatim: profile.name).tag(Optional(profile.id)) }
        }
        .onChange(of: selection) { restart() }
        .disabled(profiles.isEmpty)
        if profileError {
          Label("Gesicherte Profile sind momentan nicht lesbar.", systemImage: "exclamationmark.circle")
        }
        Toggle("Hoch und runter tauschen", isOn: Binding(
          get: { reversed },
          set: { enabled in
            if enabled { reversedKeys.insert(selection) } else { reversedKeys.remove(selection) }
          }))
          .accessibilityIdentifier("lab.reverse")
      } header: {
        Text("Tasten ausprobieren")
      } footer: {
        Text("Pro Profil getrennt, bis du das Labor verlässt. Das echte Motorrad und gespeicherte Einstellungen bleiben unverändert.")
      }

      Section("Virtuelle Verbindung") {
        if status.phase == .running {
          Button("Zum Honda-Menü", systemImage: "rectangle.portrait.and.arrow.right") {
            demo.returnToHonda()
          }.accessibilityIdentifier("lab.honda")
        }
        Button("Verbindung unterbrechen und erneuern", systemImage: "arrow.triangle.2.circlepath") {
          demo.reconnect()
        }
        .disabled(!status.canRestartLink)
        .accessibilityIdentifier("lab.reconnect")
        if let page = status.page, let snapshot = page.cockpit {
          LabeledContent("Grundseite", value: snapshot.opened ? "Detail · 0x01" : "Menü · 0x01")
          LabeledContent("Symbol-ID", value: String(snapshot.icon))
          if let notice = page.notice {
            LabeledContent("Hinweis · 0x02", value: notice.icon == 0 ? "Nur Text" : "Symbol \(notice.icon)")
          }
          if let command = status.command {
            LabeledContent("Zuletzt gesendet", value: "#\(command)")
          }
        }
      }
    }
    .navigationTitle("Cockpit-Labor")
    .navigationBarTitleDisplayMode(.inline)
    .onAppear {
      do { profiles = try ClusterProfileStore().load().entries }
      catch { profileError = true }
      restart()
    }
    .onDisappear { demo.stop() }
  }

  private var panel: some View {
    VStack(alignment: .leading, spacing: 16) {
      if let page = status.page, let shot = page.cockpit {
        HStack {
          Text(shot.header).font(.headline)
          Spacer()
          Text("\(shot.index + 1) / \(shot.count)").monospacedDigit()
        }
        .foregroundStyle(.white.opacity(0.85))
        Divider().overlay(.white.opacity(0.3))
        let layout = size.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading))
          : AnyLayout(HStackLayout(spacing: 20))
        layout {
          Image(systemName: Self.symbol(shot.icon))
            .font(.system(size: 44, weight: .semibold))
            .foregroundStyle(.orange)
            .frame(minWidth: 56)
            .accessibilityHidden(true)
          VStack(alignment: .leading, spacing: 5) {
            Text(shot.title)
              .font(.title.bold())
              .accessibilityIdentifier("lab.title")
            if !shot.detail.isEmpty {
              Text(shot.detail).font(.headline).foregroundStyle(.white.opacity(0.82))
            }
          }
        }
        .frame(minHeight: 75)
        if let notice = page.notice {
          HStack(spacing: 12) {
            if notice.icon != 0 {
              Image(systemName: Self.symbol(notice.icon)).accessibilityHidden(true)
            }
            Text(notice.text)
              .font(.headline)
              .accessibilityIdentifier("lab.notice")
          }
          .foregroundStyle(.black)
          .frame(maxWidth: .infinity, alignment: .leading)
          .padding(12)
          .background(.orange, in: RoundedRectangle(cornerRadius: 12))
        }
        Label(status.busy ? "Letzte Bestätigung · Aktualisierung läuft" : "Virtuell bestätigt",
          systemImage: status.busy ? "clock" : "checkmark.circle.fill")
          .font(.caption.weight(.medium))
          .foregroundStyle(.mint)
      } else {
        Text(status.title).font(.title2.bold()).accessibilityIdentifier("lab.state")
        Text(status.detail).font(.subheadline)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .padding(20)
    .foregroundStyle(.white)
    .background(
      LinearGradient(colors: [Color(red: 0.1, green: 0.19, blue: 0.27), .black],
        startPoint: .topLeading, endPoint: .bottomTrailing),
      in: RoundedRectangle(cornerRadius: 22))
  }

  @ViewBuilder private func controls(_ page: PageConfirmation, _ shot: CockpitSnapshot) -> some View {
    if page.notice != nil {
      Button("Schließen", systemImage: "xmark") { demo.press(.back, on: page) }
        .accessibilityIdentifier("lab.close")
    } else {
      HStack(spacing: 8) {
        if !shot.opened {
          key("Hoch", "chevron.up", "lab.up") {
            demo.press(reversed ? .next : .previous, on: page)
          }.disabled(shot.count < 2)
          key("Öffnen", "arrow.right", "lab.open") { demo.press(.select, on: page) }
          key("Runter", "chevron.down", "lab.down") {
            demo.press(reversed ? .previous : .next, on: page)
          }.disabled(shot.count < 2)
        } else if shot.feature == .music {
          key(shot.playing ? "Pause" : "Start", shot.playing ? "pause.fill" : "play.fill", "lab.play") {
            demo.press(.back, on: page)
          }
          key("Menü", "list.bullet", "lab.menu") { demo.press(.menu, on: page) }
          key("Weiter", "forward.end.fill", "lab.next") { demo.press(.select, on: page) }
        } else {
          key("Zurück", "chevron.left", "lab.previous") {
            demo.stepSample(forward: false, on: page)
          }
          key("Menü", "list.bullet", "lab.menu") { demo.press(.menu, on: page) }
          key("Weiter", "chevron.right", "lab.next") {
            demo.stepSample(forward: true, on: page)
          }
        }
      }
    }
  }

  private func hint(_ hint: DemoNotice, _ label: String, _ symbol: String, _ page: PageConfirmation)
    -> some View
  {
    key(label, symbol, "lab.hint.\(hint.priority)") { demo.showNotice(hint, on: page) }
      .disabled((page.notice?.priority ?? 0) >= hint.priority)
  }

  private func key(_ label: String, _ symbol: String, _ id: String, action: @escaping () -> Void)
    -> some View
  {
    Button(action: action) {
      VStack(spacing: 6) {
        Image(systemName: symbol).font(.title3)
        Text(label).font(.caption.weight(.medium)).multilineTextAlignment(.center)
      }.frame(maxWidth: .infinity, minHeight: 48)
    }
    .buttonStyle(.bordered)
    .accessibilityIdentifier(id)
  }

  private static func symbol(_ icon: Int32) -> String {
    switch icon {
    case 2: "location.north.fill"
    case 3: "music.note"
    case 10: "sun.max.fill"
    case 12, 90: "cloud.sun.fill"
    case 14: "cloud.rain.fill"
    case 40, 85: "flag.fill"
    case 44: "arrow.turn.up.right"
    case 53: "arrow.turn.up.left"
    default: "circle.dotted"
    }
  }
}
