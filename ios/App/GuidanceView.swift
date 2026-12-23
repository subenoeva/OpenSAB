import SwiftUI

struct GuidanceView: View {
  @Environment(\.scenePhase) private var scenePhase
  @State private var model: GPXGuidance
  @State private var audio = HelmetAudio()
  @State private var showAudio = false
  @State private var compact = false
  @State private var announceStops = false
  @State private var showMap = false
  @State private var showMarkers = false
  @State private var focus = false
  @State private var showMusic = false
  @State private var confirmingDeletion = false
  @State private var selected: TrackMatch?
  @State private var slider = 0.0

  private let draft: TourPlan?

  init(route: GPXRoute, plan: TourPlan? = nil) {
    draft = plan
    let demo =
      route.isExample
      ? AppData.support.appending(path: "OpenSAB-GPX/demo-\(route.legs.count)") : nil
    let guidance = GPXGuidance(route: route, progressFile: demo)
    _model = State(initialValue: guidance)
  }

  private var route: GPXRoute { model.route }
  private var distance: Double {
    model.state?.match.meters ?? selected?.meters ?? model.choices.first?.meters ?? 0
  }

  var body: some View {
    ZStack {
      if focus, let snapshot = TourAttributes.ContentState.snapshot(model) {
        TourFocus(model: model, state: snapshot, showMap: $showMap, showMusic: $showMusic)
      } else {
        content
      }
    }
    .toolbar(.hidden, for: .tabBar)
    .onAppear {
      model.setForeground(scenePhase == .active)
      model.prepareSchedule(draft)
    }
    .modifier(GuidanceExtras(model: model))
    .modifier(HelmetListeners(audio: audio))
    .navigationTitle(focus ? "Fahransicht" : "GPX-Navigation")
    .toolbar {
      ToolbarItem(placement: .topBarTrailing) {
        Button(
          "Audioausgabe prüfen", systemImage: audio.enabled ? "speaker.wave.2.fill" : "headphones"
        ) {
          audio.setChecking(true)
          showAudio = true
        }
        .accessibilityIdentifier("guidance.audio")
      }
      if focus, audio.enabled, model.cue != nil {
        ToolbarItem(placement: .topBarTrailing) {
          Button("Aktuellen Hinweis wiederholen", systemImage: "speaker.wave.2") {
            repeatHint()
          }
          .disabled(!audio.available || audio.checking)
          .accessibilityIdentifier("guidance.repeat")
        }
      }
      if model.start != nil {
        ToolbarItem(placement: .topBarTrailing) {
          Button(
            focus ? "Details" : "Fahransicht",
            systemImage: focus ? "list.bullet" : "arrow.up.left.and.arrow.down.right"
          ) {
            focus.toggle()
          }
          .accessibilityIdentifier("guidance.focus")
        }
      }
    }
    .sheet(isPresented: $showAudio) {
      HelmetAudioView(audio: audio)
    }
    .sheet(isPresented: $showMusic) {
      NavigationStack {
        MusicView(foregroundNavigation: model.live && !model.background)
          .safeAreaInset(edge: .top, spacing: 0) {
            if let message = model.cue ?? model.signal {
              HStack(spacing: 12) {
                Label(message, systemImage: model.live ? "location.fill" : "play.circle")
                  .font(.headline)
                  .lineLimit(2)
                  .accessibilityIdentifier("focus.musicCue")
                Spacer()
                if audio.enabled, model.cue != nil {
                  Button("Aktuellen Hinweis wiederholen", systemImage: "speaker.wave.2") {
                    repeatHint()
                  }
                  .labelStyle(.iconOnly)
                  .buttonStyle(.bordered)
                  .controlSize(.large)
                  .disabled(!audio.available || audio.checking)
                  .accessibilityIdentifier("focus.musicRepeat")
                }
              }
              .padding(.horizontal)
              .padding(.vertical, 8)
              .background(.bar)
            }
          }
          .toolbar {
            ToolbarItem(placement: .confirmationAction) {
              Button("Fertig") { showMusic = false }.accessibilityIdentifier("focus.done")
            }
          }
      }
    }
    .navigationBarTitleDisplayMode(.inline)
    .sheet(isPresented: $showMarkers) {
      NavigationStack {
        GPXMarkerList(route: route, markers: route.source.markers ?? [])
          .toolbar {
            ToolbarItem(placement: .confirmationAction) {
              Button("Fertig") { showMarkers = false }
            }
          }
      }
    }
    .sheet(isPresented: $showMap) {
      mapSheet
    }
    .onChange(of: announcement) { _, value in
      audio.guide(value == nil ? nil : spoken)
    }
    .onChange(of: scenePhase) { _, phase in
      model.setForeground(phase == .active)
      if phase == .background {
        if !model.background { model.pause() }
      }
    }
    .onChange(of: model.start == nil) { _, missing in
      if missing {
        focus = false
        audio.setEnabled(false)
      }
    }
    .onChange(of: model.position == nil) { _, missing in
      if missing {
        showMap = false
        if !model.live { resetSelection() }
      }
    }
    .onDisappear { if !showMap && !showMusic && !showAudio && !showMarkers { end() } }
  }

  private var content: some View {
    List {
      Section {
        overview.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
        if model.start == nil {
          Toggle(
            "Tour umkehren",
            isOn: Binding(
              get: { model.reversed },
              set: { value in
                resetSelection()
                model.setReversed(value)
              })
          ).accessibilityIdentifier("guidance.reverse")
        }
        if let message = model.planIssue {
          Label(message, systemImage: "exclamationmark.triangle")
        }
        if let message = model.progressIssue {
          Label(message, systemImage: "exclamationmark.triangle")
        }
        if let signal = model.signal {
          Label(signal, systemImage: "location.slash")
          if model.paused {
            Button("Navigation fortsetzen", systemImage: "location") { model.resume() }
              .accessibilityIdentifier("guidance.resume")
          }
        }
      }
      if model.position == nil && !model.live {
        Section {
          Button("Mit GPS starten", systemImage: "location") { model.useGPS() }
            .accessibilityIdentifier("guidance.gps")
          Button("Ohne GPS ausprobieren", systemImage: "play.circle") { model.demo() }
            .accessibilityIdentifier("guidance.demo")
          if model.hasProgress {
            Button("Gespeicherten Fortschritt löschen", systemImage: "trash", role: .destructive) {
              confirmingDeletion = true
            }
            .accessibilityIdentifier("guidance.forgetAll")
            .confirmationDialog(
              "GPS- und Übungsfortschritt dieser Tour in beiden Richtungen löschen?",
              isPresented: $confirmingDeletion, titleVisibility: .visible
            ) {
              Button("Fortschritt löschen", role: .destructive) { model.forgetAllProgress() }
            }
          }
        } footer: {
          Text(
            "Wähle GPS oder Übung, um die Tour fortzusetzen. Der Fortschritt bleibt pro Richtung auf diesem iPhone. Nach dem Einstieg kannst du GPS im Hintergrund einschalten. Die Fahrt zeichnest du separat auf."
          )
        }.onAppear { model.refreshProgressStatus() }
      } else if let state = model.state {
        if model.position != nil {
          if let target = model.target { returnSection(target) }
          if !model.live && state.phase != .arrived { practice(state) }
        }
        if state.phase != .arrived {
          Section {
            Toggle("Sprachhinweise", isOn: Binding(get: { audio.enabled }, set: audio.setEnabled))
              .disabled(!audio.available)
              .accessibilityIdentifier("guidance.speech")
            if audio.enabled {
              Toggle("Kurven und Streckenverlauf stummschalten", isOn: $compact)
                .accessibilityIdentifier("guidance.compact")
              if model.schedule?.stops.isEmpty == false {
                Toggle("Geplante Halte ansagen", isOn: $announceStops)
                  .accessibilityIdentifier("guidance.speakStops")
              }
              Button("Aktuellen Hinweis wiederholen", systemImage: "repeat") {
                repeatHint()
              }.disabled(model.cue == nil || !audio.available || audio.checking)
            }
            GuidanceOptions(model: model)
            if let status = audio.status { Text(status).font(.footnote) }
          } footer: {
            Text(
              "Sprachhinweise sind im Vordergrund aktiv. Über die Kopfhörer oben kannst du die Ausgabe prüfen. Kurven folgen der GPX-Linie. Importierte Manöver lassen sich separat einschalten."
            )
          }
        }
        Button("Einstieg neu wählen", systemImage: "arrow.triangle.branch") {
          resetSelection()
          model.chooseAgain()
        }.accessibilityIdentifier("guidance.change")
      } else if model.position != nil {
        entrySection
      }
      if model.weatherMatch != nil {
        RouteWeatherSection(model: model)
      }
      if model.hasTurns || route.source.markers != nil {
        Section("Hinweise aus der GPX-Datei") {
          if model.hasTurns {
            if model.reversed {
              Text("Abbiegehinweise gelten nur für die Originalrichtung.")
            } else {
              Toggle("GPX-Manöver verwenden", isOn: $model.useTurns)
                .accessibilityIdentifier("guidance.turns")
              Text(
                "Nur für vertraute Dateien. Hinweise stammen aus dem Import und werden nicht anhand von Straßen geprüft."
              )
              .font(.footnote).foregroundStyle(.secondary)
            }
          }
          if let markers = route.source.markers {
            Button {
              showMarkers = true
            } label: {
              LabeledContent("Punkte und Manöver", value: String(markers.count))
            }.accessibilityIdentifier("guidance.markers")
          }
        }
      }
      Section {
        Button("Streckenkarte", systemImage: "map") { showMap = true }
          .accessibilityIdentifier("guidance.map")
          .disabled(model.live && model.position == nil)
      } footer: {
        Text("Beim Öffnen lädt Apple Karten die Kartendaten.")
      }
      if model.live || model.position != nil {
        Button("Navigation beenden", role: .destructive) { end() }
          .accessibilityIdentifier("guidance.stop")
      }
    }
  }

  private var mapSheet: some View {
    let action: ((GPXPoint) -> Void)? = canSelect ? { point in chooseOnMap(point) } : nil
    return NavigationStack {
      TourMapView(
        route: route, meters: distance, position: model.position,
        entry: model.target?.point
          ?? (model.start == nil ? selected?.point ?? model.choices.first?.point : nil),
        approach: model.road?.points ?? [], startedAt: model.start?.meters ?? distance,
        waitingForFix: model.position == nil, instruction: model.cue, onSelect: action
      )
      .toolbar {
        ToolbarItem(placement: .confirmationAction) { Button("Fertig") { showMap = false } }
      }
    }
  }

  private var spoken: GPXGuidance.Hint? {
    model.spokenHint(compact: compact, stops: announceStops)
  }

  private var announcement: String? {
    audio.enabled ? spoken?.key : nil
  }

  private func repeatHint() {
    guard scenePhase == .active else { return }
    audio.guide(spoken ?? model.hint, repeatNow: true)
  }

  private var canSelect: Bool { model.position != nil && model.start == nil }

  private func chooseOnMap(_ point: GPXPoint) {
    guard canSelect, let choice = model.nearest(point) else { return }
    selected = choice
    slider = choice.meters / route.length
    showMap = false
  }

  private func resetSelection() {
    slider = 0
    selected = nil
  }

  private func end() {
    focus = false
    audio.reset()
    resetSelection()
    model.stop()
  }

  private var overview: some View {
    VStack(alignment: .leading, spacing: 10) {
      HStack {
        Label(
          model.live ? "GPS" : model.position == nil ? "GPX" : "Übung",
          systemImage: "location.north")
        Spacer()
        if model.reversed {
          Label("Rückweg", systemImage: "arrow.uturn.backward")
        } else {
          Text(route.name).lineLimit(1)
        }
      }.font(.subheadline.bold()).foregroundStyle(.mint)
      Text(model.cue ?? (model.position == nil ? "Streckenführung" : "Einstieg wählen"))
        .font(.title2.bold()).accessibilityIdentifier("guidance.cue")
      GPXMarkerLabel(model: model)
      GPXSketch(
        route: route, meters: distance, startedAt: model.start?.meters ?? distance,
        legIndex: model.state?.match.index ?? selected?.index ?? model.choices.first?.index,
        showCursor: model.position != nil && model.state?.phase != .offTrack,
        stopMeters: model.schedule?.stops.map(\.meters) ?? []
      )
      .frame(height: 110)
      .accessibilityHidden(true)
      if let estimate = model.estimate {
        TourScheduleLabel(estimate: estimate)
      }
      if let target = model.target, model.position != nil {
        Text(
          "\(GPXModel.distance(target.distance)) Luftlinie · bei \(GPXModel.distance(target.meters))"
        )
        Text(
          "Danach \(GPXModel.distance(max(0, route.length - target.meters))) auf der GPX-Strecke"
        )
        .font(.footnote)
      } else if model.start != nil {
        Text("\(GPXModel.distance(max(0, route.length - distance))) verbleibend")
      } else {
        Text("\(GPXModel.distance(route.length)) Gesamtstrecke")
      }
    }
    .monospacedDigit()
    .foregroundStyle(.white)
    .padding(18)
    .background(
      LinearGradient(
        colors: [
          Color(red: 0.12, green: 0.19, blue: 0.26), Color(red: 0.04, green: 0.08, blue: 0.13),
        ], startPoint: .topLeading, endPoint: .bottomTrailing),
      in: RoundedRectangle(cornerRadius: 26))
  }

  private var entrySection: some View {
    Group {
      if model.saved != nil || model.progressIssue != nil {
        Section {
          if let saved = model.saved {
            Button {
              model.continueTour()
            } label: {
              VStack(alignment: .leading, spacing: 4) {
                Label(model.live ? "Tour fortsetzen" : "Übung fortsetzen", systemImage: "bookmark")
                Text(
                  "Bei \(GPXModel.distance(saved.meters)) · \(GPXModel.distance(max(0, route.length - saved.meters))) verbleibend"
                )
                .font(.footnote).foregroundStyle(.secondary)
              }
            }.accessibilityIdentifier("guidance.continue")
          }
          Button("Fortschritt löschen", systemImage: "trash", role: .destructive) {
            model.forgetProgress()
          }.accessibilityIdentifier("guidance.forget")
        } footer: {
          Text("Ein anderer Einstieg ersetzt den Fortschritt, sobald du ihn erreichst.")
        }
      }
      Section {
        ForEach(Array(model.choices.enumerated()), id: \.offset) { index, match in
          Button {
            model.begin(match)
          } label: {
            VStack(alignment: .leading, spacing: 4) {
              Label(
                index == 0 ? "Hier einsteigen" : "Alternative \(index)",
                systemImage: "arrow.triangle.branch")
              Text(
                "Bei \(GPXModel.distance(match.meters)) · \(GPXModel.compass(match.bearing).name) · \(GPXModel.distance(match.distance)) entfernt"
              )
              .font(.footnote).foregroundStyle(.secondary)
            }
          }.accessibilityIdentifier("guidance.jump.\(index)")
        }
        Button("Am Start beginnen", systemImage: "flag") { model.begin(model.at(0)) }
          .accessibilityIdentifier("guidance.start")
      } header: {
        Text("Jump-in · Vorschläge")
      } footer: {
        Text(
          "Entfernungen zum Einstieg sind Luftlinien. Bei Schleifen achte auf Richtung und Streckenkilometer."
        )
      }
      Section("Eigener Einstieg") {
        Slider(
          value: Binding(
            get: { slider },
            set: { value in
              slider = value
              selected = model.at(value * route.length)
            }), in: 0...1
        ) { Text("Position auf der Strecke") }
        .accessibilityValue(GPXModel.distance(slider * route.length))
        Button("Bei \(GPXModel.distance(slider * route.length)) einsteigen") {
          model.begin(selected ?? model.at(slider * route.length))
        }.accessibilityIdentifier("guidance.manual")
      }
    }
  }

  private func returnSection(_ target: TrackMatch) -> some View {
    Section {
      if let bearing = model.returnBearing {
        LabeledContent("Luftlinie zum GPX-Punkt", value: bearing)
          .accessibilityIdentifier("guidance.bearing")
        Text("Die Himmelsrichtung dient zur Orientierung. Prüfe den Weg auf der Karte.")
          .font(.footnote).foregroundStyle(.secondary)
      }
      LabeledContent(
        "GPX-Punkt", value: String(format: "%.5f, %.5f", target.point.lat, target.point.lon))
      if model.live {
        if let road = model.road {
          LabeledContent("Straßenroute", value: GPXModel.distance(road.remaining))
          Toggle(
            "Bei Abweichung einmal neu berechnen",
            isOn: Binding(get: { model.retryApproach }, set: model.allowRetry)
          ).accessibilityIdentifier("guidance.autoReturn")
          Text(
            "Nur für diese Anfahrt im Vordergrund. Bei Abweichung gehen Standort und Einstieg erneut an Apple Karten."
          )
          .font(.footnote).foregroundStyle(.secondary)
          if road.distanceToStart != nil {
            Text(
              "Der Beginn der Straßenroute liegt etwas versetzt. Die Straßenhinweise starten erst auf der Route."
            )
          }
          if let end = road.points.last, end.leg(to: target.point).meters > 25 {
            Text(
              "Die Straßenroute endet \(GPXModel.distance(end.leg(to: target.point).meters)) vom GPX-Punkt entfernt. Prüfe den Einstieg auf der Karte."
            )
          }
          Button("Anfahrt auf Karte zeigen", systemImage: "map") { showMap = true }
        }
        if model.routing {
          ProgressView("Route wird berechnet …")
          Button("Abbrechen") { model.clearRoad() }
        } else {
          Button(
            model.road == nil ? "Straßenroute berechnen" : "Straßenroute neu berechnen",
            systemImage: "arrow.triangle.turn.up.right.diamond"
          ) { model.directions() }
          .accessibilityIdentifier("guidance.route")
        }
        if let error = model.error { Text(error) }
      }
    } header: {
      Text(model.joining ? "Anfahrt zum Einstieg" : "Wiedereinstieg")
    } footer: {
      if model.live {
        Text(
          "Zur Berechnung einer Autoroute sendet OpenSAB deinen Standort und den Einstieg an Apple Karten. Auf der GPX-Strecke geht es automatisch weiter."
        )
      } else {
        Text("In der Übung wird die Rückkehr ohne Netz nachgestellt.")
      }
    }
  }

  private func practice(_ state: TrackState) -> some View {
    Section("Übung · ohne GPS") {
      if let target = state.rejoin {
        Button("Zur Strecke zurückkehren", systemImage: "arrow.uturn.right") {
          model.simulate(target.point)
        }.accessibilityIdentifier("guidance.return")
      } else {
        Button("Weiter auf der Strecke", systemImage: "forward") {
          model.simulate(model.at(state.match.meters + min(200, route.length / 8)).point)
        }.accessibilityIdentifier("guidance.advance")
        Button("Abweichung simulieren", systemImage: "arrow.triangle.branch") {
          model.detour()
        }.accessibilityIdentifier("guidance.detour")
      }
    }
  }
}
