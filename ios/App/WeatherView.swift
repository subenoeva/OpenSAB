import SwiftUI

struct WeatherView: View {
  let model: WeatherModel
  var canShare = false
  @State private var query = ""
  @State private var shareWeather = false
  @State private var request: Task<Void, Never>?
  @State private var confirmingDelete = false
  @FocusState private var editing: Bool

  private var canSearch: Bool {
    !model.isBusy && (2...100).contains(query.trimmingCharacters(in: .whitespacesAndNewlines).count)
  }

  var body: some View {
    Form {
      if let snapshot = model.snapshot {
        forecast(snapshot)
        if canShare && !model.isStale {
          Toggle("Im Cockpit-Test anzeigen", isOn: $shareWeather)
            .accessibilityIdentifier("weather.share")
          Text("Nur solange diese Ansicht geöffnet ist.").font(.footnote).foregroundStyle(
            .secondary)
        }
      }
      Section {
        TextField("Ort oder PLZ", text: $query)
          .focused($editing)
          .submitLabel(.search)
          .autocorrectionDisabled()
          .onSubmit { search() }
          .disabled(model.isBusy)
          .accessibilityIdentifier("weather.query")
        Button("Suchen", systemImage: "magnifyingglass") { search() }
          .disabled(!canSearch)
          .accessibilityIdentifier("weather.search")
      } header: {
        Text(model.snapshot == nil ? "Ort wählen" : "Ort ändern")
      } footer: {
        Text(
          "Open-Meteo erhält beim Suchen deinen Suchtext und beim Wetterabruf die gerundeten Koordinaten des gewählten Orts. Dein iPhone-Standort bleibt privat."
        )
      }
      if model.isBusy {
        HStack {
          ProgressView()
          Text("Daten werden geladen …")
          Spacer()
          Button("Abbrechen") { stop() }
        }
      }
      if let error = model.error {
        Label(error, systemImage: "exclamationmark.triangle")
          .foregroundStyle(.primary)
          .accessibilityIdentifier("weather.error")
      }
      if !model.matches.isEmpty {
        Section("Wetter abrufen für") {
          ForEach(model.matches) { place in
            Button {
              query = ""
              load(place)
            } label: {
              VStack(alignment: .leading) {
                Text(place.name)
                if !place.region.isEmpty {
                  Text(place.region).font(.subheadline).foregroundStyle(.secondary)
                }
              }
            }
          }
        }
        .disabled(model.isBusy)
      }
      if model.snapshot != nil {
        Button("Wetterdaten löschen", systemImage: "trash", role: .destructive) {
          confirmingDelete = true
        }
        .accessibilityIdentifier("weather.delete")
        .confirmationDialog(
          "Ort und Vorhersage auf diesem iPhone löschen?", isPresented: $confirmingDelete,
          titleVisibility: .visible
        ) {
          Button("Löschen", role: .destructive) {
            stop()
            query = ""
            shareWeather = false
            model.delete()
          }
        }
      }
      Section("Quellen") {
        Link("Wetter von Open-Meteo", destination: URL(string: "https://open-meteo.com/")!)
        Link("Ortsdaten von GeoNames", destination: URL(string: "https://www.geonames.org/")!)
      }
    }
    .navigationTitle("Wetter")
    .navigationBarTitleDisplayMode(.inline)
    .task(id: shareWeather ? model.snapshot?.readings.first?.date : nil) {
      guard shareWeather, let snapshot = model.snapshot, let current = snapshot.readings.first,
        !snapshot.isStale(at: .now)
      else {
        ClusterFeed.shared.weather = nil
        return
      }
      ClusterFeed.shared.weather = "\(current.degrees) °C · \(current.condition.name)"
      do {
        try await Task.sleep(
          for: .seconds(max(0, current.date.addingTimeInterval(7200).timeIntervalSinceNow)))
      } catch { return }
      shareWeather = false
      ClusterFeed.shared.weather = nil
    }
    .onDisappear {
      stop()
      shareWeather = false
      ClusterFeed.shared.weather = nil
    }
  }

  @ViewBuilder private func forecast(_ snapshot: WeatherSnapshot) -> some View {
    if let current = snapshot.readings.first {
      Section {
        VStack(alignment: .leading, spacing: 10) {
          Text(snapshot.place.name).font(.title2.bold())
          if !snapshot.place.region.isEmpty { Text(snapshot.place.region).font(.subheadline) }
          Label("\(current.degrees) °C", systemImage: current.condition.symbol)
            .font(.system(.largeTitle, design: .rounded, weight: .bold))
          Text(current.condition.name).font(.headline)
          Text(
            "Stand \(snapshot.time(current.date, includingDate: true)) · \(snapshot.place.localTimeZone.identifier)"
          )
          .font(.footnote).foregroundStyle(.white.opacity(0.9))
          TimelineView(.periodic(from: .now, by: 60)) { context in
            if snapshot.isStale(at: context.date) {
              Label(
                "Veraltete Daten. Bitte aktualisieren.", systemImage: "clock.badge.exclamationmark"
              )
              .font(.subheadline.bold()).foregroundStyle(.yellow)
            }
          }
        }
        .padding(.vertical, 8)
        .foregroundStyle(.white)
        .listRowBackground(
          LinearGradient(
            colors: [
              Color(red: 0.08, green: 0.29, blue: 0.48), Color(red: 0.04, green: 0.10, blue: 0.19),
            ],
            startPoint: .topLeading, endPoint: .bottomTrailing))
        ForEach(snapshot.readings.dropFirst()) { reading in
          LabeledContent {
            Text("\(reading.degrees) °C").monospacedDigit()
          } label: {
            Label(
              "\(snapshot.time(reading.date)) · \(reading.condition.name)",
              systemImage: reading.condition.symbol)
          }
        }
        Button("Aktualisieren", systemImage: "arrow.clockwise") { load(snapshot.place) }
          .accessibilityIdentifier("weather.refresh")
          .disabled(model.isBusy)
      } footer: {
        Text(
          "Die letzte Vorhersage bleibt für die Offline-Nutzung zwischengespeichert. Nur du löst Aktualisierungen aus."
        )
      }
    }
  }

  private func search() {
    guard canSearch else { return }
    editing = false
    request = Task { [query] in await model.search(query) }
  }

  private func load(_ place: WeatherPlace) {
    shareWeather = false
    editing = false
    request = Task { await model.load(place) }
  }

  private func stop() {
    request?.cancel()
    request = nil
    model.cancel()
  }
}
