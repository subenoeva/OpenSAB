import SwiftUI
import SABSession

enum HubArea: String, CaseIterable {
  case overview = "Übersicht", tours = "Touren", ride = "Fahren", log = "Fahrtenbuch", garage = "Garage"
}

@MainActor @Observable final class HubRouter {
  static let shared = HubRouter()
  var area = HubArea.overview
  private var roots: Set<HubArea> = [.overview]
  var atRoot: Bool { roots.contains(area) }

  private var pendingRide = false

  func displayChanged(granted: Bool, covered: Bool, enabled: Bool) {
    pendingRide = granted && enabled && area == .overview && covered
    if granted && enabled && area == .overview && atRoot && !covered { area = .ride }
  }

  func diagnosticsClosed(granted: Bool, enabled: Bool) {
    defer { pendingRide = false }
    if pendingRide && granted && enabled && area == .overview { area = .ride }
  }

  func visible(_ area: HubArea, _ shown: Bool) {
    if shown { roots.insert(area) } else { roots.remove(area) }
  }

  enum RoutingError: LocalizedError {
    case inDetail
    var errorDescription: String? { "Bitte zuerst die geöffnete Ansicht in OpenSAB schließen." }
  }

  func open(_ destination: HubArea) throws {
    guard atRoot else { throw RoutingError.inDetail }
    area = destination
  }
}

private extension View {
  func hubRoot(_ area: HubArea, _ router: HubRouter) -> some View {
    onAppear { router.visible(area, true) }.onDisappear { router.visible(area, false) }
  }
}

struct RideHub: View {
  let radio: BluetoothController
  let recording: RecordingModel
  @Bindable var routing: HubRouter
  @Binding var diagnosis: Bool
  @AppStorage("hub.rideOnConnection") private var automatic = false
  @AppStorage("hub.layout.v1") private var home = ""
  @State private var confirmStop = false
  @State private var store = RideStore()
  @State private var rides: [RideStore.Entry] = []
  @State private var listError = false
  private let weather = WeatherModel.shared
  private var riding: Bool { radio.session.active || recording.active }
  private var connected: Bool { radio.session.active && radio.session.verified }
  private var disconnectable: Bool { radio.busy || radio.scanning || radio.session.active }

  var body: some View {
    TabView(selection: $routing.area) {
      Tab("Übersicht", systemImage: "gauge.with.dots.needle.67percent", value: HubArea.overview) {
        NavigationStack {
          overview.hubRoot(.overview, routing)
        }
      }
      Tab("Touren", systemImage: "map", value: HubArea.tours) {
        NavigationStack { tours.hubRoot(.tours, routing) }
      }
      Tab("Fahren", systemImage: "motorcycle", value: HubArea.ride) {
        NavigationStack { ride.hubRoot(.ride, routing) }
      }
      Tab("Fahrtenbuch", systemImage: "book.closed", value: HubArea.log) {
        NavigationStack { RideLogView(savedID: recording.savedID).hubRoot(.log, routing) }
      }
      Tab("Garage", systemImage: "wrench.and.screwdriver", value: HubArea.garage) {
        NavigationStack { garage.hubRoot(.garage, routing) }
      }
    }
    .confirmationDialog("Motorrad trennen?", isPresented: $confirmStop, titleVisibility: .visible) {
      Button("Trennen", role: .destructive) { radio.stop() }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text("Die automatische Wiederverbindung endet. Eine automatische Aufnahme kann dadurch enden.")
    }
  }

  private var overview: some View {
    List {
      banner.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
      Section("Schnellzugriff") {
        let needsAttention = recording.active || recording.pending || recording.creditError != nil
        ForEach(HomeLayout(stored: home).visible(recordingNeedsAttention: needsAttention)) {
          item in shortcut(item)
        }
      }
      if let ride = rides.first {
        Section("Zuletzt hinzugefügt") { rideLink(ride) }
      } else if listError { Text("Fahrten konnten nicht geladen werden.") }
    }
    .navigationTitle("OpenSAB")
    .toolbar {
      NavigationLink { HomeEditor(saved: $home) } label: {
        Label("Übersicht anpassen", systemImage: "slider.horizontal.3")
      }.accessibilityIdentifier("hub.edit")
    }
    .task(id: recording.savedID) { await reload() }
    .refreshable { await reload() }
  }

  @ViewBuilder private func shortcut(_ item: HomeLayout.Item) -> some View {
    switch item {
    case .tours:
      Button { routing.area = .tours } label: {
        Label("Tour vorbereiten", systemImage: "map")
      }.accessibilityIdentifier("hub.tours")
    case .recording: recordingLink
    case .music: music
    case .service: service
    case .home:
      NavigationLink { HomeView() } label: { Label(item.name, systemImage: "house") }
        .accessibilityIdentifier("hub.home")
    case .lab:
      NavigationLink { CockpitLabView() } label: { Label(item.name, systemImage: "dial.high") }
    case .contacts:
      NavigationLink { TourContactsView() } label: { Label(item.name, systemImage: "bubble.left.and.bubble.right") }
    case .history:
      NavigationLink { SessionHistoryView() } label: { Label(item.name, systemImage: "clock.arrow.circlepath") }
    case .weather:
      NavigationLink { WeatherView(model: weather, canShare: true) } label: {
        TimelineView(.periodic(from: .now, by: 60)) { context in
          if let snapshot = weather.snapshot, let current = snapshot.readings.first {
            LabeledContent {
              Text(snapshot.isStale(at: context.date) ? "Veraltet" : "\(current.degrees) °C")
            } label: {
              Label(snapshot.place.name, systemImage: current.condition.symbol)
            }
          } else { Label("Wetter ansehen", systemImage: "cloud.sun") }
        }
      }
    }
  }

  private var banner: some View {
    VStack(alignment: .leading, spacing: 15) {
      HStack {
        Label("CB650R", systemImage: "motorcycle").font(.headline)
        Spacer()
        Text(connected ? "Verbunden" : radio.state)
          .foregroundStyle(connected ? Color.mint : Color.white.opacity(0.82))
          .font(.subheadline)
      }
      Text(connected ? radio.session.phase.rawValue :
        (disconnectable ? "Bluetooth" : "Bereit zur Abfahrt?"))
        .font(.title2.bold())
      HStack {
        Button {
          diagnosis = true
        } label: {
          Label(disconnectable ? "Sitzung öffnen" : "Verbinden & testen", systemImage: "antenna.radiowaves.left.and.right")
            .font(.headline).frame(maxWidth: .infinity, minHeight: 34)
        }
        .buttonStyle(.borderedProminent).tint(.orange).foregroundStyle(.black)
        .accessibilityIdentifier("hub.connect")
        if disconnectable {
          Button("Trennen", systemImage: "xmark", role: .destructive) { confirmStop = true }
            .labelStyle(.iconOnly).buttonStyle(.bordered).controlSize(.large)
        }
      }
    }
    .foregroundStyle(.white).padding(20)
    .background(LinearGradient(colors: [Color(red: 0.13, green: 0.22, blue: 0.32),
      Color(red: 0.045, green: 0.075, blue: 0.135)], startPoint: .topLeading, endPoint: .bottomTrailing))
    .clipShape(RoundedRectangle(cornerRadius: 25))
  }

  private var tours: some View {
    List {
      Section {
        NavigationLink { RideLogView(savedID: recording.savedID) } label: {
          Label("GPX importieren und verwalten", systemImage: "square.and.arrow.down")
        }
        NavigationLink { HomeView() } label: { Label("Nach Hause", systemImage: "house") }
        NavigationLink { WeatherView(model: weather, canShare: true) } label: {
          Label("Wetter", systemImage: "cloud.sun")
        }
      }
      if !rides.isEmpty {
        Section("Auf diesem iPhone") { ForEach(rides) { rideLink($0) } }
      } else if listError { Text("Fahrten konnten nicht geladen werden.") }
      Section("Ohne GPS ausprobieren") {
        NavigationLink { TourPreparationView(route: RideAnalysis.example.route) } label: {
          Label("Hafenrunde · Demo", systemImage: "point.topleft.down.to.point.bottomright.curvepath")
        }.accessibilityIdentifier("hub.demo")
      }
    }.navigationTitle("Touren")
      .task(id: recording.savedID) { await reload() }
      .refreshable { await reload() }
  }

  private var ride: some View {
    List {
      Section {
        banner.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
        recordingLink
        music
        NavigationLink { TourContactsView() } label: {
          Label("Telefon & Nachrichten", systemImage: "bubble.left.and.bubble.right")
        }
      } footer: { Text("Bedienung und Cockpit-Test nur im Stand.") }
      if connected && radio.clusterEnabled {
        ClusterControls(radio: radio)
      } else {
        Section("Ohne Motorrad") {
          NavigationLink { CockpitLabView() } label: {
            Label("Cockpit-Labor", systemImage: "dial.high")
          }.accessibilityIdentifier("cockpit.lab")
          NavigationLink { ClusterPreview() } label: {
            Label("Cockpit-Menü im Stand", systemImage: "display")
          }
          NavigationLink { KMPSimulationView() } label: {
            Label("KMP-Simulation", systemImage: "steeringwheel")
          }
        }
      }
    }.navigationTitle("Fahren")
  }

  private var garage: some View {
    List {
      Section {
        service
        Toggle("Fahrmodus nach Verbindung", isOn: $automatic)
          .accessibilityIdentifier("hub.auto")
      } header: { Text("Mein Motorrad") } footer: { Text("Öffnet Fahren bei bestätigter Anzeige auf der Übersicht. Startet keine Aufnahme oder Musikwiedergabe.") }
      Section("Daten und Diagnose") {
        NavigationLink { BackupView() } label: { Label("Lokale Sicherung", systemImage: "externaldrive") }
        Button { diagnosis = true } label: {
          Label("Verbindung & Diagnose", systemImage: "stethoscope")
        }.accessibilityIdentifier("hub.expert")
        NavigationLink { MediaDiagnosticsView(radio: radio) } label: {
          Label("Mediendiagnose", systemImage: "waveform")
        }
        NavigationLink { SessionHistoryView() } label: {
          Label("Sitzungsverlauf", systemImage: "clock.arrow.circlepath")
        }.accessibilityIdentifier("hub.history")
        NavigationLink { ProjectInfoView() } label: {
          Label("Datenschutz & Quellen", systemImage: "hand.raised")
        }.accessibilityIdentifier("hub.info")
        LabeledContent("Build", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "–")
      }
    }.navigationTitle("Garage")
  }

  private var service: some View {
    NavigationLink { MaintenanceView(connected: riding) } label: {
      LabeledContent {
        let bikes = recording.maintenance.bikes
        let count = bikes.reduce(0) { count, bike in
          count + bike.tasks.filter { $0.status(at: bike.kilometers) == .due }.count
        }
        Text(recording.maintenance.unreadable ? "Prüfen" :
          bikes.isEmpty ? "Einrichten" : count > 0 ? "\(count) fällig" : "Nichts fällig")
      } label: { Label("Wartung", systemImage: "wrench.and.screwdriver") }
    }
  }

  private var recordingLink: some View {
    NavigationLink { RecordingView(model: recording) } label: {
      Label(recording.creditError != nil ? "Wartung prüfen" :
        recording.active || recording.pending ? recording.status : "Fahrt aufzeichnen",
        systemImage: recording.active ? "record.circle.fill" : "record.circle")
    }.accessibilityIdentifier("hub.recording")
  }

  private var music: some View {
    NavigationLink { MusicView() } label: {
      Label("Musik", systemImage: "music.note")
    }.accessibilityIdentifier("hub.music")
  }

  private func rideLink(_ ride: RideStore.Entry) -> some View {
    NavigationLink { RideDetailView(id: ride.id, store: store) } label: {
      VStack(alignment: .leading) {
        Text(ride.name).font(.headline)
        if let distance = ride.length { Text(GPXModel.distance(distance)).foregroundStyle(.secondary) }
      }
    }
  }

  private func reload() async {
    do {
      let items = try await store.list()
      try Task.checkCancellation()
      rides = items.filter { $0.length != nil }
      listError = false
    } catch is CancellationError {
    } catch { rides = []; listError = true }
  }
}
