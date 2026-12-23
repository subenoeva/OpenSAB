import SwiftUI

struct TourForecast: Sendable {
  let reading: WeatherReading
  let precipitation: Int
  var wind: Int?

  var detail: String {
    let breeze = wind.map { " · Wind \($0) km/h" } ?? ""
    return "\(reading.degrees) °C · \(precipitation) % Niederschlag" + breeze
  }
}

extension WeatherClient {
  func tourForecast(at stop: TourPlan.Stop) async throws -> TourForecast {
    struct Forecast: Decodable {
      struct Hourly: Decodable {
        enum CodingKeys: String, CodingKey {
          case time
          case temperature = "temperature_2m"
          case code = "weather_code"
          case daylight = "is_day"
          case rain = "precipitation_probability"
          case wind = "wind_speed_10m"
        }
        let time: [Double]
        let temperature: [Double?]
        let code: [Int?]
        let daylight: [Int?]
        let rain: [Int?]
        let wind: [Double?]?
      }
      let hourly: Hourly
    }
    guard stop.point.isValid else { throw WeatherError.invalidQuery }
    let response: Forecast = try await request(
      host: "api.open-meteo.com", path: "/v1/forecast",
      params: [
        "latitude": String(format: "%.2f", stop.point.lat),
        "longitude": String(format: "%.2f", stop.point.lon),
        "hourly": "temperature_2m,weather_code,is_day,precipitation_probability,wind_speed_10m",
        "wind_speed_unit": "kmh", "temperature_unit": "celsius",
        "forecast_days": "7", "timeformat": "unixtime",
      ])
    let data = response.hourly
    let timestamp = stop.eta.timeIntervalSince1970
    guard
      let i = data.time.indices.min(by: {
        abs(data.time[$0] - timestamp) < abs(data.time[$1] - timestamp)
      }),
      abs(data.time[i] - timestamp) <= 1800,
      data.temperature.count == data.time.count, let temperature = data.temperature[i],
      data.code.count == data.time.count, let code = data.code[i],
      data.daylight.count == data.time.count, let day = data.daylight[i], (0...1).contains(day),
      data.rain.count == data.time.count,
      let precipitation = data.rain[i], (0...100).contains(precipitation)
    else { throw WeatherError.invalidResponse }
    let reading = WeatherReading(
      date: Date(timeIntervalSince1970: data.time[i]),
      temperature: temperature, code: code, daylight: day == 1)
    guard reading.isValid else { throw WeatherError.invalidResponse }
    var wind: Int?
    if let hourlyWind = data.wind {
      guard hourlyWind.count == data.time.count else { throw WeatherError.invalidResponse }
      if let value = hourlyWind[i] {
        guard (0...500).contains(value) else { throw WeatherError.invalidResponse }
        wind = Int(value.rounded())
      }
    }
    return TourForecast(reading: reading, precipitation: precipitation, wind: wind)
  }
}

extension TourPlan {
  /// Always keep file-relative distances, even when the editor displays the return leg.
  func landmarks(on route: GPXRoute) -> [GPXMarker] {
    guard breaks.count < Self.limit, let markers = route.source.markers else { return [] }
    let points = markers.filter { marker in
      guard marker.turn == nil, marker.label != nil else { return false }
      let meters = marker.meters(on: route)
      guard meters >= 1, route.length - meters >= 1,
        !breaks.contains(where: { abs($0.meters - meters) < 1 })
      else { return false }
      // Segment endpoints share a distance with the other side of a gap.
      if marker.fraction == 0 && route.legs[marker.leg].startsSegment { return false }
      let next = marker.leg + 1
      if marker.fraction == 1 && next < route.legs.count && route.legs[next].startsSegment {
        return false
      }
      return true
    }
    return reversed ? Array(points.reversed()) : points
  }
}

struct TourPreparationView: View {
  let route: GPXRoute
  @State private var plan = TourPlan()
  @State private var editing: TourPlan.Break?
  @State private var storage: TourPlanStore?
  @State private var saved: TourPlan?
  @State private var error: String?
  @State private var removing = false
  @State private var forecasts: [String: TourForecast] = [:]
  @State private var loading: Task<Void, Never>?
  @State private var requested = false
  @State private var battery: Int?
  @State private var bikeID: UUID?
  private let maintenance = MaintenanceStore.shared
  private var stops: [TourPlan.Stop] { plan.stops(on: route) }

  var body: some View {
    List {
      Section {
        VStack(alignment: .leading, spacing: 10) {
          Text(route.name).font(.headline)
          GPXSketch(
            route: route, meters: 0, showCursor: false, swapEndpoints: plan.reversed,
            stopMeters: plan.ordered.map(\.meters)
          )
          .frame(height: 110).padding(6)
          .background(
            Color(red: 0.045, green: 0.09, blue: 0.14), in: RoundedRectangle(cornerRadius: 12))
          HStack {
            Label(GPXModel.distance(route.length), systemImage: "road.lanes")
            Spacer()
            let minutes = Int(
              ((stops.last?.eta ?? plan.departure).timeIntervalSince(plan.departure) / 60).rounded(
                .up))
            Label(
              minutes < 60 ? "ca. \(minutes) min" : "ca. \(minutes / 60) h \(minutes % 60) min",
              systemImage: "clock")
          }.font(.subheadline.monospacedDigit())
        }.padding(.vertical, 6)
        Toggle("Tour umkehren", isOn: $plan.reversed).accessibilityIdentifier("prepare.reverse")
        NavigationLink {
          GuidanceView(route: route, plan: plan)
        } label: {
          Label("Einstieg wählen", systemImage: "location.north.circle")
        }.accessibilityIdentifier("prepare.go")
      } footer: {
        if route.isSegmented {
          Text("Lücken zwischen Abschnitten zählen nicht zur Fahrzeit oder Strecke.")
        }
      }
      Section {
        DatePicker("Abfahrt", selection: $plan.departure)
        Stepper("Ø \(plan.speed) km/h", value: $plan.speed, in: 20...120, step: 5)
        Stepper("Zeitpuffer · \(plan.pauses) min", value: $plan.pauses, in: 0...240, step: 15)
      } footer: {
        Text(
          "Der Zeitpuffer verteilt sich auf die Strecke. Geplante Aufenthalte kommen dazu. Alle Zeiten gelten in der Zeitzone des iPhones."
        )
      }
      Section {
        ForEach(Array(stops.enumerated()), id: \.element.id) { index, stop in
          if let pause = stop.pause {
            Button {
              editing = pause
            } label: {
              HStack {
                Image(systemName: "\(index).circle.fill")
                  .font(.title2).foregroundStyle(.orange).accessibilityLabel("Halt \(index)")
                stopRow(stop)
                  .foregroundStyle(.primary)
                Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
              }
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("prepare.stop.\(index)")
          } else {
            stopRow(stop)
          }
        }
        if let next = plan.suggestion(on: route) {
          Button("Halt hinzufügen", systemImage: "plus.circle") { editing = next }
            .accessibilityIdentifier("prepare.add")
          let places = plan.landmarks(on: route)
          if !places.isEmpty {
            DisclosureGroup("Halt aus GPX-Punkten wählen (\(places.count))") {
              ForEach(places.indices, id: \.self) { i in
                let place = places[i]
                let meters = place.meters(on: route)
                let name = place.label ?? "Pause"
                Button {
                  editing = TourPlan.Break(
                    name: String(name.prefix(40)), meters: meters, minutes: 15)
                } label: {
                  LabeledContent {
                    Text(GPXModel.distance(plan.reversed ? route.length - meters : meters))
                      .monospacedDigit()
                  } label: {
                    Text(verbatim: name)
                  }
                }.accessibilityIdentifier("prepare.landmark.\(i)")
              }
            }
          }
        } else if plan.breaks.count == TourPlan.limit {
          Text("Alle \(TourPlan.limit) Halte eingeplant. Zum Bearbeiten einen Halt antippen.")
            .font(.footnote).foregroundStyle(.secondary)
        }
        if loading != nil {
          Button("Wetterabfrage abbrechen") { reset() }
        } else {
          Button("Wetter entlang der Tour", systemImage: "cloud.sun") { refresh() }
            .accessibilityIdentifier("prepare.weather")
        }
      } header: {
        Text("Zeitplan")
      } footer: {
        Text(
          "Nur auf Abruf gehen \(stops.count) gerundete Positionen (zwei Nachkommastellen) an [Open-Meteo](https://open-meteo.com/). Vorhersage zur Ankunft für bis zu sieben Tage. Ab dem Einstieg zeigt das iPhone den nächsten Halt und schätzt die Zielzeit neu. Die GPX-Linie bleibt gleich."
        )
      }
      if let storage {
        Section {
          Button(
            saved == plan ? "Plan gespeichert" : "Plan speichern",
            systemImage: saved == plan ? "checkmark.circle" : "square.and.arrow.down"
          ) {
            do {
              try storage.save(plan)
              saved = plan
            } catch {
              self.error = "Der Tourplan konnte nicht gespeichert werden. Öffne die Strecke erneut."
            }
          }.disabled(saved == plan || !plan.isValid(on: route))
            .accessibilityIdentifier("prepare.save")
          if let saved {
            if saved != plan {
              Button("Änderungen verwerfen") { plan = saved }
            }
            Button("Gespeicherten Plan löschen", role: .destructive) { removing = true }
              .accessibilityIdentifier("prepare.delete")
          }
        } footer: {
          Text(
            "Nur auf diesem iPhone. Gespeichert werden Abfahrt, Richtung, Tempo, Puffer und Halte. Beim Löschen oder Ersetzen der Strecke entfällt der Plan."
          )
        }
      } else if route.storedFile == nil {
        Section {
          Text(
            "Für die Demo gilt der Plan bis zum Verlassen der Ansicht. Bei eigenen Strecken kannst du ihn speichern."
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
      }
      Section("Vor der Abfahrt") {
        if let battery { LabeledContent("iPhone-Akku", value: "\(battery) %") }
        if maintenance.unreadable {
          Text("Wartungsdaten momentan nicht lesbar.")
        } else if !maintenance.bikes.isEmpty {
          Picker("Motorrad", selection: $bikeID) {
            Text("Auswählen").tag(nil as UUID?)
            ForEach(maintenance.bikes) { bike in Text(bike.name).tag(Optional(bike.id)) }
          }
          if let bike = maintenance.bikes.first(where: { $0.id == bikeID }) {
            let due = plan.due(for: bike, on: route)
            Text(
              bike.tasks.isEmpty
                ? "Keine Wartung hinterlegt."
                : due.isEmpty
                  ? "Bis zum Ziel ist laut Wartungsplan nichts fällig."
                  : "Bis zum Ziel fällig · " + due.joined(separator: ", "))
          }
        }
        Text(
          "Prüfe vor der Abfahrt den Ladestand des Headsets und den Verlauf der Strecke. Die GPX-Linie funktioniert offline. Straßenzufahrten brauchen eine Verbindung."
        )
        .font(.footnote).foregroundStyle(.secondary)
      }
    }
    .navigationTitle("Tour vorbereiten").navigationBarTitleDisplayMode(.inline)
    .sheet(item: $editing) { stop in
      TourBreakEditor(route: route, plan: $plan, draft: stop)
    }
    .confirmationDialog(
      "Gespeicherten Tourplan löschen?", isPresented: $removing, titleVisibility: .visible
    ) {
      Button("Plan löschen", role: .destructive) {
        do {
          try storage?.delete()
          saved = nil
          plan = TourPlan()
        } catch { self.error = "Der Tourplan konnte nicht gelöscht werden." }
      }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text("Die Planung wird zurückgesetzt. Strecke und Navigationsfortschritt bleiben erhalten.")
    }
    .alert("Tourplan", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } }))
    {
      Button("OK") { error = nil }
    } message: {
      Text(error ?? "")
    }
    .onAppear {
      if storage == nil, let file = route.storedFile {
        let store = TourPlanStore(route: route, file: file)
        storage = store
        do {
          if let previous = try store.load() {
            saved = previous
            plan = previous
          }
        } catch {
          self.error = "Der gespeicherte Plan ist nicht lesbar. Die Strecke bleibt verfügbar."
        }
      }
      if maintenance.bikes.count == 1 { bikeID = maintenance.bikes.first?.id }
      let device = UIDevice.current
      let monitoring = device.isBatteryMonitoringEnabled
      device.isBatteryMonitoringEnabled = true
      if device.batteryLevel >= 0 { battery = Int((100 * device.batteryLevel).rounded()) }
      device.isBatteryMonitoringEnabled = monitoring
    }
    .onChange(of: plan) { reset() }
    .onDisappear { reset() }
  }

  private func stopRow(_ stop: TourPlan.Stop) -> some View {
    VStack(alignment: .leading, spacing: 5) {
      LabeledContent(stop.title, value: stop.eta.formatted(date: .abbreviated, time: .shortened))
      if let pause = stop.pause {
        Text("\(GPXModel.distance(stop.meters)) ab Start · \(pause.minutes) min")
          .font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
        if pause.minutes > 0 {
          let today = Calendar.current.isDate(stop.eta, inSameDayAs: stop.leave)
          Text(
            "Weiter · \(stop.leave.formatted(date: today ? .omitted : .abbreviated, time: .shortened))"
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
      }
      if let weather = forecasts[stop.id] {
        let condition = weather.reading.condition
        Label(
          "\(condition.name) · \(weather.detail)",
          systemImage: condition.symbol
        ).font(.footnote).foregroundStyle(.secondary)
      } else if requested && loading == nil {
        Text("Keine Vorhersage verfügbar").font(.footnote).foregroundStyle(.secondary)
      }
    }
  }

  private func reset() {
    loading?.cancel()
    loading = nil
    requested = false
    forecasts = [:]
  }

  private func refresh() {
    reset()
    requested = true
    let points = stops
    loading = Task {
      let client = WeatherClient()
      for point in points {
        let result = try? await client.tourForecast(at: point)
        guard !Task.isCancelled else { return }
        forecasts[point.id] = result
      }
      loading = nil
    }
  }
}
