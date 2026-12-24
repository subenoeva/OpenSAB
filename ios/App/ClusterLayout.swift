import SABReceipt
import SwiftUI

/// Separate from the demo menu. Only entries supported by the real text display belong here.
struct ClusterLayout: Equatable {
  enum Page: String, CaseIterable, Identifiable {
    case navigation, weather, music
    var id: String { rawValue }
    var item: StandItem {
      switch self {
      case .navigation: .navigation
      case .weather: .weather
      case .music: .music
      }
    }
    var symbol: String {
      switch self {
      case .navigation: "location.north.fill"
      case .weather: "cloud.sun.fill"
      case .music: "music.note"
      }
    }
  }

  private static let key = "cluster.pages.v1"
  private(set) var order = Page.allCases
  private(set) var hidden: Set<Page> = []
  var visible: [Page] { order.filter { !hidden.contains($0) } }

  /// Parse only stable identifiers. Ignore duplicates and unknown entries. Keep absent pages
  /// off when a usable subset can be restored. An unusable preference restores the default.
  init(stored: String = "") {
    guard !stored.isEmpty, stored.utf8.count <= 256 else { return }
    var parsed: [Page] = []
    var off: Set<Page> = []
    for token in stored.split(separator: ",") {
      let disabled = token.first == "-"
      guard let page = Page(rawValue: String(token.dropFirst(disabled ? 1 : 0))),
        !parsed.contains(page)
      else { continue }
      parsed.append(page)
      if disabled { off.insert(page) }
    }
    guard parsed.count > off.count else { return }
    for page in Page.allCases where !parsed.contains(page) {
      parsed.append(page)
      off.insert(page)
    }
    order = parsed
    hidden = off
  }

  var stored: String {
    order.map { (hidden.contains($0) ? "-" : "") + $0.rawValue }.joined(separator: ",")
  }

  static func load(from preferences: UserDefaults = AppData.preferences) -> Self {
    Self(stored: preferences.string(forKey: key) ?? "")
  }

  func save(to preferences: UserDefaults = AppData.preferences) {
    preferences.set(stored, forKey: Self.key)
  }

  mutating func set(_ page: Page, shown: Bool) {
    if shown { hidden.remove(page) } else if visible.count > 1 { hidden.insert(page) }
  }

  mutating func move(from offsets: IndexSet, to position: Int) {
    guard offsets.allSatisfy(order.indices.contains), (0...order.count).contains(position) else {
      return
    }
    order.move(fromOffsets: offsets, toOffset: position)
  }
}

struct ClusterLayoutEditor: View {
  let onSave: (ClusterLayout) -> Void
  @State private var draft = ClusterLayout.load()
  @State private var profiles = ClusterProfiles()
  @State private var original: ClusterProfiles?
  @State private var error: String?
  private let store = ClusterProfileStore()
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        Section {
          ForEach(draft.order) { page in
            Toggle(
              isOn: Binding(
                get: { !draft.hidden.contains(page) },
                set: { draft.set(page, shown: $0) })
            ) {
              Label(page.item.label, systemImage: page.symbol)
            }
            .disabled(draft.visible == [page])
            .accessibilityIdentifier("cluster.layout." + page.id)
          }.onMove { draft.move(from: $0, to: $1) }
        } header: {
          Text("Seiten im Standtest")
        } footer: {
          Text(
            "Ziehe die Seiten in die gewünschte Reihenfolge. Die erste sichtbare Seite öffnet sich beim Start. Mindestens eine bleibt aktiv."
          )
        }
        Section {
          Button("Standard wiederherstellen") { draft = ClusterLayout() }
            .accessibilityIdentifier("cluster.layout.reset")
        } footer: {
          Text(
            "Die Auswahl gilt für die Vorschau und den nächsten Standtest. Du gibst Inhalte wie Wetter oder Musik weiterhin einzeln frei."
          )
        }
        if original != nil {
          ClusterProfileSection(draft: $draft, profiles: $profiles)
            .environment(\.editMode, .constant(.inactive))
        } else {
          Section {
            Text("Profile momentan nicht lesbar. Die Seitenauswahl bleibt verfügbar.")
              .foregroundStyle(.secondary)
          }
        }
      }
      .environment(\.editMode, .constant(.active))
      .onAppear {
        guard original == nil, let saved = try? store.load() else { return }
        original = saved
        profiles = saved
      }
      .alert(
        "Profile nicht gespeichert",
        isPresented: Binding(
          get: { error != nil }, set: { if !$0 { error = nil } })
      ) {
        Button("OK") { error = nil }
      } message: {
        Text(error ?? "")
      }
      .navigationTitle("Cockpit-Seiten")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Abbrechen") { dismiss() }.accessibilityIdentifier("cluster.layout.cancel")
        }
        ToolbarItem(placement: .confirmationAction) {
          Button("Sichern") {
            if let original, profiles != original {
              do {
                try store.save(profiles, replacing: original)
              } catch {
                self.error = error.localizedDescription
                return
              }
            }
            draft.save()
            onSave(draft)
            dismiss()
          }.accessibilityIdentifier("cluster.layout.save")
        }
      }
    }
  }
}
