import Foundation
import Testing

@testable import OpenSAB

@MainActor struct TourPlanTests {
  @Test func threeStopsFollowDirectionAndIncludeBreaks() throws {
    let route = GPXRoute.example
    var plan = TourPlan()
    let stops = plan.stops(on: route)
    #expect(stops.count == 3)
    #expect(stops[0].point == route.legs.first?.from)
    #expect(stops[2].point == route.legs.last?.to)
    let travel = route.length * 3.6 / 60
    #expect(abs(stops[2].eta.timeIntervalSince(plan.departure) - travel) < 0.001)
    plan.pauses = 45
    plan.reversed = true
    let back = plan.stops(on: route)
    #expect(back.map(\.point) == Array(stops.reversed().map(\.point)))
    #expect(back[1].eta.timeIntervalSince(stops[1].eta) == 1350)
    #expect(back[2].eta.timeIntervalSince(stops[2].eta) == 2700)
  }

  @Test func maintenanceUsesDistanceAndCalendarWithoutCreditingRide() {
    let bike = MaintenanceBike(
      id: UUID(), name: "CB", kilometers: 800,
      tasks: [
        .init(kind: .chain, dueKM: 802), .init(kind: .tires, dueKM: 900),
        .init(kind: .oil, dueDay: MaintenanceDay(.now.addingTimeInterval(-86400))),
      ])
    let due = TourPlan().due(for: bike, on: .example)
    #expect(due == [MaintenanceTask.Kind.chain.title, MaintenanceTask.Kind.oil.title])
    #expect(bike.kilometers == 800)
  }

  @Test func forecastRoundsAndChecksTimeAndData() async throws {
    let stop = TourPlan.Stop(
      id: "Mitte", eta: Date(timeIntervalSince1970: 3601),
      point: GPXPoint(lat: 53.5440, lon: 9.9820))
    let client = WeatherClient { url in
      #expect(url.host == "api.open-meteo.com")
      #expect(
        url.absoluteString.contains("latitude=53.54&")
          || url.absoluteString.hasSuffix("latitude=53.54"))
      #expect(!url.absoluteString.contains("9.982"))
      return (
        Data(
          #"{"hourly":{"time":[0,3600],"temperature_2m":[null,11.8],"weather_code":[0,61],"is_day":[1,1],"precipitation_probability":[3,79]}}"#
            .utf8), 200
      )
    }
    let weather = try await client.tourForecast(at: stop)
    #expect(weather.reading.degrees == 12 && weather.precipitation == 79)
    let far = TourPlan.Stop(id: "Ziel", eta: Date(timeIntervalSince1970: 6600), point: stop.point)
    await #expect(throws: WeatherError.self) { try await client.tourForecast(at: far) }
    let broken = WeatherClient { _ in
      (
        Data(
          #"{"hourly":{"time":[3600],"temperature_2m":[11.8],"weather_code":[61],"is_day":[1],"precipitation_probability":[]}}"#
            .utf8), 200
      )
    }
    await #expect(throws: WeatherError.self) { try await broken.tourForecast(at: stop) }
  }

  @Test func homeRoundTripAndValidation() throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = HomeStore(file: folder.appending(path: "home.json"))
    #expect(try store.load() == nil)
    let destination = HomeDestination(name: "Treffpunkt", latitude: 51, longitude: 10)
    try store.save(destination)
    #expect(try store.load() == destination)
    #expect(throws: HomeStore.Failure.self) {
      try store.save(.init(name: "Ungültig", latitude: 101, longitude: 5))
    }
    #expect(try store.load() == destination)
    try store.delete()
    try store.delete()
    #expect(try store.load() == nil)
  }

  @Test func activityUsesOnlyProgressAndPhase() throws {
    let model = GPXGuidance(route: .example)
    typealias Content = TourAttributes.ContentState
    #expect(Content.snapshot(model) == nil)
    model.demo()
    model.begin(try #require(model.choices.first))
    let state = try #require(Content.snapshot(model))
    #expect(state.example && state.phase == .tracking && state.progress < 0.01)
    #expect(LiveTour.clusterCue(model) == nil)
    model.detour()
    #expect(Content.snapshot(model)?.phase == .rejoin)
    let json = try JSONSerialization.jsonObject(with: JSONEncoder().encode(state))
    let keys = try #require(json as? [String: Any])
    #expect(Set(keys.keys) == ["phase", "distance", "progress", "example"])
    model.stop()
    #expect(Content.snapshot(model) == nil)
  }

  #if OPENSAB_MAP_CHECKS && targetEnvironment(simulator)
    @Test func exampleForecastAtPublicHarbor() async throws {
      let weather = try await WeatherClient().tourForecast(at: TourPlan().stops(on: .example)[0])
      #expect(weather.reading.isValid)
    }
  #endif
}

@MainActor struct TourStopTests {
  @Test func keepsStopsInPlaceAndCalculatesArrivalBeforePausing() throws {
    let route = GPXRoute.example
    let a = TourPlan.Break(name: "See", meters: route.length / 4, minutes: 25)
    let b = TourPlan.Break(name: "See", meters: route.length * 0.8, minutes: 40)
    var plan = TourPlan(pauses: 15, breaks: [b, a])
    let forward = plan.stops(on: route)
    #expect(forward.map(\.title) == ["Start", "See", "See", "Ziel"])
    #expect(Set(forward.map(\.id)).count == 4)
    let total = route.length * 3.6 / 60 + 900
    #expect(abs(forward[1].eta.timeIntervalSince(plan.departure) - total / 4) < 0.001)
    #expect(forward[1].leave.timeIntervalSince(forward[1].eta) == 1500)
    #expect(abs(forward[2].eta.timeIntervalSince(plan.departure) - total * 0.8 - 1500) < 0.001)
    #expect(abs(forward[3].eta.timeIntervalSince(plan.departure) - total - 3900) < 0.001)
    plan.reversed = true
    let back = plan.stops(on: route)
    #expect(back.map(\.point) == Array(forward.map(\.point).reversed()))
    #expect(back[1].id == b.id.uuidString)
    #expect(back[1].meters == route.length - b.meters)
    #expect(abs(back[1].eta.timeIntervalSince(plan.departure) - total * 0.2) < 0.001)
    #expect(back.last?.eta == forward.last?.eta)
  }

  @Test func suggestionsAndEditingKeepValidDistinctHalts() throws {
    let route = GPXRoute.example
    var plan = TourPlan(reversed: true)
    for count in 1...TourPlan.limit {
      let next = try #require(plan.suggestion(on: route))
      #expect(next.name == "Pause")
      plan = plan.replacing(next)
      #expect(plan.isValid(on: route))
      #expect(plan.breaks.count == count)
    }
    #expect(plan.suggestion(on: route) == nil)
    var edit = plan.breaks[0]
    #expect(plan.replacing(edit) == plan)
    edit.name = "Aussicht"
    edit.minutes = 0
    plan = plan.replacing(edit)
    #expect(plan.breaks.count == TourPlan.limit && plan.isValid(on: route))
    #expect(plan.stops(on: route).first(where: { $0.pause?.id == edit.id })?.title == "Aussicht")
    plan.breaks.removeAll()
    #expect(plan.stops(on: route).map(\.title) == ["Start", "Mitte", "Ziel"])
  }

  @Test func invalidStopsAndTooShortTracks() throws {
    let route = GPXRoute.example
    let valid = TourPlan.Break(name: "Pause", meters: 10, minutes: 5)
    let plan = TourPlan(breaks: [valid])
    for meters in [0, -2, 10.1, route.length, .infinity, .nan] {
      #expect(!plan.replacing(.init(name: "Test", meters: meters, minutes: 5)).isValid(on: route))
    }
    #expect(!TourPlan(breaks: [valid, valid]).isValid(on: route))
    for name in [" ", "A\nB", String(repeating: "A", count: 41)] {
      #expect(!plan.replacing(.init(name: name, meters: 20, minutes: 5)).isValid(on: route))
    }
    #expect(!plan.replacing(.init(name: "A", meters: 20, minutes: 241)).isValid(on: route))
    let small = try GPXRoute(
      .init(
        name: "Kurz",
        segments: [
          [
            .init(lat: 0, lon: 0), .init(lat: 0, lon: 0.00001),
          ]
        ]))
    #expect(TourPlan().suggestion(on: small) == nil)
  }

  @Test func gapHasNoImaginaryRoadAndReversalKeepsOriginalSide() throws {
    let b = GPXPoint(lat: 12, lon: 14)
    let route = try GPXRoute(
      .init(
        name: "Lücke",
        segments: [
          [.init(lat: 0, lon: 0), .init(lat: 0, lon: 0.01)],
          [b, .init(lat: 12, lon: 14.01)],
        ]))
    var plan = TourPlan(breaks: [.init(name: "Fähre", meters: route.legs[0].end, minutes: 0)])
    #expect(plan.stops(on: route)[1].point == b)
    plan.reversed = true
    #expect(plan.stops(on: route)[1].point == b)
  }

  @Test func arrivalAfterMidnightUsesFinalStopForMaintenance() throws {
    let tomorrow = try #require(MaintenanceDay().date).addingTimeInterval(24 * 3600 + 2 * 3600)
    let midnight = try #require(MaintenanceDay(tomorrow).date)
    let bike = MaintenanceBike(
      id: UUID(), name: "Tour", kilometers: 0,
      tasks: [.init(kind: .oil, dueDay: MaintenanceDay(midnight))])
    var plan = TourPlan(departure: midnight.addingTimeInterval(-3600))
    #expect(plan.due(for: bike, on: .example).isEmpty)
    plan.breaks = [
      .init(name: "A", meters: 100, minutes: 5), .init(name: "B", meters: 200, minutes: 60),
    ]
    #expect(plan.due(for: bike, on: .example) == ["Öl"])
  }
}
