import SABProtocol
import SABReceipt
import SABSession
import SwiftUI

struct KMPSimulationView: View {
  var replay: GPXRoute?
  @State private var pendingReplay = false
  private enum Tool: String, Identifiable {
    case weather, route, layout
    var id: String { rawValue }
  }

  @Environment(\.scenePhase) private var scenePhase
  @AppStorage("cockpit.menu.v1") private var menu = ""
  @State private var layout = CockpitLayout()
  @State private var tool: Tool?
  @State private var weather = WeatherModel.shared
  @State private var gpx = GPXModel()
  @State private var speech = CockpitSpeech()
  @State private var useRoute = false
  @State private var fullScreen = false
  @State private var simulation = InteractiveSimulation()
  @Environment(\.dynamicTypeSize) private var typeSize
  private var status: SimulationStatus { simulation.status }
  private var cockpit: CockpitSnapshot? { status.page?.cockpit }

  private var sources: CockpitSources {
    CockpitSources(
      layout: layout, weather: weather.samples, navigation: useRoute ? gpx.samples : [])
  }

  private var showingRoute: Bool {
    cockpit?.feature == .navigation && cockpit?.opened == true && useRoute
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 18) {
        if !fullScreen {
          Picker("Anzeige", selection: $simulation.mode) {
            ForEach(InteractiveSimulation.Mode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
          }.pickerStyle(.segmented)
          if simulation.mode == .cockpit { shortcuts }
        } else {
          HStack {
            Label("Simulation", systemImage: "steeringwheel").font(.headline)
            Spacer()
            Button("Schließen", systemImage: "arrow.down.right.and.arrow.up.left") {
              fullScreen = false
            }
            .buttonStyle(.bordered).accessibilityIdentifier("kmp.exit")
          }
        }
        if let test = status.test, let seconds = status.countdown {
          VStack(spacing: 8) {
            Label("SOS-Test · \(seconds) s", systemImage: "timer").font(.title2.bold())
              .monospacedDigit()
            Text("Übung ohne Notruf oder SMS").font(.subheadline)
            Button("Test abbrechen") { simulation.cancel(test) }
              .buttonStyle(.borderedProminent).controlSize(.large).accessibilityIdentifier(
                "kmp.cancelTest")
          }.frame(maxWidth: .infinity).padding().background(
            .orange.opacity(0.16), in: RoundedRectangle(cornerRadius: 18))
        }
        display
        if showingRoute && status.page?.popup == nil {
          routeStrip
        }
        if let page = status.page {
          if status.busy && status.test != nil && cockpit?.feature == .sosTest
            && cockpit?.opened == true
          {
            key(.back, "Abbrechen", "chevron.left", page)
          } else {
            controls(page)
              .disabled(status.busy)
          }
          if page.popup == nil, let text = cockpit?.announcement {
            Label(text, systemImage: "text.quote").frame(maxWidth: .infinity, alignment: .leading)
              .accessibilityIdentifier("kmp.speech")
          }
        }
        if status.phase == .waiting || status.phase == .hondaMenu {
          Button(
            status.phase == .waiting ? "Freigabe simulieren" : "Handymenü öffnen",
            systemImage: "iphone", action: simulation.grant
          )
          .buttonStyle(.borderedProminent).controlSize(.large)
          if status.hint == .retryAvailable {
            Button("Anzeige erneut anfordern", action: simulation.retry).buttonStyle(.bordered)
          }
        }
        if !fullScreen {
          options
          Text(
            "Die Simulation verwendet kein Bluetooth und kein GPS. Die Musik ist ein Beispiel. Wetterdaten werden nur auf Wunsch abgerufen."
          )
          .font(.footnote).foregroundStyle(.secondary)
          .frame(maxWidth: .infinity, alignment: .leading)
        }
      }
      .padding(.horizontal, 20).padding(.vertical, 12)
      .frame(maxWidth: 560).frame(maxWidth: .infinity)
    }
    .background(Color(uiColor: .systemGroupedBackground))
    .navigationTitle("KMP-Simulation").navigationBarTitleDisplayMode(.inline)
    .toolbar(fullScreen ? .hidden : .visible, for: .navigationBar)
    .toolbar {
      ToolbarItem(placement: .topBarTrailing) {
        if status.active {
          Button("Stopp", role: .destructive, action: simulation.stop)
        } else {
          Button("Start", action: simulation.start)
        }
      }
    }
    .onAppear {
      layout = CockpitLayout(stored: menu)
      if replay != nil {
        layout.set(.navigation, shown: true)
        pendingReplay = true
      }
      simulation.speak = speech.announce
      simulation.configure(sources)
      simulation.start()
    }
    .onDisappear {
      pause()
      gpx.endReplay()
      simulation.stop()
    }
    .onChange(of: pendingReplay && status.page != nil && !status.busy) {
      guard pendingReplay, !status.busy, let replay, let page = status.page else { return }
      pendingReplay = false
      useRoute = true
      gpx.replay(replay)
      simulation.open(.navigation, on: page)
      fullScreen = true
    }
    .onChange(of: simulation.mode) { restart() }
    .onChange(of: simulation.scenario) { restart() }
    .onChange(of: scenePhase) {
      if scenePhase != .active { pause() } else { simulation.configure(sources) }
    }
    .onChange(of: status.phase) {
      if status.phase != .running { pause() }
      if !status.active { fullScreen = false }
    }
    .onChange(of: cockpit?.volume) { if cockpit?.volume == 0 { speech.stop() } }
    .onChange(of: layout) {
      if replay == nil || tool == .layout { menu = layout.stored }
      if layout.hidden.contains(.navigation) { gpx.pause() }
    }
    .task(id: weather.snapshot?.readings.first?.date) {
      guard let date = weather.snapshot?.readings.first?.date else { return }
      for boundary in [date.addingTimeInterval(-900), date.addingTimeInterval(7200)] {
        while boundary.timeIntervalSinceNow > 0 {
          let delay = min(max(boundary.timeIntervalSinceNow, 0) + 0.1, 9000)
          do { try await Task.sleep(for: .seconds(delay)) } catch { return }
          simulation.configure(sources)
        }
      }
    }
    .onChange(of: sources) { simulation.configure(sources) }
    .sheet(item: $tool, onDismiss: finishSheet) { selected in
      NavigationStack {
        Group {
          switch selected {
          case .layout: CockpitLayoutView(layout: $layout)
          case .weather: WeatherView(model: weather)
          case .route: GPXView(model: gpx)
          }
        }
        .toolbar {
          ToolbarItem(placement: .confirmationAction) {
            Button(canOpen(selected) ? "Zum Cockpit" : "Schließen") { finish(selected) }
              .disabled(selected == .route && gpx.isBusy)
              .accessibilityIdentifier("kmp.done")
          }
        }
      }
    }
  }

  private func finishSheet() {
    if !useRoute || layout.hidden.contains(.navigation) || status.phase != .running {
      gpx.pause()
    }
  }

  private func pause() {
    gpx.pause()
    speech.stop()
  }

  private func restart() {
    pause()
    simulation.start()
  }

  private func canOpen(_ selected: Tool) -> Bool {
    guard selected != .layout, status.page != nil, status.page?.popup == nil else { return false }
    return !layout.hidden.contains(selected == .route ? .navigation : .weather)
  }

  private func finish(_ selected: Tool) {
    tool = nil
    guard canOpen(selected) else { return }
    let item: CockpitItem = selected == .route ? .navigation : .weather
    guard !layout.hidden.contains(item) else { return }
    if selected == .route { useRoute = true }
    if let page = status.page { simulation.open(item, on: page) }
    simulation.configure(sources)
  }

  private var shortcuts: some View {
    let flow = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout()) : AnyLayout(HStackLayout())
    return flow {
      shortcut("Wetter", "cloud.sun", .weather)
      shortcut("GPX", "point.topleft.down.to.point.bottomright.curvepath", .route)
      shortcut("Menü", "slider.horizontal.3", .layout)
    }.font(.subheadline.weight(.medium))
  }

  private func shortcut(_ label: String, _ symbol: String, _ target: Tool) -> some View {
    Button {
      tool = target
    } label: {
      Label(label, systemImage: symbol).frame(maxWidth: .infinity, minHeight: 34)
    }
    .buttonStyle(.bordered)
    .accessibilityIdentifier("kmp." + target.rawValue)
  }

  private var routeStrip: some View {
    VStack(spacing: 8) {
      if fullScreen {
        GPXSketch(route: gpx.route, meters: gpx.meters, elevation: gpx.isReplay).frame(height: 140)
          .padding(10)
          .background(
            Color(red: 0.06, green: 0.10, blue: 0.15), in: RoundedRectangle(cornerRadius: 18))
      }
      HStack {
        Button(
          gpx.isPlaying ? "Pause" : "Abspielen",
          systemImage: gpx.isPlaying ? "pause.fill" : "play.fill"
        ) {
          if gpx.isPlaying { gpx.pause() } else { gpx.play() }
        }
        .labelStyle(.iconOnly).buttonStyle(.bordered).controlSize(.large)
        .accessibilityIdentifier("kmp.play")
        ProgressView(value: gpx.progress).accessibilityLabel("GPX-Fortschritt")
        Text(gpx.progress, format: .percent.precision(.fractionLength(0))).monospacedDigit()
      }
    }
  }

  private var sourceLabel: String {
    if cockpit?.feature == .navigation && useRoute {
      if gpx.isReplay { return "Fahrtenbuch" }
      return gpx.isImported ? "GPX" : "GPX · Demo"
    }
    if cockpit?.feature == .weather, let name = weather.placeName { return name }
    return "Simulation"
  }

  private var accent: Color {
    if status.failure != nil { return .orange }
    switch cockpit?.feature {
    case .music: return .orange
    case .navigation: return .mint
    default: return .cyan
    }
  }

  private var icon: String {
    guard let cockpit else {
      if status.failure != nil { return "exclamationmark.triangle" }
      if status.phase == .hondaMenu { return "motorcycle" }
      return status.page != nil ? "rectangle.on.rectangle" : "display"
    }
    switch cockpit.feature {
    case .garage: return "door.garage.closed"
    case .sosTest: return "timer"
    case .volume: return cockpit.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill"
    case .music: return cockpit.playing ? "waveform" : "music.note"
    case .navigation:
      if showingRoute {
        return gpx.bearing(at: Int(cockpit.index)) == nil ? "flag.checkered" : "arrow.up"
      }
      if !cockpit.opened { return "location.north.fill" }
      switch cockpit.index {
      case 0: return "arrow.turn.up.right"
      case 1: return "arrow.turn.up.left"
      case 2: return "flag.checkered"
      default: return "location.north.fill"
      }
    default:
      if cockpit.opened, weather.symbols.indices.contains(Int(cockpit.index)) {
        return weather.symbols[Int(cockpit.index)]
      }
      switch cockpit.index {
      case 1: return "sun.max.fill"
      case 2: return "cloud.rain.fill"
      default: return "cloud.sun.fill"
      }
    }
  }

  private var display: some View {
    VStack(spacing: 16) {
      HStack {
        Text(cockpit?.header ?? "CB650R")
        Spacer()
        Text(sourceLabel).multilineTextAlignment(.trailing)
      }.font(.subheadline.bold()).foregroundStyle(accent)
      if let popup = status.page?.popup {
        Label(popup, systemImage: "bell.fill")
          .font(.title2.bold()).padding().frame(maxWidth: .infinity)
          .foregroundStyle(.black).background(.orange, in: RoundedRectangle(cornerRadius: 18))
          .accessibilityIdentifier("kmp.popup")
      } else {
        Image(systemName: icon).font(.system(size: fullScreen ? 64 : 44, weight: .medium))
          .rotationEffect(
            .degrees(showingRoute ? gpx.bearing(at: Int(cockpit?.index ?? 0)) ?? 0 : 0)
          )
          .foregroundStyle(accent).frame(minHeight: 50).accessibilityHidden(true)
      }
      VStack(spacing: 6) {
        Text(status.title).font(.system(.largeTitle, design: .rounded, weight: .bold))
          .accessibilityIdentifier("kmp.title")
        Text(status.detail).font(.subheadline).foregroundStyle(.white.opacity(0.85))
      }.multilineTextAlignment(.center)
      if let cockpit {
        HStack(spacing: 6) {
          ForEach(0..<cockpit.count, id: \.self) { position in
            Capsule().fill(position == cockpit.index ? accent : .white.opacity(0.25))
              .frame(width: position == cockpit.index ? 28 : 8, height: 8)
          }
        }.accessibilityElement(children: .ignore)
          .accessibilityLabel("Seite \(cockpit.index + 1) von \(cockpit.count)")
      }
      if !fullScreen {
        Divider().overlay(.white.opacity(0.18))
        ViewThatFits {
          HStack { metrics }
          VStack(alignment: .leading, spacing: 8) { metrics }
        }.font(.caption.weight(.medium)).monospacedDigit().foregroundStyle(.white.opacity(0.85))
      }
    }
    .frame(maxWidth: .infinity)
    .padding(20).foregroundStyle(.white)
    .background(
      LinearGradient(
        colors: [
          Color(red: 0.11, green: 0.18, blue: 0.25), Color(red: 0.035, green: 0.06, blue: 0.10),
        ],
        startPoint: .topLeading, endPoint: .bottomTrailing),
      in: RoundedRectangle(cornerRadius: 26))
  }

  @ViewBuilder private var metrics: some View {
    Label("\(status.assignments)/27", systemImage: "checklist")
      .accessibilityLabel("\(status.assignments) von 27 Zuweisungen")
    Spacer(minLength: 4)
    Label("\(status.presses) Eingaben", systemImage: "dpad")
    Spacer(minLength: 4)
    Label(status.command.map { "#\($0)" } ?? "–", systemImage: "paperplane")
      .accessibilityLabel("Letzter Befehl \(status.command.map(String.init) ?? "–")")
  }

  private func actionLabel(_ snapshot: CockpitSnapshot) -> String {
    guard snapshot.opened else { return "Öffnen" }
    switch snapshot.feature {
    case .music: return "Nächster Titel"
    case .volume: return snapshot.volume == 0 ? "Ton an" : "Stumm"
    case .garage: return snapshot.garageConfirming ? "Bestätigen" : "Testen"
    case .sosTest: return status.test == nil ? "Test starten" : "Test läuft"
    default: return "Ansage"
    }
  }

  @ViewBuilder private func controls(_ page: PageConfirmation) -> some View {
    if page.popup != nil {
      key(.back, "Hinweis schließen", "xmark", page)
    } else if let sample = page.cockpit {
      let music = sample.feature == .music
      let garage = sample.opened && sample.feature == .garage
      let action = actionLabel(sample)
      let abort = sample.garageConfirming || (sample.feature == .sosTest && status.test != nil)
      VStack(spacing: 10) {
        key(
          .previous, garage ? "Voriges Tor" : sample.opened ? "Lauter" : "Zurück", "chevron.up",
          page
        )
        .frame(maxWidth: 220)
        let layout =
          typeSize.isAccessibilitySize ? AnyLayout(VStackLayout()) : AnyLayout(HStackLayout())
        layout {
          if sample.opened {
            key(
              .back,
              abort ? "Abbrechen" : music ? (sample.playing ? "Pause" : "Abspielen") : "Menü",
              "chevron.left", page
            )
          }
          key(.select, action, "chevron.right", page)
            .disabled(sample.opened && sample.feature == .sosTest && status.test != nil)
        }.frame(maxWidth: sample.opened ? .infinity : 220)
        key(
          .next, garage ? "Nächstes Tor" : sample.opened ? "Leiser" : "Weiter", "chevron.down", page
        )
        .frame(maxWidth: 220)
        if sample.opened && (sample.feature == .weather || sample.feature == .navigation)
          && sample.count > 1
        {
          HStack {
            Button("Vorherige Vorschau", systemImage: "chevron.left") {
              simulation.stepSample(forward: false, on: page)
            }.labelStyle(.iconOnly).accessibilityIdentifier("kmp.prevSample")
            Text(
              sample.feature == .weather ? "Vorhersage" : showingRoute ? "GPX-Vorschau" : "Manöver"
            )
            .font(.subheadline)
            Button("Nächste Vorschau", systemImage: "chevron.right") {
              simulation.stepSample(forward: true, on: page)
            }.labelStyle(.iconOnly).accessibilityIdentifier("kmp.nextSample")
          }.buttonStyle(.bordered).controlSize(.large).disabled(showingRoute && gpx.isPlaying)
        }
        let meter = ProgressView(value: Double(sample.volume), total: 10)
          .accessibilityLabel("Lautstärke").accessibilityValue("\(sample.volume) von 10")
        if typeSize.isAccessibilitySize { meter }
        layout {
          HStack {
            Button("Leiser", systemImage: "minus") { simulation.press(.volumeDown, on: page) }
              .accessibilityIdentifier("kmp.minus").disabled(sample.volume == 0)
            Button(
              sample.volume == 0 ? "Ton einschalten" : "Stummschalten",
              systemImage: sample.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill"
            ) {
              simulation.press(.mute, on: page)
            }
          }
          if !typeSize.isAccessibilitySize { meter }
          HStack {
            Button("Lauter", systemImage: "plus") { simulation.press(.volumeUp, on: page) }
              .accessibilityIdentifier("kmp.plus").disabled(sample.volume == 10)
            Button("Hauptmenü", systemImage: "list.bullet") { simulation.press(.menu, on: page) }
              .disabled(!sample.opened)
          }
        }
        .labelStyle(.iconOnly).buttonStyle(.bordered).controlSize(.large)
      }
    } else {
      HStack {
        key(.previous, "Zurück", "chevron.left", page)
        key(.next, "Weiter", "chevron.right", page)
      }
    }
  }

  private func key(_ input: Input, _ label: String, _ symbol: String, _ page: PageConfirmation)
    -> some View
  {
    Button {
      simulation.press(input, on: page)
    } label: {
      Label(label, systemImage: symbol).font(.headline)
        .frame(maxWidth: .infinity, minHeight: 48).padding(5)
        .foregroundStyle(input == .select ? Color.white : .primary)
        .background(
          input == .select
            ? Color(red: 0.04, green: 0.32, blue: 0.68)
            : Color(uiColor: .secondarySystemGroupedBackground),
          in: RoundedRectangle(cornerRadius: 16)
        )
        .contentShape(Rectangle())
    }.buttonStyle(.plain)
      .accessibilityIdentifier("kmp.\(input.name)")
  }

  private var options: some View {
    VStack(spacing: 0) {
      if status.phase == .running {
        if let page = status.page, page.cockpit != nil, page.popup == nil {
          Button("Vollbild", systemImage: "arrow.up.left.and.arrow.down.right") {
            fullScreen = true
          }
          .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
          .accessibilityIdentifier("kmp.full")
          Divider()
          Button("Hinweis testen", systemImage: "bell.badge") { simulation.showPopup(on: page) }
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .disabled(status.busy || cockpit?.garageConfirming == true || status.test != nil)
            .accessibilityIdentifier("kmp.notice")
          Divider()
          Toggle("Ansagen vorlesen", isOn: $speech.enabled).frame(minHeight: 48)
          if let error = speech.error { Text(error).font(.footnote) }
          Divider()
          if useRoute {
            Button("Beispielmanöver verwenden", systemImage: "arrow.uturn.backward") {
              gpx.pause()
              useRoute = false
            }.frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            Divider()
          }
        }
        Button(
          "Zum Honda-Menü", systemImage: "arrow.uturn.backward", action: simulation.returnToHonda
        )
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        Divider()
      }
      if status.canRestartLink {
        Button(
          "Zündungswechsel simulieren", systemImage: "arrow.triangle.2.circlepath",
          action: simulation.reconnect
        )
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        Divider()
      }
      let pickerLayout =
        typeSize.isAccessibilitySize
        ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
      pickerLayout {
        Text("Testfall")
        if !typeSize.isAccessibilitySize { Spacer() }
        Picker("Testfall", selection: $simulation.scenario) {
          ForEach(SimulatedBTU.Scenario.allCases, id: \.self) { Text($0.rawValue).tag($0) }
        }.labelsHidden().accessibilityIdentifier("kmp.scenario")
      }.frame(minHeight: 48)
      if !status.active {
        Button("Neu starten", systemImage: "play.fill", action: simulation.start)
          .buttonStyle(.borderedProminent).padding(.vertical, 10)
      }
    }
    .padding(.horizontal, 16)
    .background(
      Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 18))
  }
}
