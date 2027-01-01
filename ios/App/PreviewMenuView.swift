import OpenSABKit
import SwiftUI

/// The simulation can only move between local cards. KMP owns selection and screen access.
struct PreviewMenuView: View {
    let page: PreviewMenuPage
    let press: (PreviewButton) -> Void

    private var title: LocalizedStringKey {
        switch page.entry {
        case .weather: "Weather"
        case .navigation: "Navigation"
        case .call: "Phone"
        case .message: "Messages"
        case .music: "Music"
        case .volume: "Volume"
        case .ride: "Ride"
        default: "Simulation unavailable"
        }
    }

    private var sample: LocalizedStringKey {
        switch page.entry {
        case .weather: "Sample forecast · Sunny, 18 °C"
        case .navigation: "Sample route · Turn left in 200 m"
        case .call: "Preview only. Calls are disabled."
        case .music: "Preview only. Nothing is playing in the demo."
        case .volume: "Preview only. Device volume stays unchanged."
        case .ride: "Sample ride · 24 km in 32 min"
        default: "Simulation unavailable"
        }
    }

    var body: some View {
        VStack(spacing: 12) {
            Text("Simulated D-pad")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Text(title)
                .font(.title2.bold())
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("demo.menu.title")
            if page.detail {
                Text(sample)
                    .accessibilityIdentifier("demo.menu.detail")
                Button("Back to menu") { press(.back) }
                    .accessibilityIdentifier("demo.menu.back")
            } else {
                if !page.canOpen {
                    Text("No messages in the demo.")
                        .foregroundStyle(.secondary)
                }
                HStack(spacing: 16) {
                    Button("Previous page", systemImage: "chevron.up") { press(.previous) }
                        .disabled(!page.canMoveUp)
                        .accessibilityIdentifier("demo.menu.previous")
                    Button("Next page", systemImage: "chevron.down") { press(.next) }
                        .disabled(!page.canMoveDown)
                        .accessibilityIdentifier("demo.menu.next")
                }
                .labelStyle(.iconOnly)
                Button("Open preview") { press(.select) }
                    .disabled(!page.canOpen)
                    .accessibilityIdentifier("demo.menu.open")
            }
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
        .frame(maxWidth: .infinity)
        .padding()
        .background(.quaternary, in: RoundedRectangle(cornerRadius: 20))
    }
}
