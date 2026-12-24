import CoreBluetooth
import SABSession
import SwiftUI

/// Transient GATT metadata. Neither the peripheral nor any characteristic value
/// is part of the summary, the session report, or persistent app state.
struct HondaServiceOverview: Equatable {
  struct Field: Equatable {
    let uuid: String
    let properties: CBCharacteristicProperties

    func channel(in service: Service?) -> Channel? {
      guard let channel = Channel(rawValue: uuid.lowercased()), channel.service == service else {
        return nil
      }
      return channel
    }

    var capabilities: String {
      let labels: [(CBCharacteristicProperties, String)] = [
        (.read, "Lesen"), (.write, "Schreiben mit Antwort"),
        (.writeWithoutResponse, "Schreiben ohne Antwort"),
        (.notify, "Mitteilungen"), (.indicate, "Bestätigte Mitteilungen"),
        (.notifyEncryptionRequired, "Mitteilungen mit Verschlüsselung"),
        (.indicateEncryptionRequired, "Bestätigte Mitteilungen mit Verschlüsselung"),
        (.broadcast, "Broadcast"), (.authenticatedSignedWrites, "Signiertes Schreiben"),
        (.extendedProperties, "Weitere Eigenschaften"),
      ]
      let names = labels.compactMap { properties.contains($0.0) ? $0.1 : nil }
      return names.isEmpty ? "Keine bekannten Eigenschaften" : names.joined(separator: " · ")
    }
  }

  struct Entry: Equatable {
    let uuid: String
    // nil means discovery failed. An empty array means no fields were reported.
    let fields: [Field]?
    var service: Service? { Service(rawValue: uuid.lowercased()) }
    var extraFields: Int {
      guard let service, let fields else { return 0 }
      return fields.filter { $0.channel(in: service) == nil }.count
    }
  }

  let entries: [Entry]
  var additional: Int { entries.filter { $0.service == nil }.count }
  var extraFields: Int { entries.reduce(0) { $0 + $1.extraFields } }
  var failed: Int { entries.filter { $0.fields == nil }.count }

  static let example = Self(entries: [
    Entry(
      uuid: Service.vehicle.rawValue,
      fields: [
        Field(uuid: Channel.series.rawValue, properties: .read),
        Field(uuid: "DE01", properties: [.notify, .read]),
      ]),
    Entry(uuid: "DE00", fields: [Field(uuid: "DE02", properties: .indicate)]),
  ])
}

enum HondaOverviewState: Equatable {
  case idle, checking
  case finished(HondaServiceOverview)
  case failed(LinkFailure)
}

/// One pass after regular discovery. Service object identity matters because the
/// same UUID may occur multiple times. Only one request is outstanding at a time.
@MainActor
final class HondaServiceProbe {
  private enum Pending {
    case services
    case fields(CBService)
    case done
  }

  private let requestFields: (CBService) -> Void
  private let completion: (Result<HondaServiceOverview, LinkFailure>) -> Void
  private var pending = Pending.services
  private var queue: ArraySlice<CBService> = []
  private var entries: [HondaServiceOverview.Entry] = []

  init(
    requestFields: @escaping (CBService) -> Void,
    completion: @escaping (Result<HondaServiceOverview, LinkFailure>) -> Void
  ) {
    self.requestFields = requestFields
    self.completion = completion
  }

  func cancel() {
    pending = .done
    queue = []
    entries = []
  }

  func services(_ services: [CBService]?, error: Error?) {
    guard case .services = pending else { return }
    guard error == nil, let services, !services.isEmpty else {
      cancel()
      completion(.failure(.mapped(error)))
      return
    }
    queue = services[...]
    next()
  }

  func fields(for service: CBService, error: Error?) {
    guard case .fields(let active) = pending, service === active else { return }
    let fields =
      error == nil
      ? service.characteristics?.map {
        HondaServiceOverview.Field(uuid: $0.uuid.uuidString, properties: $0.properties)
      } : nil
    entries.append(.init(uuid: service.uuid.uuidString, fields: fields))
    next()
  }

  private func next() {
    if let service = queue.popFirst() {
      pending = .fields(service)
      requestFields(service)
    } else {
      let result = HondaServiceOverview(entries: entries)
      cancel()
      completion(.success(result))
    }
  }
}

struct HondaServiceDetails: View {
  let overview: HondaServiceOverview
  var example = false

  var body: some View {
    List {
      Section {
        if example {
          Label("Fiktiver Ausschnitt · keine Verbindung zum Motorrad", systemImage: "testtube.2")
            .accessibilityIdentifier("services.example.notice")
        }
        LabeledContent("Sichtbare Dienste", value: "\(overview.entries.count)")
        LabeledContent("Davon zusätzlich", value: "\(overview.additional)")
        LabeledContent("Weitere Merkmale in bekannten Diensten", value: "\(overview.extraFields)")
        if overview.failed > 0 {
          Label(
            "Merkmale bei \(overview.failed) Diensten unvollständig",
            systemImage: "exclamationmark.triangle"
          )
          .foregroundStyle(.orange)
        }
      } footer: {
        Text(
          "Zusätzlich bedeutet außerhalb des bekannten OpenSAB-Profils. Eine Lesemöglichkeit sagt nichts über den Inhalt aus. Es wurden keine Messwerte abgerufen."
        )
      }
      ForEach(Array(overview.entries.enumerated()), id: \.offset) { _, entry in
        Section {
          if let fields = entry.fields {
            if fields.isEmpty { Text("Keine Merkmale gemeldet").foregroundStyle(.secondary) }
            ForEach(Array(fields.enumerated()), id: \.offset) { _, field in
              VStack(alignment: .leading, spacing: 5) {
                if let channel = field.channel(in: entry.service) {
                  Text(String(describing: channel)).font(.headline)
                } else {
                  Text("Zusätzliches Merkmal").font(.headline)
                  Text(field.uuid).font(.footnote.monospaced())
                }
                Text(field.capabilities).font(.subheadline).foregroundStyle(.secondary)
              }
            }
          } else {
            Label("Merkmale nicht ermittelt", systemImage: "exclamationmark.triangle")
              .foregroundStyle(.orange)
          }
        } header: {
          Text(entry.service?.label ?? "Zusätzlicher Dienst · \(entry.uuid)")
            .textCase(nil)
        }
      }
    }
    .navigationTitle(example ? "Beispiel" : "Dienstübersicht")
    .navigationBarTitleDisplayMode(.inline)
  }
}
