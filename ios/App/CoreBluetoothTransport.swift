import CoreBluetooth
import SABProtocol
import SABSession

extension LinkFailure {
  static func mapped(_ error: Error?, fallback: Self = .gatt) -> Self {
    guard let e = error as NSError? else { return fallback }
    if e.domain == CBATTErrorDomain, [5, 8, 12, 15].contains(e.code) { return .pairing }
    if e.domain == CBErrorDomain {
      switch CBError.Code(rawValue: e.code) {
      case .operationCancelled, .peerRemovedPairingInformation, .encryptionTimedOut: return .pairing
      case .connectionTimeout: return .timeout
      case .peripheralDisconnected, .connectionFailed: return .lost
      default: break
      }
    }
    return fallback
  }
}

// One delegate per connection, on the same main queue as the session.
@MainActor
final class CoreBluetoothTransport: NSObject, Transport, @preconcurrency CBPeripheralDelegate {
  let device: CBPeripheral
  private let diagnostic: Bool
  private var services: [CBService] = []
  private var characteristics: [Channel: CBCharacteristic] = [:]
  private var profile = Profile()
  private var pending: GATTOperation?
  private var discovering: CBService?
  private var overviewProbe: HondaServiceProbe?
  private var closed = false
  var receive: ((Event) -> Void)?
  var discovered: ((Result<Profile, LinkFailure>) -> Void)?
  init(_ device: CBPeripheral, diagnostic: Bool) {
    self.device = device
    self.diagnostic = diagnostic
  }
  func discover() {
    device.delegate = self
    device.discoverServices(Service.allCases.map { CBUUID(string: $0.rawValue) })
  }
  /// Unfiltered discovery is only available after a successful metadata-only
  /// connection. It never replaces any validated channel used by the session.
  func startOverview(
    completion: @escaping (Result<HondaServiceOverview, LinkFailure>) -> Void
  ) -> Bool {
    guard diagnostic, !closed, device.state == .connected, device.delegate === self,
      discovered == nil, discovering == nil, profile.issue == nil, pending == nil,
      overviewProbe == nil
    else { return false }
    overviewProbe = HondaServiceProbe(
      requestFields: { [weak self] service in
        self?.device.discoverCharacteristics(nil, for: service)
      },
      completion: completion)
    device.discoverServices(nil)
    return true
  }
  func cancelOverview() {
    // Keep the terminal probe until disconnect so late callbacks are consumed.
    overviewProbe?.cancel()
  }
  func close() {
    closed = true
    cancelOverview()
    overviewProbe = nil
    pending = nil
    receive = nil
    discovered = nil
    if device.delegate === self { device.delegate = nil }
  }
  private func fail(_ cause: LinkFailure) {
    if let discovered { discovered(.failure(cause)) } else { receive?(.failure(cause)) }
  }
  func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
    guard !closed, peripheral === device else { return }
    if let overviewProbe {
      overviewProbe.services(device.services, error: error)
      return
    }
    guard discovered != nil else { return }
    guard error == nil else {
      fail(.mapped(error))
      return
    }
    for kind in Service.allCases {
      if let service = device.services?.first(where: { $0.uuid == CBUUID(string: kind.rawValue) }) {
        profile.services.insert(kind)
        services.append(service)
      }
    }
    nextService()
  }
  private func nextService() {
    guard !services.isEmpty else {
      profile.withResponse = device.maximumWriteValueLength(for: .withResponse)
      profile.withoutResponse = device.maximumWriteValueLength(for: .withoutResponse)
      let callback = discovered
      discovered = nil
      discovering = nil
      callback?(.success(profile))
      return
    }
    let service = services.removeFirst()
    discovering = service
    let ids = Channel.allCases.filter { CBUUID(string: $0.service.rawValue) == service.uuid }
    device.discoverCharacteristics(ids.map { CBUUID(string: $0.rawValue) }, for: service)
  }
  func peripheral(
    _ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?
  ) {
    guard !closed, peripheral === device else { return }
    if let overviewProbe {
      overviewProbe.fields(for: service, error: error)
      return
    }
    guard service === discovering else { return }
    if error != nil && service.uuid != CBUUID(string: Service.firmware.rawValue) {
      fail(.mapped(error))
      return
    }
    for ch in service.characteristics ?? [] {
      guard let c = Channel(rawValue: ch.uuid.uuidString.lowercased()),
        CBUUID(string: c.service.rawValue) == service.uuid
      else { continue }
      let p = ch.properties
      var props: Set<Property> = []
      if p.contains(.read) { props.insert(.read) }
      if p.contains(.write) { props.insert(.write) }
      if p.contains(.writeWithoutResponse) { props.insert(.send) }
      if !p.intersection([
        .notify, .indicate, .notifyEncryptionRequired, .indicateEncryptionRequired,
      ]).isEmpty {
        props.insert(.notify)
      }
      characteristics[c] = ch
      profile.properties[c] = props
    }
    nextService()
  }

  func perform(_ op: GATTOperation) {
    guard !closed, !diagnostic, profile.issue == nil, pending == nil,
      let ch = characteristics[op.channel]
    else {
      fail(.gatt)
      return
    }
    pending = op
    switch op {
    case .read(let c) where c.required.contains(.read): device.readValue(for: ch)
    case .subscribe(let c) where c.required.contains(.notify): device.setNotifyValue(true, for: ch)
    case .write(.security, let b)
    where (b.count == 129 && b[0] == 2) || (b.count == 18 && b.starts(with: [1, 0])):
      device.writeValue(Data(b), for: ch, type: .withResponse)
    case .write(.control, let b) where b.first == 10 || b.first == 1: sendIfReady()
    case .write(.assignment, let b) where b.first == 1 || b.first == 2 || b == [3]: sendIfReady()
    default: fail(.gatt)
    }
  }
  func cancelPendingControl() {
    if case .write(.control, _) = pending { pending = nil }
  }
  private func sendIfReady() {
    guard case .write(let c, let b) = pending, c == .assignment || c == .control,
      let ch = characteristics[c], device.canSendWriteWithoutResponse
    else { return }
    device.writeValue(Data(b), for: ch, type: .withoutResponse)
    complete()
  }
  func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
    if !closed && peripheral === device { sendIfReady() }
  }
  private func complete(_ bytes: Bytes = []) {
    guard let op = pending else { return }
    pending = nil
    receive?(.done(op, bytes))
  }
  func peripheral(_ peripheral: CBPeripheral, didWriteValueFor ch: CBCharacteristic, error: Error?)
  {
    guard !closed, ch === characteristics[.security], case .write(.security, _) = pending else {
      return
    }
    if let error { fail(.mapped(error)) } else { complete() }
  }
  func peripheral(
    _ peripheral: CBPeripheral, didUpdateNotificationStateFor ch: CBCharacteristic, error: Error?
  ) {
    guard !closed, let c = Channel(rawValue: ch.uuid.uuidString.lowercased()),
      characteristics[c] === ch
    else { return }
    guard ch.isNotifying, error == nil else {
      fail(.mapped(error, fallback: .subscription))
      return
    }
    if pending == .subscribe(c) { complete() }
  }
  func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?)
  {
    guard !closed, let c = Channel(rawValue: ch.uuid.uuidString.lowercased()),
      characteristics[c] === ch
    else { return }
    if error != nil && c != .firmware {
      fail(.mapped(error))
      return
    }
    let bytes = error == nil ? Array(ch.value ?? Data()) : []
    if pending == .read(c) {
      complete(bytes)
    } else if c.required.contains(.notify) {
      receive?(.notification(c, bytes))
    }
  }
  func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
    if !closed { fail(.changed) }
  }
}
