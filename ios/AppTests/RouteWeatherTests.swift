import Foundation
import Testing

@testable import OpenSAB

@MainActor struct RouteWeatherTests {
  private let start = Date(timeIntervalSince1970: 3600)
  private nonisolated static let good = Data(
    #"{"hourly":{"time":[3600],"temperature_2m":[16.4],"is_day":[1],"weather_code":[61],"precipitation_probability":[70],"wind_speed_10m":[12.8]}}"#
      .utf8
  )

  private actor Loader {
    var urls: [URL] = []
    var status = 200
    func set(_ value: Int) { status = value }
    func load(_ url: URL) async throws -> (Data, Int) {
      urls.append(url)
      return (RouteWeatherTests.good, status)
    }
  }

  private func finish(_ forecast: RouteWeather) async throws {
    for _ in 0..<200 {
      if !forecast.busy { return }
      try await Task.sleep(for: .milliseconds(5))
    }
    try #require(!forecast.busy)
  }

  @Test func explicitAndPrivateRequestCachesOnlyMatchingTimes() async throws {
    let store = Loader()
    let date = start
    let model = GPXGuidance(
      route: .example, now: { date }, weatherClient: WeatherClient { try await store.load($0) })
    model.demo()
    model.begin(try #require(model.choices.first))
    model.requestWeather()
    #expect(model.routeWeather.requested == nil)
    model.setForeground(true)
    #expect(await store.urls.isEmpty)
    model.requestWeather()
    try await finish(model.routeWeather)
    let rows = model.weatherPreview(at: date)
    try #require(!rows.isEmpty)
    let urls = await store.urls
    #expect((1...3).contains(urls.count))
    for url in urls {
      let parameters = try #require(
        URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
      let latitude = try #require(parameters.first { $0.name == "latitude" }?.value)
      #expect(latitude.split(separator: ".").last?.count == 2)
      #expect(!url.absoluteString.contains("Hafenrunde"))
      #expect(url.absoluteString.contains("wind_speed_10m"))
      #expect(url.absoluteString.contains("wind_speed_unit=kmh"))
    }
    #expect(rows.first?.rainy == true)
    #expect(rows.first?.sample.forecast.wind == 13)
    #expect(rows.first?.sample.forecast.reading.degrees == 16)
    #expect(rows.allSatisfy { $0.ahead > 0 })
    await store.set(503)
    model.requestWeather()
    try await finish(model.routeWeather)
    #expect(model.routeWeather.notice != nil)
    #expect(model.weatherPreview(at: date.addingTimeInterval(60)).first?.ageMinutes == 1)
    #expect(model.weatherPreview(at: date.addingTimeInterval(1801)).isEmpty)
    #expect(model.weatherPreview(at: date.addingTimeInterval(-15)).isEmpty)
    model.detour()
    #expect(model.routeWeather.samples.isEmpty && model.routeWeather.requested == nil)
  }

  @Test func samplesNeverJumpAcrossTrackGap() throws {
    let edge = GPXPoint(lat: 0, lon: 0.02)
    let route = try GPXRoute(
      .init(
        name: "Probe",
        segments: [
          [GPXPoint(lat: 0, lon: 0), edge],
          [GPXPoint(lat: 5, lon: 10), GPXPoint(lat: 5, lon: 12)],
        ]))
    let point = TrackMatcher(route: route).match(at: 120)
    let samples = RouteWeather.points(route: route, from: point, schedule: nil, now: start)
    #expect(samples.last?.point == edge)
    #expect(samples.allSatisfy { $0.point.lat == 0 && $0.meters > point.meters })
  }

  @Test func timeIncludesOnlyStopsBetweenPositionAndForecast() throws {
    let route = try GPXRoute(
      .init(
        name: "Test",
        segments: [
          [GPXPoint(lat: 0, lon: 0), GPXPoint(lat: 0, lon: 0.08)]
        ]))
    let plan = TourPlan(
      departure: start, speed: 60, pauses: 0,
      breaks: [
        .init(name: "Vorbei", meters: 120, minutes: 45),
        .init(name: "Nächster", meters: 2_500, minutes: 10),
      ])
    let schedule = TourSchedule(plan: plan, original: route, route: route, reversed: false)
    let position = TrackMatcher(route: route).match(at: 500)
    let atStop = RouteWeather.arrival(2_500, from: position, schedule: schedule, now: start)
    let later = RouteWeather.arrival(3_500, from: position, schedule: schedule, now: start)
    #expect(abs(atStop.timeIntervalSince(start) - 120) < 0.01)
    #expect(abs(later.timeIntervalSince(start) - 780) < 0.01)
    let stops = RouteWeather.points(route: route, from: position, schedule: schedule, now: start)
    #expect(stops.contains { $0.meters == 2_500 })
    #expect(!stops.contains { $0.meters == 120 })
  }

  @Test func cadenceRateLimitAndCancellation() async throws {
    let loader = Loader()
    let model = RouteWeather(client: WeatherClient { try await loader.load($0) })
    let stop = TourPlan.Stop(
      id: "Test", eta: start, point: GPXPoint(lat: 0, lon: 0.01), meters: 400)
    model.setAutomatic(true)
    #expect(!model.automatic)
    model.refresh([stop], now: start)
    try await finish(model)
    model.setAutomatic(true)
    #expect(!model.due(at: start.addingTimeInterval(1799)))
    #expect(model.due(at: start.addingTimeInterval(1800)))
    await loader.set(429)
    model.refresh([stop, stop], now: start)
    try await finish(model)
    #expect(!model.automatic)
    #expect(await loader.urls.count == 2)
    model.refresh([stop], now: start)
    model.clear()
    await Task.yield()
    #expect(model.samples.isEmpty && !model.busy && model.notice == nil)
  }

  @Test func missingAndInvalidWindFields() async throws {
    let stop = TourPlan.Stop(id: "Test", eta: start, point: GPXPoint(lat: 0, lon: 0.01))
    let text = String(decoding: Self.good, as: UTF8.self)
    for value in ["-3", "501", "1, 2"] {
      let data = Data(text.replacingOccurrences(of: "12.8", with: value).utf8)
      let client = WeatherClient { _ in (data, 200) }
      await #expect(throws: WeatherError.self) { try await client.tourForecast(at: stop) }
    }
    let data = Data(text.replacingOccurrences(of: "12.8", with: "null").utf8)
    let result = try await WeatherClient { _ in (data, 200) }.tourForecast(at: stop)
    #expect(result.wind == nil)
  }
}
