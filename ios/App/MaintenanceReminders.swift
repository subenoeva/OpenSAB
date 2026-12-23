import Foundation
import Observation
import UserNotifications

@MainActor
protocol MaintenanceNotificationCenter {
  func request() async throws -> Bool
  func permitted() async -> Bool
  func schedule(id: String, date: Date) async throws
  func remove(ids: [String])
}

@MainActor
private struct LocalMaintenanceNotifications: MaintenanceNotificationCenter {
  func request() async throws -> Bool {
    try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert])
  }

  func permitted() async -> Bool {
    let settings = await UNUserNotificationCenter.current().notificationSettings()
    return settings.authorizationStatus == .authorized
  }

  func schedule(id: String, date: Date) async throws {
    let content = UNMutableNotificationContent()
    content.title = "Wartung"
    content.body = "Prüfe deine fälligen Wartungen in OpenSAB."
    content.sound = nil
    content.interruptionLevel = .passive
    let trigger = UNTimeIntervalNotificationTrigger(
      timeInterval: max(1, date.timeIntervalSinceNow), repeats: false)
    try await UNUserNotificationCenter.current().add(
      UNNotificationRequest(identifier: id, content: content, trigger: trigger))
  }

  func remove(ids: [String]) {
    guard !ids.isEmpty else { return }
    let center = UNUserNotificationCenter.current()
    center.removePendingNotificationRequests(withIdentifiers: ids)
    center.removeDeliveredNotifications(withIdentifiers: ids)
  }
}

@MainActor @Observable final class MaintenanceReminders {
  static let shared = MaintenanceReminders()
  private static let key = "maintenance.notifications.enabled"
  private static let ledger = "maintenance.notifications.dates"
  private static let prefix = "maintenance.v1."
  private static let denied =
    "Mitteilungen für OpenSAB sind in den iPhone-Einstellungen deaktiviert."
  private let defaults: UserDefaults
  private let center: any MaintenanceNotificationCenter
  private let bikes: () -> [MaintenanceBike]?
  private let now: () -> Date
  private var connected = false
  private var revision = 0
  private var worker: Task<Void, Never>?
  private var sent: [String: Date] {
    didSet {
      if sent.isEmpty {
        defaults.removeObject(forKey: Self.ledger)
      } else {
        defaults.set(sent, forKey: Self.ledger)
      }
    }
  }

  private(set) var enabled: Bool {
    didSet { defaults.set(enabled, forKey: Self.key) }
  }
  private(set) var asking = false
  private(set) var error: String?

  init(
    defaults: UserDefaults = AppData.preferences,
    center: any MaintenanceNotificationCenter = LocalMaintenanceNotifications(),
    bikes: @escaping () -> [MaintenanceBike]? = {
      let store = MaintenanceStore()
      return store.unreadable ? nil : store.bikes
    },
    now: @escaping () -> Date = { .now }
  ) {
    self.defaults = defaults
    self.center = center
    self.bikes = bikes
    self.now = now
    enabled = defaults.bool(forKey: Self.key)
    let dates = defaults.dictionary(forKey: Self.ledger) as? [String: Date] ?? [:]
    sent = dates.filter { $0.key.hasPrefix(Self.prefix) }
  }

  /// This is the only path that can present the system permission dialog.
  func setEnabled(_ value: Bool) async {
    guard !asking, enabled != value else { return }
    error = nil
    if value {
      asking = true
      defer { asking = false }
      do {
        guard try await center.request() else {
          error = Self.denied
          return
        }
      } catch {
        self.error = "Die Mitteilungsberechtigung konnte nicht geprüft werden."
        return
      }
    }
    enabled = value
    reload()
  }

  func connectionChanged(_ connected: Bool) {
    self.connected = connected
    reload()
  }

  func reload() {
    revision += 1
    let version = revision
    if !enabled || connected {
      // Cancel synchronously, including while the protected file is locked.
      guard !sent.isEmpty else { return }
      center.remove(ids: Array(sent.keys))
      guard enabled else {
        sent = [:]
        return
      }
      sent = sent.filter { $0.value <= now() }
      guard !sent.isEmpty else { return }
    }
    let previous = worker
    worker = Task {
      await previous?.value
      guard version == revision else { return }
      await reconcile(version)
    }
  }

  func waitForUpdates() async { await worker?.value }

  private func reconcile(_ version: Int) async {
    guard let bikes = bikes() else { return }
    let current = now()
    var dates: [String: Date] = [:]
    for bike in bikes {
      for task in bike.tasks {
        let key = Self.prefix + (task.reminderID?.uuidString ?? "\(bike.id).\(task.kind.rawValue)")
        // The local reading includes explicitly assigned recordings and manual corrections.
        if let threshold = task.dueKM, bike.kilometers >= threshold {
          dates[key] = current
        } else if let date = task.dueDay?.date {
          dates[key] = Calendar(identifier: .gregorian).date(
            bySettingHour: 9, minute: 0, second: 0, of: date)
        }
      }
    }

    let removed = sent.keys.filter { dates[$0] == nil }
    if !removed.isEmpty {
      center.remove(ids: removed)
      sent = sent.filter { dates[$0.key] != nil }
    }
    guard !connected else { return }
    let allowed = await center.permitted()
    guard revision == version else { return }
    guard allowed else {
      enabled = false
      error = Self.denied
      reload()
      return
    }
    error = nil
    let earliest = current.addingTimeInterval(3 * 3600)
    for (key, target) in dates.sorted(by: { $0.value < $1.value }) {
      // Past entries mark a reminder as sent. Reopening the app must not repeat or delay it.
      if let prior = sent[key], prior <= current { continue }
      let date = max(target, earliest)
      if let prior = sent[key], prior >= target && prior <= date { continue }
      // Remember the identifier before suspending so a connection can cancel this request too.
      sent[key] = date
      do {
        try await center.schedule(id: key, date: date)
        guard revision == version else {
          center.remove(ids: [key])
          sent[key] = nil
          return
        }
      } catch {
        center.remove(ids: [key])
        sent[key] = nil
        guard revision == version else { return }
        self.error = "Mindestens eine Wartungserinnerung konnte nicht geplant werden."
      }
    }
  }
}
