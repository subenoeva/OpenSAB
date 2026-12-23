import SABProtocol
import SwiftUI

struct CockpitPreview: View {
  @State private var menu = CockpitMenu()
  @Environment(\.dynamicTypeSize) private var typeSize

  private var accent: Color {
    switch menu.focus {
    case .weather: .cyan
    case .navigation: .mint
    case .music: .orange
    }
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 20) {
        screen
        controls
        if let text = menu.announcement {
          Label(text, systemImage: "text.quote").font(.body)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityLabel("Beispielansage. \(text)")
        }
        if let label = menu.nextExample {
          Button(label, systemImage: "forward.end") { menu.advanceExample() }
            .buttonStyle(.bordered).controlSize(.large)
        }
        Text(
          "Offline mit Beispieldaten. Ansagen erscheinen als Text. Musik und Lautstärke ändern sich nur in der Vorschau."
        )
        .font(.footnote).foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, alignment: .leading)
      }
      .padding(20).frame(maxWidth: 560).frame(maxWidth: .infinity)
    }
    .background(Color(uiColor: .systemGroupedBackground))
    .navigationTitle("Cockpit-Vorschau").navigationBarTitleDisplayMode(.inline)
  }

  private var screen: some View {
    let sample = menu.sample
    return VStack(spacing: 16) {
      HStack {
        Text(menu.isOpen ? menu.focus.rawValue : "Hauptmenü")
        Spacer()
        Text("DEMO").tracking(1)
      }.font(.subheadline.bold()).foregroundStyle(accent)
      Image(systemName: sample.symbol).font(.system(size: 44, weight: .medium))
        .foregroundStyle(accent).frame(minHeight: 55).accessibilityHidden(true)
      VStack(spacing: 6) {
        Text(sample.title).font(.system(.largeTitle, design: .rounded, weight: .bold))
          .accessibilityIdentifier("cockpit.title")
        Text(sample.subtitle).font(.subheadline).foregroundStyle(.white.opacity(0.85))
      }.multilineTextAlignment(.center)
      if menu.isOpen {
        HStack(spacing: 5) {
          Image(systemName: menu.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
          ForEach(0..<10, id: \.self) { i in
            Capsule().fill(i < menu.volume ? accent : .white.opacity(0.25)).frame(height: 6)
          }
        }.accessibilityElement(children: .ignore)
          .accessibilityLabel("Lautstärke").accessibilityValue("\(menu.volume) von 10")
      } else {
        HStack(spacing: 7) {
          ForEach(CockpitMenu.Feature.allCases, id: \.self) { feature in
            Capsule().fill(feature == menu.focus ? accent : .white.opacity(0.25))
              .frame(width: feature == menu.focus ? 28 : 9, height: 9)
          }
        }.accessibilityHidden(true)
      }
    }
    .padding(22).foregroundStyle(.white)
    .background(
      LinearGradient(
        colors: [
          Color(red: 0.11, green: 0.18, blue: 0.25), Color(red: 0.035, green: 0.06, blue: 0.10),
        ],
        startPoint: .topLeading, endPoint: .bottomTrailing),
      in: RoundedRectangle(cornerRadius: 26))
  }

  @ViewBuilder private var controls: some View {
    if typeSize.isAccessibilitySize {
      VStack(spacing: 10) {
        key(.previous, "chevron.up")
        key(.next, "chevron.down")
        key(.back, "chevron.left")
        key(.select, "chevron.right")
        key(.menu, "list.bullet")
      }
    } else {
      VStack(spacing: 8) {
        key(.previous, "chevron.up").frame(maxWidth: 220)
        HStack(spacing: 10) {
          key(.back, "chevron.left")
          key(.select, "chevron.right")
        }
        key(.next, "chevron.down").frame(maxWidth: 220)
        if menu.isOpen { key(.menu, "list.bullet").padding(.top, 6) }
      }
    }
  }

  @ViewBuilder private func key(_ input: Input, _ symbol: String) -> some View {
    if let label = menu.label(input) {
      Button {
        menu.press(input)
      } label: {
        Label(label, systemImage: symbol)
          .font(.headline).multilineTextAlignment(.center)
          .frame(maxWidth: .infinity, minHeight: 48)
          .padding(.horizontal, 6).padding(.vertical, 4)
          .foregroundStyle(input == .select ? Color.white : .primary)
          .background(
            input == .select
              ? Color(red: 0.04, green: 0.32, blue: 0.68)
              : Color(uiColor: .secondarySystemGroupedBackground),
            in: RoundedRectangle(cornerRadius: 18)
          )
          .contentShape(Rectangle())
      }.buttonStyle(.plain).disabled(!menu.canPress(input))
    }
  }
}
