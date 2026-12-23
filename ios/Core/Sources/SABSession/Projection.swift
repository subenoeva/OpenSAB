import SABProtocol

/// A single owner of subscriptions, assignments and display traffic after native validation.
/// It has no reference to the transport, the vault or the credentials.
@MainActor public protocol Projection: AnyObject {
  var name: String { get }
  func prepare(writeLimit: Int, resumeInHondaMenu: Bool)
  func start(
    series: String, firmware: String?, display: Bytes, output: @escaping (ProjectionAction) -> Void)
  func receive(_ event: Event)
  func retry()
  func end(_ cause: LinkFailure?, failed: Bool)
}

public struct ProjectionState {
  public var phase: Session.Phase
  public var hint: Session.GrantHint?
  public var count = 0
  public var sent: String?
  public var confirmed: String?
  public var command: String?
  public var lastInput: String?
  public var inputs = 0
  public init(phase: Session.Phase) { self.phase = phase }
}

public enum ProjectionAction {
  case state(ProjectionState)
  case log(String, UInt8? = nil)
  case send(GATTOperation)
  case cancelControl
  case failed(String, LinkFailure?)
}
