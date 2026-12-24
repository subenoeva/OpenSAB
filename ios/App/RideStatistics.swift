import Charts
import SwiftUI

struct RideStatistics {
  /// One pass over an already loaded GPX. Never retain the route or persist the
  /// process-local duplicate key. Gaps contribute neither distance nor duration.
  struct Measurement: Sendable {
    let date: Date
    let seconds: Double
    let meters: Double
    let ascent: Double?
    let key: Int

    init?(_ route: GPXRoute) {
      guard route.source.rideCount == 1, let start = route.legs.first?.from.time else { return nil }
      var hash = Hasher()
      var prior = start
      var duration = 0.0
      var climbing: Double? = 0
      for leg in route.legs {
        guard let a = leg.from.time, let b = leg.to.time, a >= prior, b > a else { return nil }
        prior = b
        if let low = leg.from.elevation, let high = leg.to.elevation {
          climbing = climbing.map { $0 + max(0, high - low) }
        } else {
          climbing = nil
        }
        duration += b.timeIntervalSince(a)
        if leg.startsSegment {
          hash.combine(leg.from.lat)
          hash.combine(leg.from.lon)
          hash.combine(a)
        }
        hash.combine(leg.to.lat)
        hash.combine(leg.to.lon)
        hash.combine(b)
      }
      date = start
      seconds = duration
      meters = route.length
      ascent = climbing
      key = hash.finalize()
    }
  }

  struct Ride: Identifiable {
    let id: UUID
    let bike: UUID?
    let name: String
    let data: Measurement
    let year: Int
    let month: Int
  }
  struct Summary {
    let rides: [Ride]
    var count: Int { rides.count }
    var meters: Double { rides.reduce(0) { $0 + $1.data.meters } }
    var duration: Double { rides.reduce(0) { $0 + $1.data.seconds } }
    var longest: Ride? { rides.max { $0.data.meters < $1.data.meters } }
    var climb: Ride? {
      rides.filter { $0.data.ascent != nil }.max { ($0.data.ascent ?? 0) < ($1.data.ascent ?? 0) }
    }
  }

  /// Explicitly opened, memory-only samples. Never passed to RideStore.
  static let samples: [RideStore.Entry] = {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone.gmt
    return (0..<12).compactMap { i in
      let date = calendar.date(from: DateComponents(year: 2025 + i / 6, month: 4 + i % 6, day: 15))
      guard let date else { return nil }
      let distance = Double(60 + ((i * 43) % 121))
      let points = [
        GPXPoint(lat: 0, lon: 0, elevation: 10, time: date),
        GPXPoint(
          lat: 0, lon: distance / 111, elevation: distance * 3,
          time: date.addingTimeInterval(distance * 72)),
      ]
      guard let route = try? GPXRoute(.init(name: "Beispielrunde \(i + 1)", segments: [points]))
      else { return nil }
      return RideStore.Entry(id: UUID(), route: route, imported: date)
    }
  }()

  let rides: [Ride]
  let duplicates: Int
  let skipped: Int

  init(entries: [RideStore.Entry], bikes: [MaintenanceBike], timeZone: TimeZone = .current) {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = timeZone
    var manual = [UUID: UUID]()
    var credit = [UUID: UUID]()
    for bike in bikes {
      for id in bike.statisticsRides ?? [] { manual[id] = bike.id }
      for id in bike.creditedRides ?? [] { credit[id] = bike.id }
    }
    var result = [Int: Ride]()
    var omitted = 0
    // Prefer a credited ride, then a manually assigned one, then the earliest import.
    for item in entries.sorted(by: { $0.imported < $1.imported }) {
      guard let data = item.measurement else {
        omitted += 1
        continue
      }
      let bike = credit[item.id] ?? manual[item.id]
      if let prior = result[data.key] {
        if credit[prior.id] != nil || (credit[item.id] == nil && (prior.bike != nil || bike == nil))
        {
          continue
        }
      }
      result[data.key] = Ride(
        id: item.id, bike: bike, name: item.name, data: data,
        year: calendar.component(.year, from: data.date),
        month: calendar.component(.month, from: data.date))
    }
    rides = result.values.sorted { $0.data.date > $1.data.date }
    skipped = omitted
    duplicates = entries.count - omitted - rides.count
  }

  func summary(year: Int? = nil, month: Int? = nil, bike: UUID? = nil) -> Summary {
    Summary(
      rides: rides.filter {
        (year == nil || year == $0.year) && (month == nil || month == $0.month)
          && (bike == nil || bike == $0.bike)
      })
  }
}

struct RideBikeAssignment: View {
  let id: UUID
  private let store = MaintenanceStore.shared
  @State private var error: String?
  var body: some View {
    if !store.bikes.isEmpty && !store.unreadable {
      Section {
        if let credited = store.credited(to: id) {
          LabeledContent("Motorrad", value: credited.name)
          Text("GPS-Strecke bereits in der Wartung angerechnet.").font(.footnote)
        } else {
          Picker(
            "Motorrad",
            selection: Binding(
              get: { store.bikes.first { $0.statisticsRides?.contains(id) == true }?.id },
              set: { bike in
                do {
                  try store.assignStatistics(id, to: bike)
                  self.error = nil
                } catch { self.error = error.localizedDescription }
              })
          ) {
            Text("Ohne Zuordnung").tag(UUID?.none)
            ForEach(store.bikes) { bike in Text(bike.name).tag(Optional(bike.id)) }
          }.accessibilityIdentifier("rides.assign")
          Text("Nur für die Statistik. Der Kilometerstand bleibt unverändert.").font(.footnote)
        }
        if let error { Text(error).foregroundStyle(.red) }
      } header: {
        Text("Fahrzeug")
      }
    }
  }
}

struct RideStatisticsView: View {
  let entries: [RideStore.Entry]
  var rideStore: RideStore?
  var example = false
  private let store = MaintenanceStore.shared
  @State private var year: Int?
  @State private var month: Int?
  @State private var bike: UUID?
  @State private var first: UUID?
  @State private var second: UUID?

  private func duration(_ value: Double) -> String {
    Duration.seconds(value).formatted(.time(pattern: .hourMinuteSecond))
  }

  var body: some View {
    let report = RideStatistics(
      entries: entries, bikes: example || store.unreadable ? [] : store.bikes)
    let selected = report.summary(year: year, month: month, bike: bike)
    let yearly = report.summary(year: year, bike: bike)
    List {
      if example {
        Label("Beispieldaten · nur zur Vorschau", systemImage: "play.circle")
      }
      if !report.rides.isEmpty {
        Section {
          Picker("Zeitraum", selection: $year) {
            Text("Alle Jahre").tag(Int?.none)
            ForEach(Set(report.rides.map(\.year)).sorted(by: >), id: \.self) { y in
              Text(String(y)).tag(Optional(y))
            }
          }
          if year != nil {
            Picker("Monat", selection: $month) {
              Text("Ganzes Jahr").tag(Int?.none)
              ForEach(1...12, id: \.self) { m in
                Text(Calendar(identifier: .gregorian).monthSymbols[m - 1]).tag(Optional(m))
              }
            }
          }
          if !example && !store.bikes.isEmpty && !store.unreadable {
            Picker("Motorrad", selection: $bike) {
              Text("Alle").tag(UUID?.none)
              ForEach(store.bikes) { bike in Text(bike.name).tag(Optional(bike.id)) }
            }
          }
        }
        Section {
          Text(GPXModel.distance(selected.meters)).font(.largeTitle.bold()).monospacedDigit()
            .accessibilityIdentifier("rides.total")
          LabeledContent("Fahrten", value: String(selected.count))
          LabeledContent("Aufzeichnungszeit", value: duration(selected.duration))
          if let year {
            let previous = report.summary(year: year - 1, month: month, bike: bike)
            if previous.count > 0 {
              LabeledContent(
                "Vorjahr · gleicher Zeitraum", value: GPXModel.distance(previous.meters))
            }
          }
          if yearly.count > 0 {
            Chart(1...12, id: \.self) { m in
              let meters = yearly.rides.lazy.filter { $0.month == m }.reduce(0) {
                $0 + $1.data.meters
              }
              BarMark(x: .value("Monat", String(m)), y: .value("km", meters / 1000))
                .foregroundStyle(
                  month == nil || month == m ? Color.orange : Color.secondary.opacity(0.35))
            }
            .chartYAxisLabel("km")
            .frame(height: 154)
          }
        } header: {
          Text(year == nil ? "Monate aller Jahre" : "Jahresverlauf")
        }
        if let rideStore, let year, yearly.count > 0 {
          Section {
            NavigationLink {
              RideAtlasView(ids: yearly.rides.map(\.id), store: rideStore, year: year)
            } label: {
              Label("Jahresrückblick & Karte", systemImage: "map")
            }.accessibilityIdentifier("rides.recap")
          } footer: {
            Text(
              "Ganzes Jahr mit aktueller Fahrzeugauswahl. Der Rückblick zählt nur Strecken außerhalb der Privatzonen."
            )
          }
        } else if !example && year == nil {
          Text("Wähle ein Jahr für den teilbaren Rückblick mit Regionskarte.")
            .font(.footnote).foregroundStyle(.secondary)
        }
        if let longest = selected.longest {
          Section("Rekorde der Auswahl") {
            LabeledContent("Längste Fahrt", value: GPXModel.distance(longest.data.meters))
            Text(longest.name).foregroundStyle(.secondary)
            if let climb = selected.climb, let meters = climb.data.ascent {
              LabeledContent("Größter Höhengewinn", value: "\(Int(meters.rounded())) m")
              Text(climb.name).foregroundStyle(.secondary)
            }
          }
        }
        if report.rides.count > 1 { compare(report.rides) }
      } else {
        ContentUnavailableView(
          "Noch keine auswertbaren Fahrten", systemImage: "chart.bar.xaxis",
          description: Text("Die Übersicht benötigt Einzelstrecken mit fortlaufenden Zeitangaben."))
      }
      if !example && report.rides.isEmpty {
        NavigationLink {
          RideStatisticsView(entries: RideStatistics.samples, example: true)
        } label: {
          Label("Mit Beispieldaten ausprobieren", systemImage: "chart.bar")
        }.accessibilityIdentifier("rides.statistics.example")
      }
      Section("Zählweise") {
        Text(
          "Aufnahmen und Importe mit Zeitstempeln zählen im Startmonat nach aktueller Zeitzone. Streckenlücken zählen nicht. Auch eine geplante Tour mit Zeitstempeln kann enthalten sein."
        )
        Text(
          "Ausgelassen · \(report.skipped) verbundene, unlesbare oder unvollständig datierte Fahrten und \(report.duplicates) Kopien."
        )
      }.font(.footnote)
    }
    .navigationTitle("Fahrtstatistik")
    .navigationBarTitleDisplayMode(.inline)
    .onChange(of: year) { if year == nil { month = nil } }
  }

  private func compare(_ rides: [RideStatistics.Ride]) -> some View {
    Section("Zwei Fahrten aus allen Jahren vergleichen") {
      ridePicker("Fahrt A", selection: $first, rides: rides, excluding: second)
      ridePicker("Fahrt B", selection: $second, rides: rides, excluding: first)
      if let a = rides.first(where: { $0.id == first }),
        let b = rides.first(where: { $0.id == second })
      {
        LabeledContent("Strecke A", value: GPXModel.distance(a.data.meters))
        LabeledContent("Strecke B", value: GPXModel.distance(b.data.meters))
        LabeledContent("Zeit A", value: duration(a.data.seconds))
        LabeledContent("Zeit B", value: duration(b.data.seconds))
      }
    }
  }

  private func ridePicker(
    _ label: String, selection: Binding<UUID?>, rides: [RideStatistics.Ride], excluding: UUID?
  ) -> some View {
    Picker(label, selection: selection) {
      Text("Wählen").tag(UUID?.none)
      ForEach(rides.filter { $0.id != excluding }) { ride in
        Text("\(ride.data.date.formatted(date: .numeric, time: .shortened)) · \(ride.name)").tag(
          Optional(ride.id))
      }
    }.pickerStyle(.navigationLink)
  }
}
