import Foundation
import SABProtocol

public enum Service: String, CaseIterable, Sendable {
  case security = "592c1017-9c7b-4a35-aba6-f268592fb8fc"
  case assignment = "f0746e98-61d6-4570-be7e-7635c65c21cb"
  case data = "8536e103-6771-4d4b-9702-287cb5e1340f"
  case vehicle = "4d87b1ea-528b-4798-b002-e2e1442a2e86"
  case firmware = "0ea1bd92-5c48-41ad-9b8f-70da1bd08f35"
  public var label: String {
    switch self {
    case .security: "Security"
    case .assignment: "Assignment"
    case .data: "Data Communication"
    case .vehicle: "Vehicle Info"
    case .firmware: "Firmware"
    }
  }
}
public enum Channel: String, CaseIterable, Sendable {
  case status = "a65b7152-589e-4933-a426-8f729bfad439"
  case security = "4fa28b27-6938-48f8-980e-7c7c9acc6c1e"
  case source = "ebb3656f-03a5-44ce-a22c-70cfccf5e247"
  case assignment = "4f5fbe6b-474b-4820-833f-95bfbf525d9f"
  case control = "d2e23443-f1ad-4293-a70b-a9fd163f7b00"
  case input = "6c060578-d1d9-460a-b86f-eb97f01b2227"
  case display = "0ad39e0b-b78d-4252-9917-1aa31a915da7"
  case switches = "ddd14e97-636d-4338-a798-94cf7ce13667"
  case series = "5074e0e8-006f-41ac-aa0f-de6e4649a830"
  case firmware = "32c7720d-440a-47a8-a866-a8b6bea9eeb6"
  public var service: Service {
    switch self {
    case .status, .security, .source: .security
    case .assignment: .assignment
    case .input, .control: .data
    case .display, .switches, .series: .vehicle
    case .firmware: .firmware
    }
  }
  public var required: Set<Property> {
    switch self {
    case .security: [.write]
    case .control, .assignment: [.notify, .send]
    case .input: [.notify]
    default: [.read]
    }
  }
}
public enum Property: String, Sendable {
  case read = "Lesen"
  case write = "Schreiben"
  case send = "Senden"
  case notify = "Abo"
}

public struct Profile {
  public var services: Set<Service> = []
  public var properties: [Channel: Set<Property>] = [:]
  public var withResponse = 0
  public var withoutResponse = 0
  public init() {}
  public var issue: String? {
    for s in Service.allCases where s != .firmware {
      guard services.contains(s) else { return "Dienst fehlt · " + s.label }
      for c in Channel.allCases where c.service == s {
        guard let actual = properties[c] else { return "Merkmal fehlt · \(s.label) / \(c)" }
        let missing = c.required.subtracting(actual).map(\.rawValue).sorted()
        if !missing.isEmpty { return "\(s.label) / \(c) · \(missing.joined(separator:", ")) fehlt" }
      }
    }
    return nil
  }
}

public enum GATTOperation: Equatable {
  case read(Channel)
  case subscribe(Channel)
  case write(Channel, Bytes)
  public var channel: Channel {
    switch self {
    case .read(let c), .subscribe(let c), .write(let c, _): c
    }
  }
}
public enum LinkFailure: String, Error {
  case lost = "Funkverbindung verloren"
  case pairing = "Kopplung abgebrochen oder Zugriff nicht autorisiert"
  case timeout = "Zeitüberschreitung"
  case bluetooth = "Bluetooth ausgeschaltet"
  case denied = "Bluetooth-Zugriff verweigert"
  case gatt = "GATT-Vorgang fehlgeschlagen"
  case subscription = "Abo nicht bestätigt"
  case missing = "Gerät nicht verfügbar"
  case changed = "Dienst geändert · bitte neu verbinden"
}
public enum Event {
  case done(GATTOperation, Bytes)
  case notification(Channel, Bytes)
  case failure(LinkFailure)
}
@MainActor public protocol Transport: AnyObject {
  var receive: ((Event) -> Void)? { get set }
  func perform(_ operation: GATTOperation)
  /// Drop a control packet still waiting for write capacity, keeping subscriptions alive.
  func cancelPendingControl()
  func close()
}
@MainActor public protocol Vault: AnyObject {
  func load() throws -> Bytes?
  func save(_ bytes: Bytes) throws
}
