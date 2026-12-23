import SABReceipt
import SwiftUI

struct CockpitSample: Equatable, Sendable {
  let title: String
  let detail: String
  let speech: String

  var sample: DemoSample { DemoSample(title: title, detail: detail, speech: speech) }
}

enum CockpitItem: String, CaseIterable, Identifiable {
  case weather, navigation, music, volume, garage, sosTest
  var id: String { rawValue }
  var feature: DemoFeature {
    switch self {
    case .weather: .weather
    case .navigation: .navigation
    case .music: .music
    case .volume: .volume
    case .garage: .garage
    case .sosTest: .sosTest
    }
  }
  var symbol: String {
    switch self {
    case .weather: "cloud.sun.fill"
    case .navigation: "location.north.fill"
    case .music: "music.note"
    case .volume: "speaker.wave.2.fill"
    case .garage: "door.garage.closed"
    case .sosTest: "timer"
    }
  }
}

/// Save only stable keys. Preserve the position of entries while they are hidden.
struct CockpitLayout: Equatable {
  private(set) var order: [CockpitItem] = []
  private(set) var hidden: Set<CockpitItem> = []
  var visible: [CockpitItem] { order.filter { !hidden.contains($0) } }

  init(stored: String = "") {
    for token in stored.split(separator: ",") {
      let off = token.first == "-"
      guard let item = CockpitItem(rawValue: String(token.dropFirst(off ? 1 : 0))),
        !order.contains(item)
      else { continue }
      order.append(item)
      if off { hidden.insert(item) }
    }
    for item in CockpitItem.allCases where !order.contains(item) {
      order.append(item)
      if item == .garage || item == .sosTest { hidden.insert(item) }
    }
    if visible.isEmpty { hidden = [.garage, .sosTest] }
  }

  var stored: String {
    order.map { (hidden.contains($0) ? "-" : "") + $0.rawValue }.joined(separator: ",")
  }

  mutating func set(_ item: CockpitItem, shown: Bool) {
    if shown { hidden.remove(item) } else if visible.count > 1 { hidden.insert(item) }
  }

  mutating func move(from offsets: IndexSet, to position: Int) {
    order.move(fromOffsets: offsets, toOffset: position)
  }
}

struct CockpitSources: Equatable {
  var layout = CockpitLayout()
  var weather: [CockpitSample] = []
  var navigation: [CockpitSample] = []

  func configure(_ session: SabSession) {
    _ = session.configureCockpit(
      menu: layout.visible.map(\.feature),
      weather: weather.map(\.sample), navigation: navigation.map(\.sample))
  }
}

struct CockpitLayoutView: View {
  @Binding var layout: CockpitLayout

  var body: some View {
    List {
      Section {
        ForEach(layout.order) { item in
          Toggle(
            isOn: Binding(
              get: { !layout.hidden.contains(item) },
              set: { layout.set(item, shown: $0) })
          ) {
            Label(item.feature.label, systemImage: item.symbol)
          }
          .disabled(layout.visible == [item])
          .accessibilityIdentifier("layout." + item.id)
        }.onMove { layout.move(from: $0, to: $1) }
      } footer: {
        Text(
          "Ziehe die Einträge in die gewünschte Reihenfolge. Mindestens ein Eintrag bleibt sichtbar. Die Auswahl gilt für die KMP-Simulation und wird auf diesem iPhone gespeichert. Garage und SOS sind reine Tests. Sie öffnen kein Tor und senden keine Nachrichten."
        )
      }
      Button("Standard wiederherstellen") { layout = CockpitLayout() }
        .accessibilityIdentifier("layout.reset")
    }
    .environment(\.editMode, .constant(.active))
    .navigationTitle("Cockpit-Menü")
  }
}
