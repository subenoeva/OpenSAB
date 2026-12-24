import Foundation
import Observation

@MainActor @Observable final class WeatherModel {
  static let shared = WeatherModel()
  private let client: WeatherClient
  private let cacheURL: URL
  private var operation: UUID?
  private(set) var snapshot: WeatherSnapshot?
  private(set) var matches: [WeatherPlace] = []
  private(set) var error: String?

  init(
    client: WeatherClient = WeatherClient(),
    cacheURL: URL = AppData.cache.appending(path: "OpenSAB-Weather-v1.json")
  ) {
    self.client = client
    self.cacheURL = cacheURL
    if let data = try? Data(contentsOf: cacheURL),
      let cached = try? JSONDecoder().decode(WeatherSnapshot.self, from: data), cached.isValid
    {
      snapshot = cached
    }
  }

  var isBusy: Bool { operation != nil }
  var isStale: Bool { snapshot?.isStale(at: .now) ?? false }
  var placeName: String? { snapshot?.place.name }
  var symbols: [String] { snapshot?.readings.map { $0.condition.symbol } ?? [] }
  var samples: [CockpitSample] {
    guard let snapshot else { return [] }
    let old = isStale
    return snapshot.readings.map { reading in
      let time = snapshot.time(reading.date)
      let weather = reading.condition.name
      let warning = old ? "Veraltete Daten. " : ""
      return CockpitSample(
        title: "\(reading.degrees) °C\(old ? " · Alt" : "")",
        detail: "\(time) · \(weather)",
        speech:
          "\(warning)\(snapshot.place.name), \(time) Uhr. \(weather) bei \(reading.degrees) Grad."
      )
    }
  }

  func search(_ input: String) async {
    matches = []
    guard let places = await perform({ try await client.search(input) }) else { return }
    matches = places
  }

  func load(_ place: WeatherPlace) async {
    guard let result = await perform({ try await client.forecast(for: place) }) else { return }
    snapshot = result
    matches = []
    do {
      let data = try JSONEncoder().encode(result)
      try data.write(to: cacheURL, options: .atomic)
    } catch {
      self.error = "Das neue Wetter ist nur bis zum Schließen der App verfügbar."
    }
  }

  func cancel() {
    operation = nil
    matches = []
    error = nil
  }

  func delete() {
    cancel()
    do {
      try FileManager.default.removeItem(at: cacheURL)
    } catch CocoaError.fileNoSuchFile {
      // iOS may have evicted the file from Caches.
    } catch {
      self.error = "Der Wetterspeicher ließ sich nicht löschen. Bitte erneut versuchen."
      return
    }
    snapshot = nil
  }

  // A late response cannot restore a deleted location or replace a newer selection.
  private func perform<Value: Sendable>(_ request: () async throws -> Value) async -> Value? {
    guard !Task.isCancelled else { return nil }
    let id = UUID()
    operation = id
    error = nil
    defer { if operation == id { operation = nil } }
    do {
      let result = try await request()
      guard operation == id, !Task.isCancelled else { return nil }
      return result
    } catch {
      guard operation == id, !Task.isCancelled else { return nil }
      switch (error as? URLError)?.code {
      case .cancelled: break
      case .notConnectedToInternet, .networkConnectionLost, .dataNotAllowed:
        self.error = "Keine Internetverbindung. Bitte prüfe WLAN oder mobile Daten."
      case .timedOut: self.error = "Open-Meteo antwortet zu langsam. Bitte erneut versuchen."
      default:
        self.error =
          (error as? WeatherError)?.errorDescription ?? WeatherError.unavailable.errorDescription
      }
      return nil
    }
  }
}
