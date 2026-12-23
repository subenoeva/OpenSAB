import SwiftUI

struct MaintenanceView: View {
  var connected: Bool = false
  private let reminders = MaintenanceReminders.shared
  private let store = MaintenanceStore.shared
  @Environment(\.scenePhase) private var scenePhase
  @State private var confirmingErase = false
  @State private var error: String?

  var body: some View {
    List {
      if store.unreadable {
        Label(
          MaintenanceStore.Failure.unreadable.localizedDescription,
          systemImage: "exclamationmark.triangle")
      } else {
        Section {
          NavigationLink {
            BikeEditor(store: store, bike: nil)
          } label: {
            Label("Motorrad hinzufügen", systemImage: "plus.circle.fill")
          }
          .accessibilityIdentifier("maintenance.addBike")
        } footer: {
          Text(
            "Trage den abgelesenen Kilometerstand ein. Nur ausdrücklich zugeordnete neue GPS-Aufnahmen erhöhen ihn. Importe, Wiederherstellungen und Simulationen zählen nicht. Prüfe den geschätzten Stand regelmäßig am Tacho."
          )
        }

        ForEach(store.bikes) { bike in
          Section {
            NavigationLink {
              BikeEditor(store: store, bike: bike)
            } label: {
              LabeledContent("Kilometerstand") {
                VStack(alignment: .trailing) {
                  Text("\(bike.kilometers) km")
                  if let meters = bike.remainingMeters, meters > 0 {
                    Text("+ \(Int(meters)) m GPS").font(.caption)
                  }
                }
              }
            }
            .accessibilityIdentifier("maintenance.editBike")

            ForEach(bike.tasks) { task in
              NavigationLink {
                TaskEditor(store: store, bike: bike, task: task)
              } label: {
                TimelineView(.periodic(from: .now, by: 60)) { context in
                  summary(task, bike: bike, today: MaintenanceDay(context.date))
                }
              }
              .accessibilityIdentifier("maintenance.task." + task.kind.rawValue)
            }
            if bike.tasks.count < MaintenanceTask.Kind.allCases.count {
              NavigationLink {
                TaskEditor(store: store, bike: bike, task: nil)
              } label: {
                Label("Wartung hinzufügen", systemImage: "plus")
              }
              .accessibilityIdentifier("maintenance.addTask")
            }
            NavigationLink {
              ServiceHistoryView(store: store, bikeID: bike.id)
            } label: {
              Label("Wartungsverlauf & Kosten", systemImage: "list.bullet.clipboard")
            }.accessibilityIdentifier("maintenance.history")
          } header: {
            Label(bike.name, systemImage: "motorcycle")
              .textCase(nil).font(.headline)
          }
        }
      }

      Section {
        Toggle(
          "Wartungserinnerungen",
          isOn: Binding(
            get: { reminders.enabled },
            set: { value in Task { await reminders.setEnabled(value) } }
          )
        )
        .disabled(reminders.asking)
        .accessibilityIdentifier("maintenance.reminders")
        if reminders.asking { ProgressView("Berechtigung wird geprüft …") }
        if let message = reminders.error { Text(message).font(.footnote) }
        if connected && reminders.enabled {
          Label("Während der Verbindung oder Aufnahme pausiert", systemImage: "pause.circle")
        }
      } footer: {
        Text(
          "Ein stiller Hinweis pro Wartung am Fälligkeitstag um 9 Uhr oder nach Erreichen des eingetragenen Kilometerstands. Frühestens drei Stunden nach der Planung, dem Trennen oder dem Ende der Aufnahme. Auf dem Sperrbildschirm stehen keine Fahrzeugdaten."
        )
      }
      if store.receiptCleanupPending && !store.unreadable {
        Section {
          Text("Einzelne Belegkopien konnten noch nicht gelöscht werden.")
          Button("Löschen erneut versuchen") { store.pruneReceipts() }
        }
      }
      if store.unreadable || !store.bikes.isEmpty {
        Button("Alle Wartungsdaten löschen", systemImage: "trash", role: .destructive) {
          confirmingErase = true
        }
        .accessibilityIdentifier("maintenance.erase")
        .confirmationDialog(
          "Alle Motorräder, Wartungen und Belege endgültig löschen?", isPresented: $confirmingErase,
          titleVisibility: .visible
        ) {
          Button("Alle löschen", role: .destructive) {
            do { try store.erase() } catch { self.error = error.localizedDescription }
          }
        }
      }
      if let error { Text(error).foregroundStyle(.red) }
    }
    .navigationTitle("Wartung")
    .onChange(of: scenePhase, initial: true) { _, phase in
      if phase == .active && store.unreadable { store.reload() }
    }
    .onChange(of: connected, initial: true) { _, value in
      reminders.connectionChanged(value)
    }
  }

  private func summary(_ task: MaintenanceTask, bike: MaintenanceBike, today: MaintenanceDay)
    -> some View
  {
    let status = task.status(at: bike.kilometers, on: today)
    return VStack(alignment: .leading, spacing: 5) {
      Text(task.kind.title).font(.headline)
      Text(status.rawValue).font(.subheadline.bold())
        .foregroundStyle(
          status == .due ? Color.red : status == .soon ? Color.orange : Color.secondary)
      if let target = task.dueKM {
        let remaining = target - bike.kilometers
        Text(
          "Bei \(target) km · \(remaining < 0 ? "\(-remaining) km überfällig" : "noch \(remaining) km")"
        )
      }
      if let target = task.dueDay { Text("Am \(target.label)") }
      if let day = task.doneDay, let km = task.doneKM {
        Text("Zuletzt erledigt am \(day.label) bei \(km) km")
      }
    }
    .font(.subheadline)
    .accessibilityElement(children: .combine)
  }
}

private struct BikeEditor: View {
  let store: MaintenanceStore
  let bike: MaintenanceBike?
  @Environment(\.dismiss) private var dismiss
  @State private var name: String
  @State private var kilometers: String
  @State private var original: MaintenanceBike?
  @State private var confirmDelete = false
  @State private var error: String?

  init(store: MaintenanceStore, bike: MaintenanceBike?) {
    self.store = store
    self.bike = bike
    _original = State(initialValue: bike)
    _name = State(initialValue: bike?.name ?? "")
    _kilometers = State(initialValue: bike.map { String($0.kilometers) } ?? "")
  }

  var body: some View {
    Form {
      Section("Motorrad") {
        TextField("Name", text: $name)
          .autocorrectionDisabled().accessibilityIdentifier("maintenance.name")
        TextField("Kilometerstand in km", text: $kilometers)
          .keyboardType(.numberPad).accessibilityIdentifier("maintenance.odometer")
        if let meters = original?.remainingMeters, meters > 0 {
          Text(
            "Zusätzlich sind \(Int(meters)) m GPS vorgemerkt. Ein geänderter Kilometerstand ersetzt diese Reststrecke."
          )
          .font(.footnote)
        }
      }
      if let error { Text(error).foregroundStyle(.red) }
      Button("Speichern") {
        guard let km = Int(kilometers), MaintenanceBike.range.contains(km) else {
          error = "Trage den Kilometerstand als ganze Zahl von 0 bis 9.999.999 ein."
          return
        }
        guard (1...60).contains(name.trimmingCharacters(in: .whitespacesAndNewlines).count) else {
          error = "Gib einen Namen mit bis zu 60 Zeichen ein."
          return
        }
        do {
          if let original, !store.bikes.contains(original) {
            throw MaintenanceStore.Failure.changed
          }
          var updated = original ?? MaintenanceBike(id: UUID(), name: name, kilometers: km)
          updated.name = name
          updated.kilometers = km
          try store.save(updated)
          dismiss()
        } catch { self.error = error.localizedDescription }
      }
      .accessibilityIdentifier("maintenance.saveBike")
      if let bike {
        Button("Motorrad löschen", role: .destructive) { confirmDelete = true }
          .confirmationDialog(
            "\(bike.name) mit allen Wartungen und Belegen löschen?", isPresented: $confirmDelete,
            titleVisibility: .visible
          ) {
            Button("Löschen", role: .destructive) {
              do {
                try store.delete(bike)
                dismiss()
              } catch { self.error = error.localizedDescription }
            }
          }
      }
    }
    .navigationTitle(bike == nil ? "Neues Motorrad" : "Motorrad bearbeiten")
    .navigationBarTitleDisplayMode(.inline)
  }
}

private struct TaskEditor: View {
  let store: MaintenanceStore
  let bike: MaintenanceBike
  let task: MaintenanceTask?
  @Environment(\.dismiss) private var dismiss
  @State private var kind: MaintenanceTask.Kind
  @State private var dueKM: String
  @State private var hasDate: Bool
  @State private var dueDate: Date
  @State private var everyKM: String
  @State private var everyMonths: String
  @State private var error: String?
  @State private var confirmDelete = false
  @State private var confirmDone = false

  init(store: MaintenanceStore, bike: MaintenanceBike, task: MaintenanceTask?) {
    self.store = store
    self.bike = bike
    self.task = task
    _kind = State(initialValue: task?.kind ?? Self.unused(bike).first ?? .chain)
    _dueKM = State(initialValue: task?.dueKM.map(String.init) ?? "")
    _hasDate = State(initialValue: task?.dueDay != nil)
    _dueDate = State(initialValue: task?.dueDay?.date ?? .now)
    _everyKM = State(initialValue: task?.everyKM.map(String.init) ?? "")
    _everyMonths = State(initialValue: task?.everyMonths.map(String.init) ?? "")
  }

  private static func unused(_ bike: MaintenanceBike) -> [MaintenanceTask.Kind] {
    MaintenanceTask.Kind.allCases.filter { kind in !bike.tasks.contains { $0.kind == kind } }
  }

  var body: some View {
    Form {
      Section(bike.name) {
        if task == nil {
          Picker("Wartung", selection: $kind) {
            ForEach(Self.unused(bike), id: \.self) { Text($0.title).tag($0) }
          }
          .accessibilityIdentifier("maintenance.kind")
        }
        LabeledContent("Kilometerstand", value: "\(bike.kilometers) km")
        if let day = task?.doneDay, let km = task?.doneKM {
          Text("Zuletzt erledigt am \(day.label) bei \(km) km")
        }
      }
      Section {
        TextField("Fällig bei km", text: $dueKM)
          .keyboardType(.numberPad).accessibilityIdentifier("maintenance.dueKM")
        Toggle("Fällig am Datum", isOn: $hasDate)
          .accessibilityIdentifier("maintenance.hasDate")
        if hasDate {
          DatePicker("Datum", selection: $dueDate, displayedComponents: .date)
        }
      } header: {
        Text("Nächste Wartung")
      } footer: {
        Text(
          "Gib den Kilometerstand, den Termin oder beides an. Der zuerst erreichte Wert entscheidet. Verwende die Angaben aus deinen Fahrzeugunterlagen."
        )
      }

      if !dueKM.isEmpty || hasDate {
        Section {
          if !dueKM.isEmpty {
            TextField("Alle … km", text: $everyKM)
              .keyboardType(.numberPad).accessibilityIdentifier("maintenance.everyKM")
          }
          if hasDate {
            TextField("Alle … Monate", text: $everyMonths)
              .keyboardType(.numberPad).accessibilityIdentifier("maintenance.everyMonths")
          }
        } header: {
          Text("Wiederholung · optional")
        } footer: {
          Text(
            "Nach dem Erledigen zählen die Intervalle ab dem angezeigten Kilometerstand und dem heutigen Datum. Leere Felder bleiben einmalig."
          )
        }
      }

      if let error { Text(error).foregroundStyle(.red) }
      Button("Speichern") { save() }.accessibilityIdentifier("maintenance.saveTask")
      if let task {
        if task.status(at: bike.kilometers) != .done {
          Button("Heute als erledigt markieren", systemImage: "checkmark.circle") {
            confirmDone = true
          }
          .accessibilityIdentifier("maintenance.complete")
          .disabled(hasChanges)
          .confirmationDialog(
            "\(task.kind.title) bei \(bike.kilometers) km als erledigt markieren?",
            isPresented: $confirmDone, titleVisibility: .visible
          ) {
            Button("Erledigt") { update(task.completed(at: bike.kilometers), completed: true) }
          }
        }
        Button("Wartung löschen", role: .destructive) { confirmDelete = true }
          .confirmationDialog(
            "\(task.kind.title) löschen?", isPresented: $confirmDelete, titleVisibility: .visible
          ) {
            Button("Löschen", role: .destructive) { update(nil) }
          }
      }
    }
    .navigationTitle(task?.kind.title ?? "Neue Wartung")
    .navigationBarTitleDisplayMode(.inline)
    .scrollDismissesKeyboard(.interactively)
  }

  private var hasChanges: Bool {
    dueKM != (task?.dueKM.map(String.init) ?? "")
      || (hasDate ? MaintenanceDay(dueDate) : nil) != task?.dueDay
      || everyKM != (task?.everyKM.map(String.init) ?? "")
      || everyMonths != (task?.everyMonths.map(String.init) ?? "")
  }

  private func save() {
    var value = task ?? MaintenanceTask(kind: kind)
    value.dueKM = Int(dueKM)
    value.dueDay = hasDate ? MaintenanceDay(dueDate) : nil
    value.everyKM = dueKM.isEmpty ? nil : Int(everyKM)
    value.everyMonths = hasDate ? Int(everyMonths) : nil
    guard !dueKM.isEmpty || hasDate else {
      error = "Gib einen Kilometerstand oder ein Datum an."
      return
    }
    guard dueKM.isEmpty || value.dueKM != nil,
      dueKM.isEmpty || everyKM.isEmpty || value.everyKM != nil,
      !hasDate || everyMonths.isEmpty || value.everyMonths != nil,
      value.isValid
    else {
      error = "Prüfe Kilometerstand und Intervalle. Wiederholungen brauchen positive ganze Zahlen."
      return
    }
    update(value)
  }

  private func update(_ value: MaintenanceTask?, completed: Bool = false) {
    guard store.bikes.contains(bike) else {
      error = MaintenanceStore.Failure.changed.localizedDescription
      return
    }
    var changed = bike
    if completed, let value, let record = ServiceRecord(task: value) {
      changed.history = (changed.history ?? []) + [record]
    }
    if let value { changed.set(value) } else { changed.tasks.removeAll { $0.kind == kind } }
    do {
      try store.save(changed)
      dismiss()
    } catch { self.error = error.localizedDescription }
  }
}
