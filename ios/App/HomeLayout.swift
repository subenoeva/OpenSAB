import SwiftUI

struct HomeLayout: Equatable {
  enum Item: String, CaseIterable, Identifiable {
    case tours, recording, music, weather, service, home, contacts, history, lab
    var id: String { rawValue }
    var name: String {
      switch self {
      case .tours: "Tour vorbereiten"
      case .recording: "Fahrt aufzeichnen"
      case .music: "Musik"
      case .weather: "Wetter"
      case .service: "Wartung"
      case .home: "Nach Hause"
      case .contacts: "Telefon & Nachrichten"
      case .history: "Sitzungsverlauf"
      case .lab: "Cockpit-Labor"
      }
    }
  }

  static let standard: [Item] = [.tours, .recording, .music, .weather, .service]
  private(set) var items: [Item]
  var stored: String { items.map(\.rawValue).joined(separator: ",") }
  var remaining: [Item] { Item.allCases.filter { !items.contains($0) } }

  init(stored: String = "") {
    let keys = stored.components(separatedBy: ",")
    let values = keys.compactMap(Item.init(rawValue:))
    items = values.count != keys.count || Set(values).count != values.count ? Self.standard : values
  }
  func visible(recordingNeedsAttention: Bool) -> [Item] {
    guard recordingNeedsAttention else { return items }
    return [.recording] + items.filter { $0 != .recording }
  }
  mutating func remove(_ item: Item) { if items.count > 1 { items.removeAll { $0 == item } } }
  mutating func add(_ item: Item) { if !items.contains(item) { items.append(item) } }
  mutating func move(from offsets: IndexSet, to target: Int) { items.move(fromOffsets: offsets, toOffset: target) }
}

struct HomeEditor: View {
  @Binding var saved: String
  private var layout: HomeLayout { HomeLayout(stored: saved) }

  var body: some View {
    List {
      Section {
        ForEach(layout.items) { item in
          Button {
            var next = layout
            next.remove(item)
            saved = next.stored
          } label: { Label(item.name, systemImage: "minus.circle.fill").tint(.red) }
          .disabled(layout.items.count == 1)
          .accessibilityLabel("Ausblenden, " + item.name)
          .accessibilityIdentifier("home.remove." + item.id)
        }
        .onMove { offsets, target in
          var next = layout
          next.move(from: offsets, to: target)
          saved = next.stored
        }
      } header: { Text("Schnellzugriff") } footer: {
        Text("Ziehe die Griffe zum Sortieren. Die Verbindung bleibt oben. Du kannst alle Funktionen auch über die Tabs erreichen.")
      }
      if !layout.remaining.isEmpty {
        Section("Hinzufügen") {
          ForEach(layout.remaining) { item in
            Button(item.name, systemImage: "plus.circle.fill") {
              var next = layout
              next.add(item)
              saved = next.stored
            }.accessibilityIdentifier("home.add." + item.id)
          }
        }
      }
      Button("Standard wiederherstellen") { saved = "" }.disabled(layout.items == HomeLayout.standard)
        .accessibilityIdentifier("home.reset")
    }
    .environment(\.editMode, .constant(.active))
    .navigationTitle("Übersicht anpassen")
    .navigationBarTitleDisplayMode(.inline)
  }
}
