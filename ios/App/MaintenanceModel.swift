import Foundation
import Observation

/// Store calendar days independently of the phone's UTC offset, including after travel.
struct MaintenanceDay: Equatable, Codable, Sendable {
  let year: Int
  let month: Int
  let day: Int

  private static var calendar: Calendar { Calendar(identifier: .gregorian) }

  init(_ date: Date = .now) {
    let calendar = Self.calendar
    year = calendar.component(.year, from: date)
    month = calendar.component(.month, from: date)
    day = calendar.component(.day, from: date)
  }

  var date: Date? {
    guard (1...9999).contains(year), (1...12).contains(month), (1...31).contains(day),
      let result = Self.calendar.date(from: DateComponents(year: year, month: month, day: day)),
      MaintenanceDay(result) == self
    else { return nil }
    return result
  }

  var label: String { String(format: "%02d.%02d.%04d", day, month, year) }

  func adding(months: Int) -> MaintenanceDay? {
    guard let date, let next = Self.calendar.date(byAdding: .month, value: months, to: date) else {
      return nil
    }
    return MaintenanceDay(next)
  }

  func days(until end: MaintenanceDay) -> Int? {
    guard let date, let finish = end.date else { return nil }
    return Self.calendar.dateComponents([.day], from: date, to: finish).day
  }
}

struct MaintenanceTask: Identifiable, Codable, Equatable {
  enum Kind: String, CaseIterable, Codable {
    case chain, oil, tires, inspection

    var title: String {
      switch self {
      case .chain: "Kette"
      case .oil: "Öl"
      case .tires: "Reifen"
      case .inspection: "Hauptuntersuchung (HU)"
      }
    }

    var warningDays: Int {
      switch self {
      case .chain: 7
      case .oil, .tires: 14
      case .inspection: 30
      }
    }
  }

  enum Status: String {
    case scheduled = "Geplant"
    case soon = "Bald fällig"
    case due = "Fällig"
    case done = "Erledigt"
  }

  var id: Kind { kind }
  var kind: Kind
  var dueKM: Int?
  var dueDay: MaintenanceDay?
  var everyKM: Int?
  var everyMonths: Int?
  var doneKM: Int?
  var doneDay: MaintenanceDay?
  var reminderID: UUID?

  var isValid: Bool {
    guard dueKM != nil || dueDay != nil || doneDay != nil,
      (doneDay == nil) == (doneKM == nil),
      dueKM.map(MaintenanceBike.range.contains) ?? true,
      doneKM.map(MaintenanceBike.range.contains) ?? true,
      dueDay == nil || dueDay?.date != nil,
      doneDay == nil || doneDay?.date != nil
    else { return false }
    if let everyKM, dueKM == nil || !(1...MaintenanceBike.range.upperBound).contains(everyKM) {
      return false
    }
    if let everyMonths, dueDay == nil || !(1...1200).contains(everyMonths) { return false }
    return true
  }

  func status(at kilometers: Int, on today: MaintenanceDay = MaintenanceDay()) -> Status {
    let km = dueKM.map { $0 - kilometers }
    let days = dueDay.flatMap { today.days(until: $0) }
    if km == nil && days == nil { return .done }
    if let days, days <= 0 { return .due }
    if let km, km <= 0 { return .due }
    if let days, days <= kind.warningDays { return .soon }
    if let km, let everyKM, km <= min(everyKM / 10, 500) { return .soon }
    return .scheduled
  }

  func completed(at kilometers: Int, on today: MaintenanceDay = MaintenanceDay()) -> Self {
    var next = self
    next.doneKM = kilometers
    next.doneDay = today
    next.dueKM = everyKM.map { kilometers + $0 }
    next.dueDay = everyMonths.flatMap { today.adding(months: $0) }
    return next
  }
}

struct MaintenanceBike: Identifiable, Codable, Equatable {
  static let range = 0...9_999_999
  let id: UUID
  var name: String
  var kilometers: Int
  var tasks: [MaintenanceTask] = []
  // Both are absent in existing v1 files. Neither belongs in a route or ride backup.
  var remainingMeters: Double?
  var creditedRides: Set<UUID>?
  var statisticsRides: Set<UUID>?
  var history: [ServiceRecord]?

  var isValid: Bool {
    (1...60).contains(name.trimmingCharacters(in: .whitespacesAndNewlines).count)
      && Self.range.contains(kilometers)
      && (0..<1000).contains(remainingMeters ?? 0)
      && Set(tasks.map(\.kind)).count == tasks.count
      && (history ?? []).allSatisfy(\.isValid)
      && Set((history ?? []).map(\.id)).count == (history ?? []).count
      && tasks.allSatisfy { $0.isValid && ($0.doneKM ?? 0) <= kilometers }
  }

  mutating func set(_ task: MaintenanceTask) {
    if tasks.contains(task) { return }
    var task = task
    task.reminderID = UUID()
    if let index = tasks.firstIndex(where: { $0.kind == task.kind }) {
      tasks[index] = task
    } else {
      tasks.append(task)
    }
  }
}

@MainActor @Observable final class MaintenanceStore {
  static let shared = MaintenanceStore()

  enum Failure: LocalizedError {
    case invalid, duplicate, unreadable, write, changed, range

    var errorDescription: String? {
      switch self {
      case .invalid:
        "Prüfe die Angaben. Der Kilometerstand muss mindestens dem letzten Wartungsstand entsprechen."
      case .duplicate: "Es gibt schon ein Motorrad mit diesem Namen."
      case .unreadable: "Die Wartungsdaten lassen sich nicht lesen. Die Datei bleibt erhalten."
      case .write: "Die Änderung konnte nicht gespeichert werden. Prüfe den freien Speicherplatz."
      case .changed:
        "Motorrad oder Kilometerstand hat sich geändert. Bitte die Zuordnung und den Stand prüfen."
      case .range: "Der neue Kilometerstand liegt außerhalb des erlaubten Bereichs."
      }
    }
  }

  private static let location = AppData.support.appending(path: "Wartung/v1.json")
  private let file: URL
  private(set) var bikes: [MaintenanceBike] = []
  private(set) var unreadable = false
  private(set) var receiptCleanupPending = false
  var receipts: ServiceReceiptArchive { ServiceReceiptArchive(index: file) }

  init(file: URL = MaintenanceStore.location) {
    self.file = file
    reload()
  }

  func reload() {
    do {
      let loaded = try JSONDecoder().decode([MaintenanceBike].self, from: Data(contentsOf: file))
      guard Set(loaded.map(\.id)).count == loaded.count, loaded.allSatisfy(\.isValid) else {
        throw Failure.invalid
      }
      bikes = loaded
      unreadable = false
    } catch CocoaError.fileReadNoSuchFile {
      // Opt-in via the first saved bike. Viewing an empty list creates no data.
      bikes = []
      unreadable = false
    } catch {
      unreadable = true
    }
    pruneReceipts()
  }

  func pruneReceipts() {
    guard !unreadable else { return }
    do {
      try receipts.prune(keeping: Set(bikes.flatMap { ($0.history ?? []).compactMap(\.receiptID) }))
      receiptCleanupPending = false
    } catch { receiptCleanupPending = true }
  }

  /// New receipt first, then atomic metadata swap. Roll back only the new file
  /// if metadata cannot be committed. A crash leaves at most an orphaned file.
  func editService(
    bike: MaintenanceBike, record: ServiceRecord, replacement: ServiceReceipt?
  ) throws {
    guard !unreadable, bikes.contains(bike),
      let index = bike.history?.firstIndex(where: { $0.id == record.id }),
      record.receiptID == nil || record.receiptID == bike.history?[index].receiptID
    else { throw Failure.changed }
    var changed = bike
    var updated = record
    if let replacement {
      let id = UUID()
      do { try receipts.write(replacement, id: id) } catch { throw Failure.write }
      updated.receiptID = id
    }
    changed.history?[index] = updated
    do { try save(changed) } catch {
      if replacement != nil { pruneReceipts() }
      throw error
    }
  }

  /// Increment and receipt are a single atomic write. A saved ride is never re-counted
  /// on retry, even after relaunch or an odometer correction.
  func credit(ride: UUID, meters: Double, assigned: MaintenanceBike) throws {
    if unreadable { reload() }
    guard !unreadable else { throw Failure.unreadable }
    guard meters.isFinite, meters > 0 else { throw Failure.invalid }
    if bikes.contains(where: { $0.creditedRides?.contains(ride) == true }) { return }
    guard let index = bikes.firstIndex(where: { $0.id == assigned.id }),
      bikes[index].name == assigned.name,
      bikes[index].kilometers == assigned.kilometers,
      bikes[index].remainingMeters == assigned.remainingMeters
    else { throw Failure.changed }
    var updated = bikes
    for i in updated.indices { updated[i].statisticsRides?.remove(ride) }
    let total = (updated[index].remainingMeters ?? 0) + meters
    let whole = (total / 1000).rounded(.down)
    guard whole <= Double(MaintenanceBike.range.upperBound - updated[index].kilometers)
    else { throw Failure.range }
    updated[index].kilometers += Int(whole)
    updated[index].remainingMeters = total.truncatingRemainder(dividingBy: 1000)
    if updated[index].creditedRides == nil { updated[index].creditedRides = [] }
    updated[index].creditedRides?.insert(ride)
    guard updated[index].isValid else { throw Failure.invalid }
    try persist(updated)
  }

  func save(_ bike: MaintenanceBike) throws {
    guard !unreadable else { throw Failure.unreadable }
    var bike = bike
    bike.name = bike.name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard bike.isValid else { throw Failure.invalid }
    guard
      !bikes.contains(where: {
        $0.id != bike.id && $0.name.localizedCaseInsensitiveCompare(bike.name) == .orderedSame
      })
    else { throw Failure.duplicate }
    var updated = bikes
    if let i = updated.firstIndex(where: { $0.id == bike.id }) {
      guard updated[i].creditedRides == bike.creditedRides else { throw Failure.changed }
      if updated[i].kilometers != bike.kilometers { bike.remainingMeters = nil }
      updated[i] = bike
    } else {
      updated.append(bike)
    }
    try persist(updated)
  }

  func delete(_ bike: MaintenanceBike) throws {
    guard !unreadable else { throw Failure.unreadable }
    guard bikes.contains(bike) else { throw Failure.changed }
    try persist(bikes.filter { $0.id != bike.id })
  }

  func erase() throws {
    try persist([])
    unreadable = false
    pruneReceipts()
  }

  /// Never merge an imported odometer into a live vehicle or transfer a ride assignment.
  func restoreEmptyGarage(_ records: [BackupBike]) throws {
    reload()
    guard !unreadable, bikes.isEmpty, !records.isEmpty,
      file != Self.location
        || (!MaintenanceReminders.shared.enabled && !MaintenanceReminders.shared.asking)
    else { throw BackupError.garage }
    try BackupBike.validate(records)
    try persist(records.map { $0.localBike() })
  }

  private func persist(_ updated: [MaintenanceBike]) throws {
    do {
      if updated.isEmpty {
        do { try FileManager.default.removeItem(at: file) } catch CocoaError.fileNoSuchFile {}
      } else {
        let folder = file.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let data = try JSONEncoder().encode(updated)
        #if os(iOS)
          if folder.lastPathComponent == "Wartung" {
            var directory = folder
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try directory.setResourceValues(values)
          }
          try data.write(to: file, options: [.atomic, .completeFileProtection])
        #else
          try data.write(to: file, options: .atomic)
        #endif
      }
      bikes = updated
      pruneReceipts()
      if file == Self.location { MaintenanceReminders.shared.reload() }
    } catch {
      throw Failure.write
    }
  }
}

extension MaintenanceStore {
  func credited(to ride: UUID) -> MaintenanceBike? {
    bikes.first { $0.creditedRides?.contains(ride) == true }
  }

  /// A retrospective label must never alter a GPS receipt or odometer.
  func assignStatistics(_ ride: UUID, to bike: UUID?) throws {
    guard !unreadable else { throw Failure.unreadable }
    if let bike {
      guard bikes.contains(where: { $0.id == bike }), credited(to: ride) == nil else {
        throw Failure.changed
      }
    }
    var updated = bikes
    for i in updated.indices {
      updated[i].statisticsRides?.remove(ride)
      if updated[i].id == bike {
        updated[i].statisticsRides = (updated[i].statisticsRides ?? []).union([ride])
      }
    }
    if updated != bikes { try persist(updated) }
  }
}
