import CoreBluetooth
import SABProtocol
import SABSession
import SwiftUI
import UniformTypeIdentifiers

@MainActor final class LaunchDelegate: NSObject, UIApplicationDelegate {
  let radio = BluetoothController()
  let recording = RecordingModel()
  var restored = false
  func applicationProtectedDataDidBecomeAvailable(_ application: UIApplication) {
    SessionHistory.shared.retryAfterUnlock()
  }
  func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    LiveTour.clearOrphans()
    radio.onSessionEnd = { [weak recording] in recording?.connectionChanged(false) }
    if ReconnectPolicy().intended != nil {
      restored = true
      radio.activate(restoring: true)
    }
    return true
  }
}
@main struct OpenSABApp: App {
  @UIApplicationDelegateAdaptor(LaunchDelegate.self) var delegate
  var body: some Scene {
    WindowGroup {
      Dashboard(radio: delegate.radio, hardware: delegate.restored, recording: delegate.recording)
        .defaultAppStorage(AppData.preferences)
        .modifier(MusicSessionObserver())
    }
  }
}

/// UI tests start without the previous phone connection, location, menu or reminder state.
enum AppData {
  private static let suite = "OpenSAB.CockpitUITests"
  private static let testRoot: URL? = {
    #if DEBUG
      if ProcessInfo.processInfo.arguments.contains("-isolatedCockpit") {
        UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite)
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
      }
    #endif
    return nil
  }()
  static var preferences: UserDefaults {
    guard testRoot != nil else { return .standard }
    return UserDefaults(suiteName: suite)!
  }
  static var support: URL { testRoot ?? .applicationSupportDirectory }
  static var cache: URL { testRoot ?? .cachesDirectory }
}

struct Export: FileDocument {
  static let readableContentTypes: [UTType] = [.json]
  let data: Data
  init(_ report: some Encodable) throws {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
    data = try encoder.encode(report)
  }
  init(configuration: ReadConfiguration) throws {
    data = configuration.file.regularFileContents ?? Data()
  }
  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: data)
  }
}

struct Dashboard: View {
  @Bindable var radio: BluetoothController
  @State var hardware: Bool
  let recording: RecordingModel
  private var riding: Bool { radio.session.active || recording.active }
  @State private var simulationEngine = SessionEngine.swift
  @State private var simulation = Session(simulation: true)
  @State private var btu = SimulatedBTU()
  @State private var scenario = SimulatedBTU.Scenario.normal
  @State private var document: Export?
  @State private var weather = WeatherModel.shared
  @State private var exporting = false
  @State private var failed = false
  @Environment(\.scenePhase) private var scenePhase
  private var s: Session { hardware ? radio.session : simulation }

  @State private var diagnosis = false
  @State private var routing = HubRouter.shared
  @AppStorage("hub.rideOnConnection") private var rideOnConnection = false

  var body: some View {
    RideHub(radio: radio, recording: recording, routing: routing, diagnosis: $diagnosis)
      .fullScreenCover(isPresented: $diagnosis, onDismiss: {
        radio.stopScan()
        if !hardware { simulation.stop() }
        routing.diagnosticsClosed(granted: radio.session.phase == .running && radio.session.verified,
          enabled: rideOnConnection && scenePhase == .active)
      }) { diagnostics }
      .onChange(of: radio.session.phase) { _, phase in
        routing.displayChanged(granted: phase == .running && radio.session.verified,
          covered: diagnosis, enabled: rideOnConnection && scenePhase == .active)
      }
    .onChange(of: radio.session.active && radio.session.verified, initial: true) { _, real in
      recording.connectionChanged(real)
    }
    .onChange(of: riding, initial: true) { _, active in
      MaintenanceReminders.shared.connectionChanged(active)
    }
    .onChange(of: scenePhase, initial: true) { _, phase in
      recording.foregroundChanged(phase == .active)
      if phase == .active {
        MaintenanceReminders.shared.connectionChanged(riding)
      } else {
        radio.stopScan()
      }
    }
  }

  private var diagnostics: some View {
    NavigationStack {
      List {
        Picker("Betriebsart", selection: $hardware) {
          Text("Simulation").tag(false)
          Text("Motorrad").tag(true)
        }.pickerStyle(.segmented).listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
        Section {
          display.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
          if s.phase == .returned {
            Label(
              hardware
                ? "Verbunden. Öffne das Handymenü am Motorrad, um fortzufahren."
                : "Die Simulation wartet auf die nächste Displayfreigabe.",
              systemImage: "pause.circle"
            )
            .font(.subheadline)
          }
          if let reason = s.report.reason {
            Label(
              reason, systemImage: s.phase == .failed ? "exclamationmark.triangle" : "info.circle"
            )
            .font(.subheadline).foregroundStyle(s.phase == .failed ? Color.red : Color.secondary)
          }
        }
        if hardware {
          if radio.engine == .kmp && radio.clusterEnabled && !radio.diagnostic && s.active {
            ClusterControls(radio: radio)
          } else if s.phase == .running && s.verified && !radio.diagnostic {
            Section {
              mirrorButtons(s)
            } header: {
              Text("Anzeigetest · nur im Stand")
            } footer: {
              Text(
                "Der Spiegel zeigt die zuletzt bestätigte Seite. Das iPhone kann den Bildschirm des Motorrads nicht auslesen."
              )
            }
          }
          bluetooth
        } else {
          simulator
          if !simulation.active {
            Section {
              NavigationLink {
                KMPSimulationView()
              } label: {
                Label("KMP-Simulation", systemImage: "steeringwheel")
              }
              NavigationLink {
                ClusterPreview()
              } label: {
                Label("Cockpit-Menü im Stand", systemImage: "display")
              }.accessibilityIdentifier("cluster.offline")
              NavigationLink {
                CockpitPreview()
              } label: {
                Label("Cockpit-Vorschau", systemImage: "dpad")
              }
              NavigationLink {
                HondaServiceDetails(overview: .example, example: true)
              } label: {
                Label("Dienstübersicht · Beispiel", systemImage: "list.bullet.indent")
              }.accessibilityIdentifier("services.example")
            } footer: {
              Text(
                "In der KMP-Simulation kannst du das Menü anpassen, GPX-Strecken abspielen und Wetter für einen Ort abrufen."
              )
            }
          }
        }
        Section("Auf diesem iPhone") {
          NavigationLink {
            RideLogView(savedID: recording.savedID)
          } label: {
            Label("Fahrtenbuch", systemImage: "map")
          }.accessibilityIdentifier("rides.open")
          NavigationLink {
            RecordingView(model: recording)
          } label: {
            Label(
              recording.creditError != nil
                ? "Wartung prüfen" : recording.active ? recording.status : "Fahrt aufzeichnen",
              systemImage: recording.active ? "record.circle.fill" : "record.circle")
          }.accessibilityIdentifier("recording.open")
          NavigationLink {
            MaintenanceView(connected: riding)
          } label: {
            Label("Wartung", systemImage: "wrench.and.screwdriver")
          }
          NavigationLink {
            MusicView()
          } label: {
            Label("Musik", systemImage: "music.note")
          }.accessibilityIdentifier("music.open")
          NavigationLink {
            MediaDiagnosticsView(radio: radio)
          } label: {
            Label("Mediendiagnose", systemImage: "waveform")
          }.accessibilityIdentifier("media.diagnostics")
          NavigationLink {
            BackupView()
          } label: {
            Label("Lokale Sicherung", systemImage: "externaldrive")
          }
        }
        Section("Unterwegs") {
          NavigationLink {
            HomeView()
          } label: {
            Label("Nach Hause", systemImage: "house")
          }.accessibilityIdentifier("home.open")
          NavigationLink {
            WeatherView(model: weather, canShare: true)
          } label: {
            Label("Wetter", systemImage: "cloud.sun")
          }.accessibilityIdentifier("weather.open")
          NavigationLink {
            TourContactsView()
          } label: {
            Label("Telefon & Nachrichten", systemImage: "bubble.left.and.bubble.right")
          }.accessibilityIdentifier("contacts.open")
        }
        Section("Sitzung") {
          LabeledContent("Bluetooth", value: hardware ? radio.permission : "Nicht benötigt")
          LabeledContent(
            "Verbindung", value: hardware ? radio.state : (s.active ? "Simuliert" : "Inaktiv"))
          if let engine = s.report.engine {
            LabeledContent("Steuerung", value: engine)
          }
          LabeledContent("Sitzungsprüfung", value: s.verified ? "Bestätigt" : "–")
          LabeledContent("Tasten & Farben", value: "\(s.count) / 27")
          LabeledContent("Letzter Befehl", value: s.lastCommand)
          LabeledContent("Eingaben", value: "\(s.report.inputs) · \(s.lastInput)")
          LabeledContent("Gesendet", value: s.sent)
          LabeledContent("Bestätigt", value: s.confirmed)
        }
        if s.series != "–" {
          Section("Cockpit") {
            LabeledContent("Serie", value: s.series)
            LabeledContent("Firmware", value: s.firmware ?? "Unbekannt")
            LabeledContent("Schaltertyp", value: s.switches.map(String.init) ?? "–")
            LabeledContent(
              "Display", value: s.display.map { String(format: "%02X", $0) }.joined(separator: " "))
          }
        }
        if s.profile.withResponse > 0 || !s.profile.services.isEmpty {
          Section("Schreibgrenzen") {
            LabeledContent("Mit Antwort", value: "\(s.profile.withResponse) Byte")
            LabeledContent("Ohne Antwort", value: "\(s.profile.withoutResponse) Byte")
          }
          Section("Dienstprüfung") {
            ForEach(Service.allCases, id: \.self) { service in
              DisclosureGroup(
                service.label + (s.profile.services.contains(service) ? " ✓" : " · fehlt")
              ) {
                ForEach(Channel.allCases.filter { $0.service == service }, id: \.self) { c in
                  LabeledContent(
                    String(describing: c),
                    value: s.profile.properties[c]?.map(\.rawValue).sorted().joined(separator: ", ")
                      ?? "Fehlt"
                  ).font(.caption)
                }
              }
            }
          }
        }
        if !s.report.entries.isEmpty {
          Section {
            NavigationLink("Protokoll ansehen") {
              LogView(session: s).safeAreaInset(edge: .top, spacing: 0) { grantBanner }
            }
            Button("JSON sichern", systemImage: "square.and.arrow.down") {
              do {
                document = try Export(s.report)
                exporting = true
              } catch { failed = true }
            }
          } footer: {
            Text(
              "Enthält relative Zeiten und Diagnosewerte. Gerätekennungen und Schlüssel bleiben auf dem iPhone."
            )
          }
        }
      }
      .navigationTitle("OpenSAB").navigationBarTitleDisplayMode(.inline)
      .safeAreaInset(edge: .top, spacing: 0) { grantBanner }
      .toolbar {
        ToolbarItem(placement: .topBarLeading) {
          Button("Fertig") { diagnosis = false }.accessibilityIdentifier("hub.close")
        }
        ToolbarItem(placement: .topBarTrailing) {
          if s.active || (hardware && (radio.busy || radio.scanning)) {
            Button("Trennen", role: .destructive) {
              if hardware { radio.stop() } else { simulation.stop() }
            }
          }
        }
      }
      .onChange(of: hardware) {
        if hardware {
          simulation.stop()
          radio.activate()
        } else {
          radio.stop()
        }
      }
      .fileExporter(
        isPresented: $exporting, document: document, contentType: .json,
        defaultFilename: hardware ? "OpenSAB-Motorrad" : "OpenSAB-Simulation"
      ) {
        if case .failure = $0 { failed = true }
      }
      .alert("Export fehlgeschlagen", isPresented: $failed) { Button("OK") {} }
    }
  }

  @ViewBuilder private var grantBanner: some View {
    if let hint = s.grantHint {
      HStack(alignment: .top, spacing: 12) {
        Image(systemName: hint == .automatic ? "hourglass" : "dpad").font(.title2).foregroundStyle(
          hardware ? Color.orange : .blue
        )
        .accessibilityHidden(true)
        VStack(alignment: .leading, spacing: 4) {
          Text(hardware ? "Displayfreigabe steht aus" : "Simulation · Freigabe steht aus")
            .font(.headline)
          Text(
            hardware
              ? (hint == .automatic
                ? "OpenSAB fragt das Display automatisch an. Warte noch kurz, ohne eine Taste zu drücken."
                : "Das Motorrad ist verbunden. Öffne im Stand mit dem Steuerkreuz das Handymenü (RoadSync).")
              : "Die virtuelle Bluetooth-Einheit hat das Display noch nicht freigegeben."
          )
          .font(.subheadline)
          if hint == .retryAvailable {
            Button("Anzeige erneut anfordern") { s.retryDisplayRequest() }
              .buttonStyle(.borderedProminent)
              .padding(.top, 4)
          }
          if !hardware {
            Button("Freigabe simulieren") { btu.input(.grant) }
              .buttonStyle(.bordered)
              .padding(.top, 4)
          }
        }
      }
      .padding(16)
      .frame(maxWidth: .infinity, alignment: .leading)
      .background(.regularMaterial)
      .overlay(alignment: .bottom) { Divider() }
    }
  }

  private var display: some View {
    VStack(alignment: .leading, spacing: 14) {
      HStack {
        Label(
          hardware ? "MOTORRAD" : "SIMULATION",
          systemImage: hardware ? "motorcycle" : "desktopcomputer")
        Spacer()
        if s.active, let engine = s.report.engine {
          Text(engine).accessibilityIdentifier("active.engine")
        } else {
          Text("CB650R")
        }
      }.font(.caption.bold()).tracking(1).foregroundStyle(hardware ? Color.orange : Color.cyan)
      VStack(alignment: .leading, spacing: 4) {
        Text(
          hardware && s.phase == .diagnosis && radio.diagnostic
            ? "Nur Dienstprüfung" : (s.confirmed == "–" ? "OpenSAB iOS" : s.confirmed)
        ).font(
          .system(.largeTitle, design: .rounded, weight: .bold)
        )
        .accessibilityIdentifier("page")
        Text(
          hardware && s.phase == .diagnosis && radio.diagnostic
            ? "Verbunden · Kein Anzeigetest"
            : (s.phase == .idle && hardware ? radio.state : s.phase.rawValue)
        )
        .font(.subheadline.weight(.medium)).foregroundStyle(.white.opacity(0.82))
      }
      HStack(spacing: 4) {
        ForEach(0..<27, id: \.self) { i in
          Capsule().fill(
            i < s.count ? (hardware ? Color.orange : Color.cyan) : Color.white.opacity(0.2)
          ).frame(height: 5)
        }
      }.accessibilityHidden(true)
    }
    .padding(20).foregroundStyle(.white)
    .background(
      LinearGradient(
        colors: [
          Color(red: 0.12, green: 0.18, blue: 0.25), Color(red: 0.04, green: 0.07, blue: 0.12),
        ], startPoint: .topLeading, endPoint: .bottomTrailing))
  }
  private func enginePicker(_ selection: Binding<SessionEngine>) -> some View {
    Picker("Sitzungssteuerung", selection: selection) {
      ForEach(SessionEngine.allCases, id: \.self) { Text($0.rawValue).tag($0) }
    }
    .accessibilityIdentifier("session.engine")
  }

  private func mirrorButtons(_ session: Session) -> some View {
    let confirmed = session.mirrorPage
    return HStack {
      Button("Zurück", systemImage: "chevron.left") {
        if let confirmed { session.pressMirror(.previous, on: confirmed) }
      }
      Spacer()
      Button("Weiter", systemImage: "chevron.right") {
        if let confirmed { session.pressMirror(.next, on: confirmed) }
      }
    }.buttonStyle(.bordered).disabled(confirmed == nil)
  }

  @ViewBuilder private var simulator: some View {
    Section {
      if simulation.active {
        mirrorButtons(simulation)
        if simulation.phase == .returned {
          Button("Handymenü öffnen", systemImage: "iphone") { btu.input(.grant) }
        } else {
          Button("Zum Honda-Menü", systemImage: "arrow.uturn.backward") { btu.input(.honda) }
            .disabled(simulation.phase != .running)
        }
        Button("Zündungswechsel simulieren", systemImage: "arrow.triangle.2.circlepath") {
          let paused = simulation.phase == .returned
          btu.interrupt(.lost)
          SessionHistory.shared.begin(session: simulation)
          simulation.connectingToDevice()
          simulation.begin(btu, profile: btu.profile, vault: btu.vault, resumeInHondaMenu: paused)
        }.disabled(simulation.phase != .running && simulation.phase != .returned)
      } else {
        enginePicker($simulationEngine)
        Picker("Testfall", selection: $scenario) {
          ForEach(SimulatedBTU.Scenario.allCases, id: \.self) { Text($0.rawValue).tag($0) }
        }
        .accessibilityIdentifier("scenario")
        Button {
          if btu.scenario != scenario { btu = SimulatedBTU() }
          btu.scenario = scenario
          simulation = simulationEngine.makeSession(simulation: true)
          SessionHistory.shared.begin(session: simulation)
          simulation.onEnd = { [weak session = simulation] _ in
            if let session { SessionHistory.shared.record(session: session, diagnostic: false) }
          }
          simulation.begin(btu, profile: btu.profile, vault: btu.vault)
        } label: {
          Label("Simulation starten", systemImage: "play.fill").frame(maxWidth: .infinity)
        }
        .buttonStyle(.borderedProminent).controlSize(.large)
      }
    } header: {
      Text("Virtuelles Cockpit")
    } footer: {
      Text("Offline mit simulierten Lenkerbefehlen. Es besteht keine Verbindung zum Motorrad.")
    }
  }
  @ViewBuilder private var bluetooth: some View {
    Section {
      LabeledContent("Bluetooth", value: radio.permission)
      Toggle(isOn: $radio.diagnostic) {
        VStack(alignment: .leading, spacing: 4) {
          Text("Nur Dienste prüfen")
          Text(
            radio.diagnostic
              ? (radio.busy
                ? "Für den Anzeigetest erst trennen, dann ausschalten."
                : "Für den Anzeigetest vor dem Verbinden ausschalten.")
              : (radio.engine == .kmp && radio.clusterEnabled
                ? "Cockpit-Menü im Stand" : "Anzeigetest mit Test A und B")
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
      }.disabled(!radio.canStart)
      if !radio.diagnostic {
        enginePicker(Binding(get: { radio.engine }, set: radio.chooseEngine))
          .disabled(!radio.canStart)
        if radio.engine == .kmp {
          ClusterChoice(radio: radio)
          Text(
            "KMP ist am Motorrad noch ungeprüft. Für Swift zuerst trennen und dann neu verbinden."
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
      }
      if radio.busy {
        Text(radio.state)
      } else if radio.scanning {
        Button("Suche beenden") { radio.stopScan() }
      } else {
        Group {
          Button("SAB-Dienste suchen", systemImage: "magnifyingglass") { radio.scan(all: false) }
          Button("Ohne Filter suchen · 12 s") { radio.scan(all: true) }
          if radio.known { Button("Letztes Gerät verbinden") { radio.useKnown() } }
        }.disabled(!radio.canStart)
      }
      if radio.overviewAvailable {
        overviewControls
      }
      if !radio.busy && s.phase != .idle { Text(radio.state).font(.subheadline) }
      ForEach(radio.candidates, id: \.identifier) { peer in
        Button {
          radio.select(peer)
        } label: {
          LabeledContent(
            peer.name ?? "Unbenannt", value: String(peer.identifier.uuidString.suffix(6)))
        }
      }
    } header: {
      Text("Motorrad · nur im Stand")
    } footer: {
      Text(
        radio.diagnostic
          ? "Nur Dienste und Eigenschaften. Wähle ausschließlich dein Motorrad."
          : "Die Auswahl startet die Sitzungsprüfung und den Anzeigetest. RoadSync vorher beenden. Bestehende Kopplungen bleiben gespeichert."
      )
    }
  }
  @ViewBuilder private var overviewControls: some View {
    switch radio.overview {
    case .idle:
      Button("Alle Dienste prüfen", systemImage: "list.bullet.indent") {
        radio.checkOverview()
      }.accessibilityIdentifier("services.check")
      Text(
        "Optional für dieses Motorrad. Prüft nur die von iOS sichtbaren Dienste und Eigenschaften. Keine Messwerte. Die Übersicht bleibt bis zum Trennen lokal und fehlt im JSON-Export."
      )
      .font(.footnote).foregroundStyle(.secondary)
    case .checking:
      ProgressView("Dienste prüfen · bis zu 20 s")
      Text("Zum Abbrechen oben auf „Trennen“ tippen.").font(.footnote)
    case .finished(let result):
      NavigationLink {
        if case .finished(let current) = radio.overview {
          HondaServiceDetails(overview: current)
        } else {
          ContentUnavailableView(
            "Verbindung beendet", systemImage: "antenna.radiowaves.left.and.right.slash")
        }
      } label: {
        VStack(alignment: .leading, spacing: 4) {
          Text("Dienstübersicht")
          Text("\(result.entries.count) sichtbar · \(result.additional) zusätzlich")
            .font(.subheadline).foregroundStyle(.secondary)
          if result.failed > 0 {
            Text("Merkmale unvollständig").font(.footnote).foregroundStyle(.orange)
          }
        }
      }
    case .failed(let reason):
      Label(
        "Dienstübersicht unvollständig · \(reason.rawValue). Für einen neuen Versuch trennen und erneut verbinden.",
        systemImage: "exclamationmark.triangle"
      )
      .font(.footnote).foregroundStyle(.orange)
    }
  }
}
struct LogView: View {
  let session: Session
  var body: some View {
    List(Array(session.report.entries.enumerated()), id: \.offset) { _, e in
      VStack(alignment: .leading) {
        Text("\(e.ms) ms · \(e.phase)").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
        Text(e.event + (e.code.map { " · Code \($0)" } ?? ""))
      }
    }.navigationTitle(session.report.simulation ? "Simulation" : "Motorrad")
  }
}
