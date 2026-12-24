import CoreBluetooth
import SABSession
import Testing

@testable import OpenSAB

@MainActor struct HondaServiceOverviewTests {
  private func service(_ id: String, _ fields: [String]) -> CBMutableService {
    let service = CBMutableService(type: CBUUID(string: id), primary: true)
    service.characteristics = fields.map { uuid in
      CBMutableCharacteristic(
        type: CBUUID(string: uuid), properties: [.read], value: nil, permissions: [.readable])
    }
    return service
  }

  @Test func explicitDiagnosticConnectionRequired() {
    let radio = BluetoothController()
    #expect(radio.diagnostic && !radio.overviewAvailable)
    radio.checkOverview()
    #expect(radio.overview == .idle && !radio.busy)
    radio.diagnostic = false
    radio.chooseEngine(.kmp)
    radio.checkOverview()
    #expect(radio.overview == .idle && !radio.overviewAvailable && radio.engine == .kmp)
  }

  @Test func discoveryUsesIdentityAndChecksServiceOwnership() throws {
    let vehicle = service(
      Service.vehicle.rawValue,
      [
        Channel.series.rawValue, Channel.security.rawValue, "D001",
      ])
    let extra = service("DF01", [Channel.series.rawValue])
    let another = service("DF01", ["D002"])
    var requests: [CBService] = []
    var results: [Result<HondaServiceOverview, LinkFailure>] = []
    let probe = HondaServiceProbe(
      requestFields: { requests.append($0) }, completion: { results.append($0) })
    probe.services([vehicle, extra, another], error: nil)
    #expect(requests.count == 1 && requests.first === vehicle)
    probe.fields(for: vehicle, error: nil)
    #expect(requests.count == 2 && requests.last === extra)
    probe.fields(for: another, error: nil)
    probe.services([], error: nil)
    #expect(requests.count == 2 && results.isEmpty)
    probe.fields(for: extra, error: nil)
    #expect(requests.count == 3 && requests.last === another)
    probe.fields(for: another, error: nil)
    probe.fields(for: another, error: nil)
    #expect(results.count == 1)
    let report = try #require(results.first).get()
    #expect(report.entries.count == 3)
    #expect(report.additional == 2)
    #expect(report.extraFields == 2)
    #expect(report.failed == 0)
    #expect(report.entries.first?.fields?.first?.channel(in: .vehicle) == .series)
    #expect(report.entries.first?.fields?.first?.capabilities == "Lesen")
    #expect(report.entries.last?.fields?.first?.uuid == "D002")
  }

  @Test func partialResultsNeverReuseCachedCharacteristicsOnError() throws {
    let cached = service("DF01", ["D001"])
    let other = service("DF02", ["D002"])
    var value: Result<HondaServiceOverview, LinkFailure>?
    let probe = HondaServiceProbe(requestFields: { _ in }, completion: { value = $0 })
    probe.services([cached, other], error: nil)
    probe.fields(for: cached, error: LinkFailure.gatt)
    probe.fields(for: other, error: nil)
    let report = try #require(value).get()
    #expect(report.failed == 1)
    #expect(report.entries.first?.fields == nil)
    #expect(report.entries.last?.fields?.first?.uuid == "D002")
  }

  @Test func failureStopsDiscovery() {
    var count = 0
    var failures: [LinkFailure] = []
    for value: [CBService]? in [nil, [], [service("DF03", [])]] {
      let probe = HondaServiceProbe(
        requestFields: { _ in count += 1 },
        completion: { if case .failure(let reason) = $0 { failures.append(reason) } })
      probe.services(value, error: value?.isEmpty == false ? LinkFailure.gatt : nil)
      probe.services(nil, error: nil)
    }
    #expect(failures == [.gatt, .gatt, .gatt])
    #expect(count == 0)
  }

  @Test func cancellationDropsOutstandingCallbacks() {
    let a = service("DF01", ["D001"])
    let b = service("DF02", [])
    var count = 0
    var finished = false
    let probe = HondaServiceProbe(
      requestFields: { _ in count += 1 }, completion: { _ in finished = true })
    probe.services([a, b], error: nil)
    probe.cancel()
    probe.fields(for: a, error: nil)
    probe.fields(for: b, error: nil)
    probe.services([a], error: nil)
    #expect(count == 1 && !finished)
  }
}
