import SwiftUI

struct RouteWeatherSection: View {
  let model: GPXGuidance
  private var weather: RouteWeather { model.routeWeather }
  @State private var confirm = false

  var body: some View {
    Section {
      if weather.requested != nil {
        TimelineView(.periodic(from: .now, by: 60)) { context in
          let preview = model.weatherPreview(at: context.date)
          VStack(alignment: .leading, spacing: 14) {
            ForEach(preview) { row in
              let forecast = row.sample.forecast
              VStack(alignment: .leading, spacing: 4) {
                Label(
                  "In \(GPXModel.distance(row.ahead)) · ca. \(row.eta.formatted(date: .omitted, time: .shortened))",
                  systemImage: forecast.reading.condition.symbol
                ).font(.headline)
                Text(forecast.reading.condition.name + " · " + forecast.detail)
                Text("Abruf vor \(row.ageMinutes) min")
                  .font(.footnote).foregroundStyle(.secondary)
              }
            }
            if preview.isEmpty && !weather.busy {
              Text("Keine zeitlich passende Prognose voraus.").foregroundStyle(.secondary)
            }
          }
        }
      }
      if let notice = weather.notice { Text(notice).font(.footnote) }
      if weather.busy {
        Button("Wetterabfrage abbrechen") { weather.cancel() }
      } else {
        Button("Wetter voraus abrufen", systemImage: "cloud.sun") { confirm = true }
          .accessibilityIdentifier("guidance.weather")
          .confirmationDialog(
            "Wetter für die Reststrecke?", isPresented: $confirm, titleVisibility: .visible
          ) {
            Button("Einmal abrufen") { model.requestWeather() }
            Button("Abbrechen", role: .cancel) {}
          } message: {
            Text(
              "Bis zu drei gerundete Punkte voraus auf der GPX-Linie werden an Open-Meteo gesendet. Auch gerundete Positionen können private Orte erkennen lassen."
            )
          }
      }
      if weather.requested != nil {
        if model.live {
          Toggle(
            "Alle 30 Minuten im Vordergrund abrufen",
            isOn: Binding(get: { weather.automatic }, set: weather.setAutomatic)
          ).accessibilityIdentifier("guidance.weather.auto")
        }
        Button("Tourwetter entfernen", role: .destructive) { weather.clear() }
      }
    } header: {
      Text("Wetter voraus")
    } footer: {
      VStack(alignment: .leading, spacing: 5) {
        Text(
          "[Open-Meteo](https://open-meteo.com/) erhält je Abruf bis zu drei Streckenpunkte mit zwei Nachkommastellen. Bei GPS-Verlust oder beim Verlassen des Vordergrunds endet die Automatik."
        )
        Text(
          model.schedule == nil
            ? "Ankunft geschätzt mit 60 km/h ohne Pausen."
            : "Ankunft geschätzt mit Tempo, Puffer und Halten aus dem Tourplan.")
        Text("Prognose für einzelne Orte und Stunden. Keine Aussage über die gesamte Strecke.")
      }
    }
  }
}

struct RouteWeatherHint: View {
  let model: GPXGuidance

  var body: some View {
    if model.routeWeather.requested != nil, model.weatherMatch != nil {
      TimelineView(.periodic(from: .now, by: 60)) { context in
        let rows = model.weatherPreview(at: context.date)
        if let row = rows.first(where: { $0.rainy }) ?? rows.first {
          let forecast = row.sample.forecast
          VStack(alignment: .leading, spacing: 4) {
            Label(
              "Prognose in \(GPXModel.distance(row.ahead)) · \(forecast.reading.condition.name)",
              systemImage: forecast.reading.condition.symbol
            ).bold()
            Text(forecast.detail)
            Text("Open-Meteo · Abruf vor \(row.ageMinutes) min").font(.caption)
          }
          .font(.subheadline)
          .foregroundStyle(row.rainy ? Color.orange : Color.mint)
          .accessibilityIdentifier("focus.weather")
        }
      }
    }
  }
}
