import Foundation
import SABProtocol
import SABReceipt

#if canImport(SABSession)
  import SABSession
#endif

/// Test instruments and virtual controls stay outside the motorcycle connection.
@MainActor
final class SimulationDriver {
  let session: SabSession
  let bike: SimulatedBTU
  private let host: Session
  private let projection: KMPProjection
  private(set) var operations: [GATTOperation] = []
  private(set) var hints: [GrantHint] = []
  private(set) var cancelled = 0
  private(set) var linkError: LinkFailure?
  var lastSentCommand: UInt8? { projection.lastSentCommand }
  var onChange: (() -> Void)?

  init(bike: SimulatedBTU, reconnecting previous: SabSession? = nil, cockpit: Bool = false) {
    self.bike = bike
    let limit = Int32(bike.profile.withoutResponse)
    if let previous {
      guard let fresh = previous.reconnected(writeLimit: limit) else {
        preconditionFailure("Link is not eligible for reconnection")
      }
      session = fresh
    } else if cockpit {
      session = SabSession.companion.cockpitDemo(writeLimit: limit)
    } else {
      session = SabSession(diagnostic: false, writeLimit: limit, resumeInHondaMenu: false)
    }
    projection = KMPProjection(simulation: session)
    host = Session(simulation: true, projection: projection)
  }

  func start() {
    projection.observe = { [weak self] action in
      guard let self else { return }
      switch action {
      case .send(let op):
        if operations.count >= 512 { operations.removeFirst(128) }
        operations.append(op)
      case .cancelControl: cancelled += 1
      case .state:
        if let hint = session.hint, hints.last != hint { hints.append(hint) }
        onChange?()
      default: break
      }
    }
    host.onEnd = { [weak self] cause in
      self?.linkError = cause
      self?.onChange?()
    }
    host.begin(
      bike, profile: bike.profile, vault: bike.vault, resumeInHondaMenu: session.inHondaMenu)
  }

  func retry() { host.retryDisplayRequest() }
  func press(_ button: FunctionId, on page: PageConfirmation) { projection.press(button, on: page) }
  func refresh() { projection.refreshSimulation(session) }
  func stop() { host.stop() }
}
