import SABProtocol
import SABReceipt
import SABSession
import SwiftUI

struct ClusterChoice: View {
  let radio: BluetoothController
  @State private var editing = false
  @State private var layout = ClusterLayout.load()

  var body: some View {
    Toggle(isOn: Binding(get: { radio.clusterEnabled }, set: radio.chooseCluster)) {
      VStack(alignment: .leading, spacing: 4) {
        Text("Cockpit-Menü im Stand")
        Text(
          "Zeigt freigegebene Hinweise zu Route, Wetter oder Musik am Motorrad. Nur für diese Sitzung."
        )
        .font(.footnote).foregroundStyle(.secondary)
      }
    }
    .disabled(!radio.canStart)
    .accessibilityIdentifier("cluster.enabled")
    if radio.canStart {
      Button {
        editing = true
      } label: {
        VStack(alignment: .leading, spacing: 4) {
          Label("Seiten anpassen", systemImage: "list.bullet")
          Text(layout.visible.map { $0.item.label }.joined(separator: " · "))
            .font(.footnote).foregroundStyle(.secondary)
        }
      }
      .accessibilityIdentifier("cluster.settings")
      .onAppear { layout = .load() }
      .sheet(isPresented: $editing) {
        ClusterLayoutEditor { layout = $0 }
      }
      NavigationLink {
        ClusterPreview()
      } label: {
        Label("Menü offline ausprobieren", systemImage: "display")
      }
      .accessibilityIdentifier("cluster.preview")
    }
  }
}

struct ClusterControls: View {
  let radio: BluetoothController

  var body: some View {
    if let display = radio.cluster {
      ClusterPanel(display: display, session: radio.session)
    }
  }
}

private struct ClusterPanel: View {
  let display: ClusterDisplay
  let session: Session

  var body: some View {
    Section {
      if let receipt = display.confirmed, let page = receipt.stand {
        VStack(alignment: .leading, spacing: 5) {
          HStack {
            Text(verbatim: page.header).font(.subheadline).foregroundStyle(.secondary)
            Spacer()
            if display.page == nil {
              ProgressView().controlSize(.small).accessibilityLabel("Anzeige wird aktualisiert")
            }
          }
          Text(verbatim: page.text).font(.title3.bold())
            .accessibilityIdentifier("cluster.text")
        }
        HStack {
          if display.layout.visible.count > 1 {
            control("Vorherige Seite", "chevron.up", .previous, receipt)
          }
          Spacer()
          control(
            page.opened ? "Zurück" : "Öffnen", page.opened ? "arrow.uturn.left" : "checkmark",
            page.opened ? .back : .select, receipt, showText: true)
          Spacer()
          if display.layout.visible.count > 1 {
            control("Nächste Seite", "chevron.down", .next, receipt)
          }
        }
        .disabled(display.page !== receipt)
        .buttonStyle(.bordered)
        .controlSize(.large)
      } else {
        switch session.phase {
        case .running: Text("Warte auf Bestätigung der Anzeige")
        case .returned: Text("Honda-Menü aktiv. Am Lenker wieder zu RoadSync wechseln.")
        case .failed: Text("Sitzung fehlgeschlagen")
        default: Text("Warte auf Displayfreigabe")
        }
      }
    } header: {
      Text("Cockpit-Spiegel")
    } footer: {
      Text(
        display.layout.visible.count > 1
          ? "Oben und unten blättern. Mit Auswahl öffnen und mit Zurück zum Menü wechseln. Der Spiegel zeigt die zuletzt bestätigte Textseite."
          : "Eine Seite ist aktiv. Mit Auswahl öffnen und mit Zurück zum Menü wechseln."
      )
    }
  }

  private func control(
    _ title: String, _ symbol: String, _ input: Input, _ receipt: PageConfirmation,
    showText: Bool = false
  ) -> some View {
    Button {
      display.projection.pressStand(input, on: receipt)
    } label: {
      if showText {
        Text(title)
      } else {
        Image(systemName: symbol).accessibilityLabel(title)
      }
    }
    .accessibilityIdentifier("cluster." + input.name)
  }
}

/// Exercise the same projection, throttle, grants and receipts without a BLE manager.
@MainActor private final class ClusterExercise {
  let bike = SimulatedBTU()
  let session: Session
  let display: ClusterDisplay

  init(layout: ClusterLayout = .load()) {
    let feed = ClusterFeed()
    feed.navigation = "In 300 m rechts"
    feed.weather = "Sonnig 18 C"
    feed.music = "Beispieltitel"
    display = ClusterDisplay(feed: feed, layout: layout)
    session = Session(simulation: true, projection: display.projection)
  }

  func start() {
    guard !session.active else { return }
    session.begin(bike, profile: bike.profile, vault: bike.vault)
  }
}

struct ClusterPreview: View {
  @State private var test = ClusterExercise()
  @State private var editing = false

  var body: some View {
    List {
      Section {
        Label("Simulation mit Beispieldaten", systemImage: "display")
        Text("Das virtuelle Cockpit läuft ohne Bluetooth. Es wird nichts ans Motorrad gesendet.")
          .font(.footnote).foregroundStyle(.secondary)
      }
      ClusterPanel(display: test.display, session: test.session)
      Section("Virtueller Lenker") {
        if test.session.phase == .returned {
          Button("RoadSync öffnen") { test.bike.input(.grant) }
        } else {
          Button("Zum Honda-Menü") { test.bike.input(.honda) }
            .disabled(test.session.phase != .running)
        }
      }
    }
    .navigationTitle("Menü testen")
    .navigationBarTitleDisplayMode(.inline)
    .toolbar {
      ToolbarItem(placement: .topBarTrailing) {
        Button("Seiten anpassen", systemImage: "list.bullet") { editing = true }
          .accessibilityIdentifier("cluster.edit")
      }
    }
    .sheet(isPresented: $editing) {
      ClusterLayoutEditor { layout in
        guard test.display.layout != layout else { return }
        test.session.stop()
        let replacement = ClusterExercise(layout: layout)
        test = replacement
        replacement.start()
      }
    }
    .onAppear {
      let layout = ClusterLayout.load()
      if test.display.layout != layout {
        test.session.stop()
        test = ClusterExercise(layout: layout)
      }
      test.start()
    }
    .onDisappear { test.session.stop() }
  }
}
