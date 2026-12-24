import SwiftUI

struct RideLogView: View {
  var savedID: UUID? = nil
  @State private var store = RideStore()
  @State private var entries: [RideStore.Entry] = []
  @State private var loaded = false
  @State private var choosing = false
  @State private var merging = false
  @State private var busy = false
  @State private var removing: RideStore.Entry?
  @State private var error: String?

  var body: some View {
    List {
      Section {
        Button("GPX-Fahrt importieren", systemImage: "plus.circle") { choosing = true }
          .accessibilityIdentifier("rides.import")
        NavigationLink {
          RideDetailView(id: nil, store: store)
        } label: {
          Label("Hafenrunde · Demo", systemImage: "play.circle")
        }.accessibilityIdentifier("rides.demo")
        if entries.lazy.filter({ $0.length != nil }).prefix(2).count == 2 {
          Button("Fahrten verbinden", systemImage: "arrow.triangle.merge") {
            merging = true
          }.accessibilityIdentifier("rides.merge")
        }
        NavigationLink {
          RideStatisticsView(entries: entries, rideStore: store)
        } label: {
          Label("Jahresübersicht & Vergleich", systemImage: "chart.bar.xaxis")
        }.accessibilityIdentifier("rides.statistics")
        if entries.contains(where: { $0.length != nil }) {
          NavigationLink {
            RideAtlasView(ids: entries.filter { $0.length != nil }.map(\.id), store: store)
          } label: {
            Label("Regionskarte aller Fahrten", systemImage: "map")
          }.accessibilityIdentifier("rides.atlas")
        }
        if busy { ProgressView("Fahrten werden geladen …") }
      } footer: {
        Text(
          "Importierte und aufgezeichnete Fahrten bleiben mit Namen, Punktnamen, Koordinaten, Höhen und Zeiten auf diesem iPhone."
        )
      }
      if entries.isEmpty && loaded {
        ContentUnavailableView(
          "Noch keine Fahrten", systemImage: "point.topleft.down.to.point.bottomright.curvepath",
          description: Text(
            "Wähle eine GPX-Datei, um Strecke, Höhenprofil und Kilometerzeiten anzusehen.")
        )
        .listRowBackground(Color.clear)
      } else if !entries.isEmpty {
        Section("Fahrten · \(entries.count)") {
          ForEach(entries) { entry in
            Group {
              if let length = entry.length {
                NavigationLink {
                  RideDetailView(id: entry.id, store: store)
                } label: {
                  VStack(alignment: .leading, spacing: 5) {
                    Text(entry.name).font(.headline).lineLimit(2)
                    if entry.rideCount > 1 {
                      Text("Aus \(entry.rideCount) Teilfahrten").font(.caption).foregroundStyle(
                        .secondary)
                    }
                    HStack {
                      Text(GPXModel.distance(length))
                      if let date = entry.date { Text(date, style: .date) }
                    }.font(.subheadline).foregroundStyle(.secondary)
                  }
                }
              } else {
                Label(entry.name, systemImage: "exclamationmark.triangle")
              }
            }
            .swipeActions {
              Button("Löschen", role: .destructive) { removing = entry }
            }
            .contextMenu {
              Button("Fahrt löschen", systemImage: "trash", role: .destructive) { removing = entry }
            }
          }
        }
      }
      Section {
        Text(
          "Pro Datei wird der erste nutzbare Track, sonst die erste Route oder die Liste der Wegpunkte übernommen. Unterstützt werden GPX-Dateien in UTF-8 bis 5 MB und 50.000 Punkte."
        )
        .font(.footnote).foregroundStyle(.secondary)
      }
    }
    .navigationTitle("Fahrtenbuch")
    .navigationBarTitleDisplayMode(.inline)
    .disabled(busy)
    .sheet(isPresented: $merging) {
      RideMergeView(store: store, entries: entries.filter { $0.length != nil }) { item in
        entries.removeAll { $0.id == item.id }
        entries.insert(item, at: 0)
        merging = false
      }
    }
    .task(id: savedID) {
      busy = true
      defer { busy = false }
      do {
        #if DEBUG && targetEnvironment(simulator)
          try await store.seedMergeExercise()
        #endif
        entries = try await store.list()
        loaded = true
      } catch is CancellationError {
      } catch { self.error = GPXError.read.rawValue }
    }
    .fileImporter(
      isPresented: $choosing,
      allowedContentTypes: GPXReader.importTypes
    ) { result in
      switch result {
      case .success(let url):
        Task {
          busy = true
          defer { busy = false }
          do {
            let item = try await store.add(url)
            entries.insert(item, at: 0)
          } catch { self.error = (error as? GPXError ?? .read).rawValue }
        }
      case .failure: error = GPXError.read.rawValue
      }
    }
    .confirmationDialog(
      "Fahrt löschen?",
      isPresented: Binding(
        get: { removing != nil }, set: { if !$0 { removing = nil } }),
      titleVisibility: .visible, presenting: removing
    ) { item in
      Button("Fahrt löschen", role: .destructive) {
        Task {
          busy = true
          defer { busy = false }
          do {
            try await store.delete(item.id)
            entries.removeAll { $0.id == item.id }
            do { try MaintenanceStore.shared.assignStatistics(item.id, to: nil) } catch {
              self.error = "Fahrt gelöscht. Die Statistikzuordnung konnte nicht entfernt werden."
            }
          } catch { self.error = GPXError.delete.rawValue }
        }
      }
      Button("Abbrechen", role: .cancel) {}
    } message: { item in
      Text(
        "„\(item.name)“ wird mit Tourplan und Navigationsfortschritt aus dem Fahrtenbuch entfernt. Die Originaldatei bleibt erhalten."
      )
    }
    .alert(
      "Fahrtenbuch", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })
    ) {
      Button("OK") { error = nil }
    } message: {
      Text(error ?? "")
    }
  }
}

struct RideDetailView: View {
  let id: UUID?
  let store: RideStore
  @State private var analysis: RideAnalysis?
  @State private var failed = false

  var body: some View {
    Group {
      if let analysis {
        List {
          RideOverview(analysis: analysis)
          Section {
            NavigationLink {
              GuidanceView(route: analysis.route)
            } label: {
              Label("GPX-Navigation", systemImage: "location.north.circle")
            }.accessibilityIdentifier("rides.navigate")
            NavigationLink {
              KMPSimulationView(replay: analysis.route)
            } label: {
              Label("Im Cockpit abspielen", systemImage: "play.circle")
            }
            .accessibilityIdentifier("rides.replay")
            NavigationLink {
              RideExportView(route: analysis.route)
            } label: {
              Label("Postkarte & Export", systemImage: "square.and.arrow.up")
            }.accessibilityIdentifier("rides.export")
            NavigationLink {
              RideMapReplay(route: analysis.route)
            } label: {
              Label("Streckenkarte · 3D & Satellit", systemImage: "map")
            }.accessibilityIdentifier("rides.map")
            NavigationLink {
              TourPreparationView(route: analysis.route)
            } label: {
              Label("Tour vorbereiten", systemImage: "checklist")
            }.accessibilityIdentifier("rides.prepare")
          } footer: {
            Text("Kartendaten von Apple werden erst beim Öffnen der Karte geladen.")
          }
          if let id, RideStatistics.Measurement(analysis.route) != nil {
            RideBikeAssignment(id: id)
          }
          statistics(analysis)
          if let duration = analysis.total.duration, duration > 0 {
            RideSummaryView(metrics: "\(analysis.route.length);\(duration)")
          }
          Section {
            if analysis.splits.isEmpty {
              Text("Bei Strecken über 10.000 km sind keine Kilometerzeiten verfügbar.")
            } else {
              NavigationLink("Kilometerabschnitte") {
                RideSplits(splits: analysis.splits)
              }.accessibilityIdentifier("rides.splits")
            }
          } footer: {
            Text(
              "Entfernungen folgen der GPX-Punktfolge. Lücken zwischen Aufzeichnungsabschnitten zählen nicht zur Strecke oder zur Zeit."
            )
          }
        }
      } else if failed {
        ContentUnavailableView("Fahrt nicht lesbar", systemImage: "exclamationmark.triangle")
      } else {
        ProgressView("Fahrt wird ausgewertet …")
      }
    }
    .navigationTitle("Fahrt").navigationBarTitleDisplayMode(.inline)
    .toolbar(.hidden, for: .tabBar)
    .task {
      guard let id else {
        analysis = .example
        return
      }
      if let route = analysis?.route, let file = route.storedFile,
        let version = route.storedVersion, version == TourPlanStore.SourceVersion(file)
      {
        return
      }
      analysis = nil
      failed = false
      do {
        let current = try await store.load(id)
        guard !Task.isCancelled else { return }
        analysis = current
      } catch { if !Task.isCancelled { failed = true } }
    }
  }

  private func statistics(_ analysis: RideAnalysis) -> some View {
    Section {
      LabeledContent("Strecke", value: GPXModel.distance(analysis.route.length))
      if let time = analysis.route.legs.first?.from.time {
        LabeledContent("Beginn", value: time.formatted(date: .abbreviated, time: .shortened))
      }
      if let seconds = analysis.total.duration, let speed = analysis.total.speed {
        LabeledContent(
          "Dauer", value: Duration.seconds(seconds).formatted(.time(pattern: .hourMinuteSecond)))
        LabeledContent(
          "Durchschnitt", value: "\(speed.formatted(.number.precision(.fractionLength(1)))) km/h")
      }
      if let gain = analysis.total.ascent, let loss = analysis.total.descent {
        LabeledContent("Anstieg", value: "\(Int(gain.rounded())) m")
        LabeledContent("Abstieg", value: "\(Int(loss.rounded())) m")
      }
      if let curves = analysis.curves {
        LabeledContent("Kurven geschätzt", value: String(curves))
      }
      if !analysis.route.isExample {
        LeanEstimate(analysis: analysis)
      }
    } header: {
      Text("Auswertung")
    } footer: {
      VStack(alignment: .leading, spacing: 4) {
        if analysis.total.duration == nil {
          Text("Für Dauer und Geschwindigkeit fehlen durchgehend aufsteigende Zeitstempel.")
        }
        if analysis.total.ascent == nil {
          Text("Die Höhendaten fehlen oder sind unvollständig.")
        } else {
          Text("Die summierten Höhenunterschiede können durch Messrauschen zu groß ausfallen.")
        }
        if analysis.curves != nil {
          Text(
            "Kurven zählen ab 30° zusammenhängender Richtungsänderung. Berücksichtigt werden Abstände von 15 bis 100 m."
          )
        } else {
          Text("Für die Kurvenschätzung fehlen ausreichend dicht gesetzte Punkte.")
        }
      }
    }
  }

  private struct LeanEstimate: View {
    let analysis: RideAnalysis
    @State private var degrees: Int?
    @State private var evaluated = false

    var body: some View {
      VStack(alignment: .leading, spacing: 6) {
        if let degrees {
          LabeledContent("Schräglage, max. geschätzt", value: "ca. \(degrees)°")
          Text(
            "Näherung aus GPS-Tempo und Richtungswechseln in gleichmäßigen Kurven, auf 5° gerundet. Straßenneigung und Körperhaltung fehlen. Die tatsächliche Schräglage kann abweichen."
          )
          .font(.footnote).foregroundStyle(.secondary)
        } else if evaluated {
          Text(
            "Für die Schräglagenschätzung fehlen gleichmäßige Kurven mit dichten GPS-Punkten und Zeitangaben."
          )
          .font(.footnote).foregroundStyle(.secondary)
        } else {
          ProgressView("Kurven werden ausgewertet …")
        }
      }
      .task {
        guard !evaluated else { return }
        let value = await analysis.estimatedMaximumLeanDegrees()
        guard !Task.isCancelled else { return }
        degrees = value
        evaluated = true
      }
    }
  }
}

private struct RideOverview: View {
  let analysis: RideAnalysis
  @State private var fraction = 0.0
  @State private var elevated = true
  @State private var playing = false
  @Environment(\.scenePhase) private var phase

  private var route: GPXRoute { analysis.route }

  var body: some View {
    Section {
      VStack(alignment: .leading, spacing: 12) {
        Text(route.name).font(.title2.bold())
        if route.isExample {
          Text("Beispiel mit simulierten Höhen und Zeiten").font(.caption).foregroundStyle(
            .secondary)
        }
        GPXSketch(route: route, meters: fraction * route.length, elevation: elevated)
          .frame(height: 180)
          .background(
            Color(red: 0.06, green: 0.11, blue: 0.18), in: RoundedRectangle(cornerRadius: 16))
        if route.plot.heightRange != nil {
          Toggle("3D · Höhen überhöht", isOn: $elevated)
            .accessibilityIdentifier("rides.elevation")
        }
        if let elevations = analysis.elevations {
          Text("Höhenprofil").font(.subheadline.bold())
          RideElevation(route: route, range: elevations, fraction: fraction)
            .frame(height: 74)
          HStack {
            Text("Min. \(Int(elevations.lowerBound.rounded())) m")
            Spacer()
            Text("Max. \(Int(elevations.upperBound.rounded())) m")
          }.font(.caption).foregroundStyle(.secondary)
        }
        HStack {
          Button {
            if fraction >= 1 { fraction = 0 }
            playing.toggle()
          } label: {
            Image(systemName: playing ? "pause.fill" : "play.fill").frame(width: 44, height: 44)
          }
          .buttonStyle(.borderless)
          .accessibilityLabel(playing ? "Pause" : "Vorschau abspielen")
          .accessibilityIdentifier("rides.play")
          Slider(value: $fraction, in: 0...1) { editing in if editing { playing = false } }
            .accessibilityLabel("Streckenposition")
          Text(GPXModel.distance(fraction * route.length)).font(.subheadline.monospacedDigit())
        }
        Text("Vorschau im Zeitraffer").font(.caption).foregroundStyle(.secondary)
      }
    }
    .task(id: playing) {
      guard playing else { return }
      while !Task.isCancelled {
        do { try await Task.sleep(for: .milliseconds(200)) } catch { return }
        guard playing, !Task.isCancelled else { return }
        fraction = min(1, fraction + 1.0 / 150)
        if fraction >= 1 {
          playing = false
          return
        }
      }
    }
    .onDisappear { playing = false }
    .onChange(of: phase) { if phase != .active { playing = false } }
  }
}

private struct RideElevation: View {
  let route: GPXRoute
  let range: ClosedRange<Double>
  let fraction: Double

  var body: some View {
    Canvas { context, size in
      func point(_ meters: Double, _ height: Double) -> CGPoint {
        let y =
          range.lowerBound == range.upperBound
          ? 0.5 : (range.upperBound - height) / (range.upperBound - range.lowerBound)
        return CGPoint(x: meters / route.length * size.width, y: 3 + y * (size.height - 6))
      }
      var path = Path()
      var fresh = true
      for leg in route.legs {
        guard let a = leg.from.elevation, let b = leg.to.elevation else {
          fresh = true
          continue
        }
        if fresh || leg.startsSegment { path.move(to: point(leg.start, a)) }
        path.addLine(to: point(leg.end, b))
        fresh = false
      }
      context.stroke(path, with: .color(.teal), lineWidth: 2)
      let x = fraction * size.width
      context.fill(Path(CGRect(x: x, y: 0, width: 2, height: size.height)), with: .color(.orange))
    }.accessibilityHidden(true)
  }
}

private struct RideSplits: View {
  let splits: [RideAnalysis.Split]

  var body: some View {
    List {
      Section {
        ForEach(splits) { split in
          VStack(alignment: .leading, spacing: 5) {
            HStack {
              Text("Abschnitt \(split.id)").font(.headline)
              Spacer()
              Text(GPXModel.distance(split.length)).monospacedDigit()
            }
            HStack {
              if let duration = split.duration, let speed = split.speed {
                Text(Duration.seconds(duration).formatted(.time(pattern: .hourMinuteSecond)))
                Text("\(speed.formatted(.number.precision(.fractionLength(1)))) km/h")
              }
              if let gain = split.ascent {
                Label("\(Int(gain.rounded())) m", systemImage: "arrow.up.right")
              }
            }.font(.subheadline).foregroundStyle(.secondary)
          }
        }
      } header: {
        Text("Je 1 km und Reststrecke")
      } footer: {
        Text(
          "Zeit und Höhenunterschiede werden an der Kilometergrenze proportional zur Strecke aufgeteilt. Fehlende Daten bleiben leer."
        )
      }
    }.navigationTitle("Kilometerabschnitte").navigationBarTitleDisplayMode(.inline)
  }
}
