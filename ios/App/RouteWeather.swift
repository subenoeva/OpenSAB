import Foundation
import Observation

/// One short-lived query per explicit request. Retain relative distances and forecasts
/// during the active tour only, never raw locations in a persistent weather cache.
@MainActor @Observable final class RouteWeather {
  struct Sample: Identifiable {
    let meters: Double
    let forecast: TourForecast
    let fetched: Date
    var id: Double { meters }
  }

  struct Preview: Identifiable {
    let sample: Sample
    let ahead: Double
    let eta: Date
    let ageMinutes: Int
    var id: Double { sample.id }

    var rainy: Bool {
      sample.forecast.precipitation >= 60
        || [51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99].contains(
          sample.forecast.reading.code)
    }
  }

  private let client: WeatherClient
  private(set) var samples: [Sample] = []
  private(set) var requested: Date?
  private(set) var notice: String?
  private(set) var automatic = false
  private(set) var busy = false
  private var generation = UUID()
  @ObservationIgnored private var task: Task<Void, Never>?

  init(client: WeatherClient = WeatherClient()) {
    self.client = client
  }

  static func arrival(_ meters: Double, from match: TrackMatch, schedule: TourSchedule?, now: Date)
    -> Date
  {
    // When no schedule exists, match TourPlan's default 60 km/h, with no dwell time.
    let seconds =
      schedule?.seconds(from: match.meters, to: meters) ?? max(0, meters - match.meters) * 0.06
    return now.addingTimeInterval(seconds)
  }

  /// Sample only the current continuous segment. The first point *after* a gap can
  /// share its mileage with the segment endpoint, so select that endpoint directly.
  static func points(
    route: GPXRoute, from match: TrackMatch, schedule: TourSchedule?, now: Date
  ) -> [TourPlan.Stop] {
    guard route.legs.indices.contains(match.index) else { return [] }
    let next = route.legs[(match.index + 1)...].firstIndex(where: { $0.startsSegment })
    let last = route.legs[(next ?? route.legs.count) - 1]
    let remaining = last.end - match.meters
    guard remaining > 12 else { return [] }
    let first = min(match.meters + 15_000, match.meters + remaining / 3)
    let stop = schedule?.estimate(at: match).next?.meters
    let middle = match.meters + remaining * 2 / 3
    let targets = [first, stop ?? middle, last.end].sorted()
    var result: [TourPlan.Stop] = []
    for meters in targets {
      if meters != last.end && last.end - meters < 500 { continue }
      if let previous = result.last, meters - previous.meters < 500 { continue }
      let point = meters == last.end ? last.to : TourMapGeometry.point(on: route, at: meters)
      result.append(
        .init(
          id: "Punkt", eta: arrival(meters, from: match, schedule: schedule, now: now),
          point: GPXPoint(lat: point.lat, lon: point.lon), meters: meters))
    }
    return result
  }

  func preview(from match: TrackMatch, schedule: TourSchedule?, now: Date) -> [Preview] {
    samples.compactMap { sample in
      let age = now.timeIntervalSince(sample.fetched)
      let ahead = sample.meters - match.meters
      let arrival = Self.arrival(sample.meters, from: match, schedule: schedule, now: now)
      guard ahead > 0, (0..<7200).contains(age),
        abs(sample.forecast.reading.date.timeIntervalSince(arrival)) <= 1800
      else { return nil }
      return Preview(sample: sample, ahead: ahead, eta: arrival, ageMinutes: Int(age / 60))
    }
  }

  func setAutomatic(_ enabled: Bool) {
    // An automatic refresh always requires a manual first request.
    automatic = enabled && requested != nil
    if !enabled { cancel() }
  }

  func due(at now: Date) -> Bool {
    guard automatic, !busy, let requested else { return false }
    return now.timeIntervalSince(requested) >= 1800
  }

  func cancel() {
    automatic = false
    generation = UUID()
    task?.cancel()
    task = nil
    busy = false
  }

  func clear() {
    cancel()
    samples = []
    requested = nil
    notice = nil
  }

  func refresh(_ points: [TourPlan.Stop], now: Date) {
    guard !busy, (1...3).contains(points.count) else { return }
    let id = UUID()
    generation = id
    requested = now
    busy = true
    notice = nil
    task = Task { [weak self, client] in
      var values: [Sample] = []
      var limited = false
      for point in points {
        guard !Task.isCancelled else { return }
        do {
          let result = try await client.tourForecast(at: point)
          values.append(Sample(meters: point.meters, forecast: result, fetched: now))
        } catch WeatherError.rateLimited {
          limited = true
          break
        } catch {
          if error is URLError { break }
        }
      }
      guard !Task.isCancelled, let self, self.generation == id else { return }
      self.busy = false
      self.task = nil
      if !values.isEmpty { self.samples = values }
      if limited {
        self.automatic = false
        self.notice = "Abfragelimit erreicht. Automatik beendet."
      } else if values.isEmpty {
        self.notice =
          "Abruf fehlgeschlagen. Bisherige Daten bleiben nur für passende Ankunftszeiten sichtbar."
      } else if values.count < points.count {
        self.notice = "Für einige Streckenpunkte fehlen Wetterdaten."
      }
    }
  }
}

extension GPXGuidance {
  var weatherMatch: TrackMatch? {
    guard !paused, position != nil, let state, state.phase == .onTrack else { return nil }
    return state.match
  }

  func weatherPreview(at date: Date) -> [RouteWeather.Preview] {
    guard let weatherMatch else { return [] }
    return routeWeather.preview(from: weatherMatch, schedule: schedule, now: date)
  }
}
