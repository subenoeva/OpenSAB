import Foundation
import Testing

@testable import OpenSAB

@MainActor
struct WeatherTests {
  private let cache = URL.temporaryDirectory.appending(path: UUID().uuidString)
  private let berlin = WeatherPlace(
    id: 2_950_159, name: "Berlin", admin1: "Land Berlin", country: "Deutschland",
    timezone: "Europe/Berlin", latitude: 52.52437, longitude: 13.41053)

  private static let forecast = """
    {
      "current":{"time":1704068100,"temperature_2m":-1.6,"weather_code":0,"is_day":0},
      "hourly":{"time":[1704067200,1704078000,1704088800,1704099600],
                "temperature_2m":[-2.0,-0.5,2.1,3.8],
                "weather_code":[0,66,2,99],"is_day":[0,0,1,1]}
    }
    """

  @Test func explicitSearchThenLoad() async throws {
    let places = """
      {"results":[{"id":2950159,"name":"Berlin","latitude":52.52437,"longitude":13.41053,
                     "timezone":"Europe/Berlin","country":"Deutschland","admin1":"Land Berlin"},
                   {"id":2,"name":"Berlin","latitude":-91,"longitude":1},
                   {"id":2950159,"name":"Berlin","latitude":52,"longitude":13}]}
      """
    let data = Data(Self.forecast.utf8)
    let client = WeatherClient { url in
      #expect(url.scheme == "https")
      let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
      if url.host() == "geocoding-api.open-meteo.com" {
        #expect(url.path() == "/v1/search")
        #expect(items.contains(URLQueryItem(name: "name", value: "Bär & Ort?")))
        #expect(items.contains(URLQueryItem(name: "language", value: "de")))
        #expect(items.count == 4)
        return (Data(places.utf8), 200)
      }
      #expect(url.host() == "api.open-meteo.com")
      #expect(url.path() == "/v1/forecast")
      #expect(items.contains(URLQueryItem(name: "latitude", value: "52.52")))
      #expect(items.contains(URLQueryItem(name: "longitude", value: "13.41")))
      #expect(!items.contains(where: { $0.name == "name" }))
      #expect(items.contains(URLQueryItem(name: "timeformat", value: "unixtime")))
      return (data, 200)
    }
    let model = WeatherModel(client: client, cacheURL: cache)
    defer { model.delete() }
    #expect(model.samples.isEmpty)
    await model.search("  Bär & Ort?  ")
    #expect(model.matches.count == 1)
    #expect(model.placeName == nil)
    #expect(!FileManager.default.fileExists(atPath: cache.path()))
    let place = try #require(model.matches.first)
    await model.load(place)
    #expect(model.placeName == "Berlin")
    #expect(model.matches.isEmpty)
    #expect(model.error == nil)
    #expect(
      model.symbols == ["moon.stars.fill", "cloud.sleet.fill", "cloud.sun.fill", "cloud.hail.fill"])
    #expect(
      model.samples.map(\.detail) == [
        "01:15 · Klar", "04:00 · Gefrierender Regen", "07:00 · Teils bewölkt",
        "10:00 · Gewitter mit Hagel",
      ])
    #expect(model.samples.first?.title.hasPrefix("-2 °C") == true)
    #expect(model.samples.first?.speech.contains("Berlin") == true)
  }

  @Test func offlineRestoreRefreshFailureAndDeletion() async throws {
    let data = Data(Self.forecast.utf8)
    let model = WeatherModel(client: WeatherClient { _ in (data, 200) }, cacheURL: cache)
    defer { model.delete() }
    await model.load(berlin)
    let snapshot = try #require(model.snapshot)
    let date = try #require(snapshot.readings.first?.date)
    #expect(!snapshot.isStale(at: date.addingTimeInterval(7199)))
    #expect(snapshot.isStale(at: date.addingTimeInterval(7200)))
    let offline = WeatherClient { _ in throw URLError(.notConnectedToInternet) }
    let restored = WeatherModel(client: offline, cacheURL: cache)
    #expect(restored.samples == model.samples)
    #expect(restored.error == nil)
    await restored.load(berlin)
    #expect(restored.error?.contains("Keine Internetverbindung") == true)
    #expect(restored.samples == model.samples)
    #expect(!restored.isBusy)
    restored.delete()
    #expect(restored.samples.isEmpty && restored.placeName == nil)
    #expect(restored.error == nil)
    #expect(!FileManager.default.fileExists(atPath: cache.path()))
    #expect(WeatherModel(client: offline, cacheURL: cache).snapshot == nil)
  }

  @Test func ignoresCorruptCacheAndInvalidForecast() async throws {
    try Data("broken".utf8).write(to: cache)
    defer { try? FileManager.default.removeItem(at: cache) }
    for body in [
      Self.forecast.replacingOccurrences(of: "0,66,2,99", with: "0"),
      Self.forecast.replacingOccurrences(of: "-1.6", with: "1e90"),
      Self.forecast.replacingOccurrences(of: "-1.6", with: "null"),
    ] {
      let model = WeatherModel(
        client: WeatherClient { _ in (Data(body.utf8), 200) }, cacheURL: cache)
      #expect(model.snapshot == nil)
      await model.load(berlin)
      #expect(model.error?.contains("unvollständig") == true)
      #expect(model.samples.isEmpty)
    }
  }

  @Test func skipsMissingHourWithoutShiftingLaterForecasts() async throws {
    let body = Self.forecast.replacingOccurrences(of: "-0.5", with: "null")
    let client = WeatherClient { _ in (Data(body.utf8), 200) }
    let result = try await client.forecast(for: berlin)
    #expect(result.readings.map(\.code) == [0, 2, 99])
  }

  @Test func validatesSearchAndHandlesServiceErrors() async {
    let limited = WeatherModel(client: WeatherClient { _ in (Data(), 429) }, cacheURL: cache)
    await limited.search(" x ")
    #expect(limited.error?.contains("2 bis 100") == true)
    await limited.search("Berlin")
    #expect(limited.error?.contains("Zu viele Anfragen") == true)
    let noResults = WeatherModel(
      client: WeatherClient { _ in (Data("{}".utf8), 200) }, cacheURL: cache)
    await noResults.search("Unbekannt")
    #expect(noResults.error?.contains("Kein Treffer") == true)
    #expect(noResults.matches.isEmpty)
  }

  @Test func deletionWinsOverLateForecast() async {
    let (started, notify) = AsyncStream<Void>.makeStream()
    let (resume, gate) = AsyncStream<Void>.makeStream()
    let data = Data(Self.forecast.utf8)
    let client = WeatherClient { _ in
      notify.finish()
      for await _ in resume {}
      return (data, 200)
    }
    let model = WeatherModel(client: client, cacheURL: cache)
    defer { model.delete() }
    let request = Task { await model.load(berlin) }
    for await _ in started {}
    #expect(model.isBusy)
    model.delete()
    gate.finish()
    await request.value
    #expect(!model.isBusy && model.samples.isEmpty)
    #expect(!FileManager.default.fileExists(atPath: cache.path()))
  }
}
