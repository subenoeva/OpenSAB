import Foundation
import SwiftUI
import UniformTypeIdentifiers

struct ServiceRecord: Identifiable, Codable, Equatable {
  let id: UUID
  let kind: MaintenanceTask.Kind
  let date: MaintenanceDay
  let kilometers: Int
  var cents: Int?
  var reference: String?
  var receiptID: UUID?

  var isValid: Bool {
    date.date != nil && MaintenanceBike.range.contains(kilometers)
      && (0...99_999_999).contains(cents ?? 0)
      && (reference ?? "").count <= 128
      && (reference ?? "").rangeOfCharacter(from: .controlCharacters) == nil
  }

  init?(task: MaintenanceTask) {
    guard let day = task.doneDay, let km = task.doneKM else { return nil }
    id = UUID()
    kind = task.kind
    date = day
    kilometers = km
  }

  static func cost(_ text: String) throws -> Int? {
    let cleaned = text.trimmingCharacters(in: .whitespaces)
    guard !cleaned.isEmpty else { return nil }
    let parts = cleaned.replacingOccurrences(of: ",", with: ".").components(separatedBy: ".")
    guard parts.count <= 2, !parts.contains(where: { $0.isEmpty }),
      parts.allSatisfy({ $0.allSatisfy { $0.isASCII && $0.isNumber } }),
      let whole = Int(parts[0]), whole <= 999_999,
      parts.count == 1 || parts[1].count <= 2
    else { throw Issue.invalid }
    let decimals = parts.count == 1 ? "" : parts[1]
    guard let fraction = Int((decimals + "00").prefix(2)) else { throw Issue.invalid }
    return whole * 100 + fraction
  }

  enum Issue: LocalizedError {
    case invalid
    var errorDescription: String? {
      "Gib einen Eurobetrag bis 999.999,99 ohne Tausendertrennzeichen und maximal 128 Zeichen als Belegnotiz ein."
    }
  }
}

struct ServiceHistoryView: View {
  let store: MaintenanceStore
  let bikeID: UUID
  @State private var removing: ServiceRecord?
  @State private var error: String?

  var body: some View {
    List {
      if let bike = store.bikes.first(where: { $0.id == bikeID }), let records = bike.history,
        !records.isEmpty
      {
        let costs = records.compactMap(\.cents)
        Section {
          LabeledContent(
            "Erfasste Kosten",
            value: (Decimal(costs.reduce(0, +)) / 100).formatted(.currency(code: "EUR")))
          Text("\(costs.count) von \(records.count) Einträgen mit Betrag").foregroundStyle(
            .secondary)
        } header: {
          Text(bike.name)
        }
        Section {
          ForEach(records.reversed()) { record in
            NavigationLink {
              ServiceEditor(store: store, bike: bike, record: record)
            } label: {
              VStack(alignment: .leading, spacing: 5) {
                Text(record.kind.title).font(.headline)
                Text("\(record.date.label) · \(record.kilometers) km")
                if let cents = record.cents {
                  Text(Decimal(cents) / 100, format: .currency(code: "EUR"))
                }
                if let ref = record.reference { Text(ref).foregroundStyle(.secondary).lineLimit(2) }
                if record.receiptID != nil {
                  Label("Beleg", systemImage: "paperclip").font(.caption)
                }
              }
            }
            .swipeActions {
              Button("Löschen", role: .destructive) { removing = record }
            }
          }
        } header: {
          Text("Erledigte Wartungen")
        } footer: {
          Text(
            "Tippe auf einen Eintrag, um Kosten, Notiz oder Beleg zu ergänzen. Löschen entfernt den Eintrag mit Beleg. Termine und Kilometerstand bleiben erhalten."
          )
        }
        .confirmationDialog(
          "Verlaufseintrag mit Beleg löschen?",
          isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
          titleVisibility: .visible, presenting: removing
        ) { record in
          Button("Löschen", role: .destructive) {
            do {
              guard store.bikes.contains(bike) else { throw MaintenanceStore.Failure.changed }
              var changed = bike
              changed.history?.removeAll { $0.id == record.id }
              try store.save(changed)
            } catch { self.error = error.localizedDescription }
          }
        }
      } else {
        ContentUnavailableView(
          "Noch kein Verlauf", systemImage: "wrench.and.screwdriver",
          description: Text("Ab jetzt erscheint jede als erledigt markierte Wartung hier."))
      }
      if let error { Text(error).foregroundStyle(.red) }
    }
    .navigationTitle("Wartungsverlauf")
  }
}

private struct ServiceEditor: View {
  let store: MaintenanceStore
  let bike: MaintenanceBike
  let record: ServiceRecord
  @Environment(\.dismiss) private var dismiss
  @State private var cost: String
  @State private var reference: String
  @State private var error: String?
  @State private var choosing = false
  @State private var clearReceipt = false
  @State private var replacement: ServiceReceipt?
  @State private var existing: ServiceReceipt?
  @State private var incoming: URL?
  @State private var busy = false
  @State private var receiptError: String?

  init(store: MaintenanceStore, bike: MaintenanceBike, record: ServiceRecord) {
    self.store = store
    self.bike = bike
    self.record = record
    _cost = State(
      initialValue: record.cents.map { String(format: "%d,%02d", $0 / 100, $0 % 100) } ?? "")
    _reference = State(initialValue: record.reference ?? "")
  }

  var body: some View {
    Form {
      Section {
        LabeledContent("Datum", value: record.date.label)
        LabeledContent("Kilometerstand", value: "\(record.kilometers) km")
      }
      Section {
        TextField("Kosten in Euro", text: $cost).keyboardType(.decimalPad)
        TextField("Belegnummer oder Notiz", text: $reference)
      } footer: {
        Text(
          "Optional. Der Verlauf bleibt auf dem iPhone und ist von der ZIP-Sicherung ausgenommen.")
      }
      receiptSection
      if let error { Text(error).foregroundStyle(.red) }
      Button("Speichern") {
        do {
          var updated = record
          updated.cents = try ServiceRecord.cost(cost)
          let note = reference.trimmingCharacters(in: .whitespacesAndNewlines)
          updated.reference = note.isEmpty ? nil : note
          guard updated.isValid else { throw ServiceRecord.Issue.invalid }
          if clearReceipt { updated.receiptID = nil }
          try store.editService(bike: bike, record: updated, replacement: replacement)
          dismiss()
        } catch { self.error = error.localizedDescription }
      }.disabled(busy)
    }
    .navigationTitle(record.kind.title)
    .fileImporter(isPresented: $choosing, allowedContentTypes: [.jpeg, .png, .pdf]) { result in
      switch result {
      case .success(let url):
        busy = true
        incoming = url
      case .failure:
        receiptError = ServiceReceipt.Issue.read.localizedDescription
      }
    }
    .task(id: incoming) {
      let importing = incoming != nil
      guard let url = incoming ?? record.receiptID.map(store.receipts.file),
        importing || (existing == nil && replacement == nil && !clearReceipt)
      else { return }
      busy = true
      defer {
        if !Task.isCancelled {
          busy = false
          incoming = nil
        }
      }
      do {
        let document = try await ServiceReceiptReader().load(url, importing: importing)
        try Task.checkCancellation()
        if importing {
          replacement = document
          clearReceipt = false
        } else {
          existing = document
        }
        receiptError = nil
      } catch {
        guard !Task.isCancelled else { return }
        receiptError = (error as? ServiceReceipt.Issue ?? .read).localizedDescription
      }
    }
  }

  private var receiptSection: some View {
    Section {
      if busy { ProgressView("Beleg wird gelesen …") }
      if let document = replacement ?? existing, !clearReceipt {
        NavigationLink {
          ReceiptPages(document: document)
        } label: {
          Label(
            "Beleg ansehen (\(document.pages.count) S.)", systemImage: "doc.text.magnifyingglass")
        }
      }
      Button(
        record.receiptID == nil && replacement == nil ? "Beleg hinzufügen" : "Beleg ersetzen",
        systemImage: "paperclip"
      ) {
        choosing = true
      }.disabled(busy).accessibilityIdentifier("maintenance.attach")
      if !clearReceipt && (record.receiptID != nil || replacement != nil) {
        Button("Beleg entfernen", role: .destructive) {
          replacement = nil
          clearReceipt = record.receiptID != nil
          receiptError = nil
        }.disabled(busy)
      }
      if clearReceipt {
        Text("Beim Speichern wird die lokale Belegkopie gelöscht.")
        Button("Entfernen widerrufen") { clearReceipt = false }.disabled(busy)
      }
      if let receiptError { Text(receiptError).foregroundStyle(.red) }
    } header: {
      Text("Beleg")
    } footer: {
      Text(
        "Bis 10 MB als JPEG, PNG oder PDF mit maximal fünf Seiten. OpenSAB speichert eine verkleinerte Bildkopie lokal. Bewahre das Original separat auf. Änderungen gelten erst nach dem Speichern."
      )
    }

  }
}

private struct ReceiptPages: View {
  let document: ServiceReceipt
  @State private var enlarged = false

  var body: some View {
    GeometryReader { proxy in
      ScrollView([.vertical, .horizontal]) {
        LazyVStack {
          ForEach(document.pages.indices, id: \.self) { index in
            if let image = UIImage(data: document.pages[index]) {
              Image(uiImage: image).resizable().scaledToFit()
                .accessibilityLabel("Seite \(index + 1)")
            } else {
              Text("Seite nicht lesbar")
            }
          }
        }
        .frame(width: proxy.size.width * (enlarged ? 2 : 1))
      }
    }
    .navigationTitle("Beleg")
    .toolbar {
      Button(
        enlarged ? "Verkleinern" : "Vergrößern",
        systemImage: enlarged ? "minus.magnifyingglass" : "plus.magnifyingglass"
      ) {
        enlarged.toggle()
      }
    }
  }
}
