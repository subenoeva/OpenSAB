import Foundation

struct WeatherPlace: Codable, Identifiable, Sendable {
  let id: Int
  let name: String
  let admin1: String?
  let country: String?
  let timezone: String?
  let latitude: Double
  let longitude: Double

  var region: String {
    [admin1, country].compactMap { $0 }.joined(separator: ", ")
  }

  var isValid: Bool {
    !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
      && (-90...90).contains(latitude) && (-180...180).contains(longitude)
  }

  var localTimeZone: TimeZone {
    timezone.flatMap { TimeZone(identifier: $0) } ?? .gmt
  }
}

struct WeatherReading: Codable, Identifiable, Sendable {
  let date: Date
  let temperature: Double
  let code: Int
  let daylight: Bool

  var id: Date { date }
  var isValid: Bool {
    (-100...70).contains(temperature) && (0...4_102_444_800).contains(date.timeIntervalSince1970)
  }

  var degrees: Int { Int(temperature.rounded()) }

  var condition: (name: String, symbol: String) {
    switch code {
    case 0: daylight ? ("Sonnig", "sun.max.fill") : ("Klar", "moon.stars.fill")
    case 1: daylight ? ("Meist sonnig", "sun.max.fill") : ("Meist klar", "moon.fill")
    case 2: ("Teils bewölkt", daylight ? "cloud.sun.fill" : "cloud.moon.fill")
    case 3: ("Bedeckt", "cloud.fill")
    case 45: ("Nebel", "cloud.fog.fill")
    case 48: ("Reifnebel", "cloud.fog.fill")
    case 51, 53, 55: ("Nieselregen", "cloud.drizzle.fill")
    case 56, 57: ("Gefrierender Nieselregen", "cloud.sleet.fill")
    case 61, 63, 65: ("Regen", "cloud.rain.fill")
    case 66, 67: ("Gefrierender Regen", "cloud.sleet.fill")
    case 71, 73, 75, 77: ("Schnee", "cloud.snow.fill")
    case 80, 81, 82: ("Regenschauer", "cloud.heavyrain.fill")
    case 85, 86: ("Schneeschauer", "cloud.snow.fill")
    case 95: ("Gewitter", "cloud.bolt.rain.fill")
    case 96, 99: ("Gewitter mit Hagel", "cloud.hail.fill")
    default: ("Wetterlage unbekannt", "questionmark.circle")
    }
  }
}

struct WeatherSnapshot: Codable, Sendable {
  let place: WeatherPlace
  let readings: [WeatherReading]

  var isValid: Bool {
    place.isValid && (1...4).contains(readings.count) && readings.allSatisfy(\.isValid)
      && zip(readings, readings.dropFirst()).allSatisfy { $0.date < $1.date }
  }

  func isStale(at now: Date) -> Bool {
    guard let first = readings.first else { return true }
    return !(-900..<7200).contains(now.timeIntervalSince(first.date))
  }

  func time(_ date: Date, includingDate: Bool = false) -> String {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "de_DE")
    formatter.timeZone = place.localTimeZone
    formatter.dateFormat = includingDate ? "dd.MM.yyyy, HH:mm" : "HH:mm"
    return formatter.string(from: date)
  }
}

enum WeatherError: LocalizedError {
  case invalidQuery, missingPlace, invalidResponse, rateLimited, unavailable

  var errorDescription: String? {
    switch self {
    case .invalidQuery: "Bitte gib einen Ort oder eine PLZ mit 2 bis 100 Zeichen ein."
    case .missingPlace: "Kein Treffer. Versuche einen anderen Ortsnamen oder eine PLZ."
    case .invalidResponse: "Die Wetterdaten sind unvollständig. Bitte später erneut versuchen."
    case .rateLimited: "Zu viele Anfragen an Open-Meteo. Bitte warte einige Minuten."
    case .unavailable: "Open-Meteo ist gerade nicht erreichbar. Bitte später erneut versuchen."
    }
  }
}

struct WeatherClient: Sendable {
  var fetch: @Sendable (URL) async throws -> (Data, Int) = { url in
    let configuration = URLSessionConfiguration.ephemeral
    configuration.timeoutIntervalForResource = 15
    configuration.urlCache = nil
    configuration.httpCookieStorage = nil
    configuration.urlCredentialStorage = nil
    let session = URLSession(configuration: configuration)
    defer { session.finishTasksAndInvalidate() }
    let (data, response) = try await session.data(from: url)
    return (data, (response as? HTTPURLResponse)?.statusCode ?? 0)
  }

  func search(_ input: String) async throws -> [WeatherPlace] {
    struct Response: Decodable { let results: [WeatherPlace]? }
    let query = input.trimmingCharacters(in: .whitespacesAndNewlines)
    guard (2...100).contains(query.count) else { throw WeatherError.invalidQuery }
    let result: Response = try await request(
      host: "geocoding-api.open-meteo.com", path: "/v1/search",
      params: ["name": query, "count": "6", "language": "de", "format": "json"])
    var ids = Set<Int>()
    let places = (result.results ?? []).filter { $0.isValid && ids.insert($0.id).inserted }
    guard !places.isEmpty else { throw WeatherError.missingPlace }
    return places
  }

  func forecast(for place: WeatherPlace) async throws -> WeatherSnapshot {
    guard place.isValid else { throw WeatherError.invalidResponse }
    let fields = "temperature_2m,weather_code,is_day"
    let forecast: Forecast = try await request(
      host: "api.open-meteo.com", path: "/v1/forecast",
      params: [
        "latitude": String(format: "%.2f", place.latitude),
        "longitude": String(format: "%.2f", place.longitude),
        "current": fields, "hourly": fields, "forecast_hours": "12",
        "temperature_unit": "celsius", "timeformat": "unixtime",
      ])
    let result = WeatherSnapshot(place: place, readings: forecast.readings)
    guard result.isValid else { throw WeatherError.invalidResponse }
    return result
  }

  func request<Response: Decodable>(
    host: String, path: String, params: [String: String]
  ) async throws -> Response {
    var components = URLComponents()
    components.scheme = "https"
    components.host = host
    components.path = path
    components.queryItems = params.map { URLQueryItem(name: $0.key, value: $0.value) }
    guard let url = components.url else { throw WeatherError.invalidQuery }
    let (data, status) = try await fetch(url)
    guard status != 429 else { throw WeatherError.rateLimited }
    guard status == 200 else { throw WeatherError.unavailable }
    guard let result = try? JSONDecoder().decode(Response.self, from: data) else {
      throw WeatherError.invalidResponse
    }
    return result
  }

  private struct Forecast: Decodable {
    struct Current: Decodable {
      enum CodingKeys: String, CodingKey {
        case time
        case temperature = "temperature_2m"
        case code = "weather_code"
        case daylight = "is_day"
      }
      let time: Double
      let temperature: Double
      let code: Int
      let daylight: Int
    }
    struct Hourly: Decodable {
      enum CodingKeys: String, CodingKey {
        case time
        case temperature = "temperature_2m"
        case code = "weather_code"
        case daylight = "is_day"
      }
      let time: [Double]
      let temperature: [Double?]
      let code: [Int?]
      let daylight: [Int?]
    }
    let current: Current
    let hourly: Hourly

    var readings: [WeatherReading] {
      guard hourly.time.count == hourly.temperature.count,
        hourly.time.count == hourly.code.count,
        hourly.time.count == hourly.daylight.count,
        (0...1).contains(current.daylight)
      else { return [] }
      let first = WeatherReading(
        date: Date(timeIntervalSince1970: current.time), temperature: current.temperature,
        code: current.code, daylight: current.daylight == 1)
      // Open-Meteo returns current conditions every 15 minutes, forecasts on the hour.
      // Compare absolute timestamps across time zones, midnight and DST changes.
      let base = (current.time / 3600).rounded() * 3600
      return [first]
        + [3, 6, 9].compactMap { offset in
          let target = base + Double(offset) * 3600
          guard let i = hourly.time.firstIndex(of: target),
            let temperature = hourly.temperature[i], let code = hourly.code[i],
            let day = hourly.daylight[i], (0...1).contains(day)
          else { return nil }
          return WeatherReading(
            date: Date(timeIntervalSince1970: target), temperature: temperature,
            code: code, daylight: day == 1)
        }
    }
  }
}
