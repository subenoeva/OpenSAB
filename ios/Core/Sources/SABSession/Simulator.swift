import Foundation
import SABProtocol

@MainActor public final class MemoryVault: Vault {
  var value: Bytes?
  public init() {}
  public func load() -> Bytes? { value }
  public func save(_ bytes: Bytes) { value = bytes }
}

@MainActor public final class SimulatedBTU: Transport {
  public enum Scenario: String, CaseIterable, Sendable {
    case normal = "Normalbetrieb"
    case early = "Freigabe zuerst"
    case silent = "Keine Freigabe"
    case rejected = "Validierung abgelehnt"
    case short = "Verkürzte Antwort"
    case noKey = "Schlüssel fehlt"
    case denied = "Zuweisung abgelehnt"
    case stalled = "Zuweisung ohne Antwort"
    case noReceipt = "Keine Befehlsantwort"
    case badCRC = "Prüfsumme falsch"
    case retry = "Erste Antwort verkürzt"
    case invalid = "Ungültige Validierung"
    case noSubscription = "Abo fehlgeschlagen"
    case busy = "Schreibkanal blockiert"
    case pagePending = "Text unbestätigt"
  }
  public var receive: ((Event) -> Void)?
  public var scenario: Scenario = .normal
  public var profile: Profile {
    var p = Profile()
    p.services = Set(Service.allCases)
    p.withResponse = 512
    p.withoutResponse = 244
    for c in Channel.allCases { p.properties[c] = c.required }
    return p
  }
  public let vault = MemoryVault()
  private var secured = false
  private let fixture = Bytes(0..<16)
  private var answer = Bytes()
  private var shortened = false
  private var epoch = UUID()
  var operations: [GATTOperation] = []
  public init() {}
  public func input(_ event: Input) { receive?(.notification(.input, [event.rawValue])) }
  public func interrupt(_ reason: LinkFailure) { receive?(.failure(reason)) }
  public func cancelPendingControl() {
    epoch = UUID()
  }
  public func close() {
    epoch = UUID()
    receive = nil
    answer = []
    operations = []
  }
  public func perform(_ op: GATTOperation) {
    if operations.count >= 512 { operations.removeFirst(128) }
    operations.append(op)
    let token = epoch
    Task { [weak self] in
      guard let self, epoch == token else { return }
      do { try respond(op) } catch { interrupt(.gatt) }
    }
  }
  private func respond(_ op: GATTOperation) throws {
    func done(_ bytes: Bytes = []) { receive?(.done(op, bytes)) }
    switch op {
    case .read(.status): done([secured || scenario == .noKey ? 1 : 0])
    case .write(.security, let b):
      if b.count == 129 && b[0] == 2 {
        let checksum: Bytes = scenario == .badCRC ? [0, 0] : Compatibility.crc(fixture)
        let block = Bytes(repeating: 0, count: 110) + fixture + checksum
        answer = try Compatibility.simulatedResponse(modulus: Array(b.dropFirst()), block: block)
      } else {
        guard b.count == 18, b.starts(with: [1, 0]),
          try Compatibility.aes(Array(b.dropFirst(2)), key: fixture, decrypt: true) == [3, 0x40, 1]
        else {
          interrupt(.gatt)
          return
        }
        let status: UInt8 = scenario == .rejected ? 0 : 1
        answer = try [1, 0] + Compatibility.aes([status, 42, 0, 0, 0], key: fixture)
        if scenario == .invalid { answer = [1] }
        secured = status == 1 && scenario != .invalid
      }
      done()
    case .read(.source):
      if answer.count == 128 && (scenario == .short || (scenario == .retry && !shortened)) {
        shortened = true
        done(Array(answer.prefix(16)))
      } else {
        done(answer)
      }
    case .read(.series): done([0x36, 0x05])
    case .read(.switches): done([2])
    case .read(.display): done([7])
    case .read(.firmware): done([10, 1])
    case .subscribe(let c):
      if scenario == .noSubscription {
        interrupt(.subscription)
        return
      }
      done()
      if c == .input { input(.honda) }
    case .write(.assignment, let b):
      if scenario == .busy { return }
      done()
      guard b.count >= 3, !(scenario == .stalled && b[2] == 3) else { return }
      receive?(
        .notification(.assignment, [b[0], b[1], b[2], scenario == .denied && b[2] == 3 ? 12 : 1]))
    case .write(.control, let b):
      guard b.count >= 2 else {
        interrupt(.gatt)
        return
      }
      done()
      if b[0] == 10 && scenario == .early { input(.grant) }
      if scenario == .noReceipt || (scenario == .pagePending && b[0] == 1) { return }
      receive?(.notification(.control, [b[0], b[1], 0]))
      if b[0] == 10 && scenario != .silent && scenario != .early { input(.grant) }
    default: interrupt(.gatt)
    }
  }
}
