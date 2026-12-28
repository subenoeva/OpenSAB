#if OPENSAB_STATIONARY && !targetEnvironment(simulator)
import OpenSABKit
import SwiftUI

extension AppleSABTransport: PilotLink {
    func handOff() -> (any RecoverySession)? { takePairedSession() }
}

/// This entry point exists only in the separate stationary build. Never
/// substitute the simulator peer for an unavailable link or credential.
struct StationaryView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var pilot = StationaryPilot {
        guard let catalog = SABGATTCatalog.shared() else { return nil }
        return AppleSABTransport(catalog: catalog, access: .session)
    }
    @State private var confirming = false
    @State private var retried = false

    var body: some View {
        NavigationStack {
            Form {
                Text("Real Bluetooth. Keep the motorcycle stationary. Select only your own bike.")
                    .font(.headline)
                switch pilot.phase {
                case .idle:
                    Button("Scan for my motorcycle") {
                        retried = false
                        pilot.scan()
                    }
                case .scanning: ProgressView("Scanning for named motorcycles…")
                case .choosing(let choices):
                    Section("Select a motorcycle for service inspection") {
                        ForEach(choices) { choice in
                            Button { pilot.inspect(choice.id) } label: {
                                Text(verbatim: choice.name).privacySensitive()
                            }
                        }
                    }
                case .inspecting: ProgressView("Inspecting services…")
                case .profile(let profile):
                    profileSection(profile)
                case .failed(let reason):
                    Text(reason.message)
                case .session(let owner):
                    Text(label(owner.phase)).font(.title2)
                    if owner.phase == .hint && !retried {
                        Button("Request display again") { retried = owner.retryDisplay() }
                    }
                }
            }
            .navigationTitle("Stationary test")
            .safeAreaInset(edge: .bottom) {
                if case .idle = pilot.phase {
                    EmptyView()
                } else {
                    Button("End test", role: .destructive) {
                        confirming = false
                        pilot.stop()
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .padding()
                }
            }
        }
        .onChange(of: scenePhase) { _, next in
            if next == .background {
                confirming = false
                pilot.stop()
            }
        }
        .onDisappear { pilot.stop() }
    }

    private func profileSection(_ profile: SABProfile) -> some View {
        Section("Service inspection") {
            if !profile.missing.isEmpty {
                Text("Required channels missing: \(profile.missing.count)")
                ForEach(profile.missing, id: \.self) { channel in
                    Text(verbatim: channel.rawValue)
                }
            } else if profile.withResponse < 18 || profile.withoutResponse < 1 {
                Text("Write capacity is insufficient.")
            } else {
                Text("Services found. The motorcycle has not been verified yet.")
                Text("Only for an already paired CB650R with a credential available to this app.")
                Button("Review display test") { confirming = true }
                    .confirmationDialog("Run a real display test?", isPresented: $confirming,
                                        titleVisibility: .visible) {
                        Button("Verify and start display test") {
                            if scenePhase == .active { pilot.startDisplayTest() }
                        }
                        Button("Cancel", role: .cancel) {}
                    } message: {
                        Text("After verification and a profile check, OpenSAB sends button assignments and requests the display.")
                    }
            }
        }
    }

    private func label(_ phase: PilotState) -> LocalizedStringKey {
        switch phase {
        case .starting: "Preparing session…"
        case .verifying: "Verifying the selected motorcycle…"
        case .reading: "Checking the motorcycle profile…"
        case .subscribing: "Waiting for notification channels…"
        case .assigning: "Assigning controls…"
        case .waiting: "Waiting for display grant"
        case .hint: "Use the D-pad to select the smartphone menu on the motorcycle."
        case .honda: "Honda menu"
        case .drawing: "Waiting for page receipt"
        case .drawFailed: "Page not confirmed"
        case .pageA: "Test A acknowledged"
        case .pageB: "Test B acknowledged"
        case .missing: "No paired credential available to this app."
        case .locked: "Credential unavailable while locked. Unlock and start again."
        case .denied: "Credential access denied."
        case .stopping: "Stopping…"
        case .stopped: "Session ended"
        default: "Session unavailable. End this test and inspect again."
        }
    }
}

private extension SABLinkFailure {
    var message: LocalizedStringKey {
        switch self {
        case .denied: "Bluetooth access denied."
        case .unavailable: "Bluetooth unavailable or no named motorcycle found."
        case .ambiguous: "Ambiguous devices or services. Try with just your motorcycle nearby."
        case .timeout: "Inspection timed out."
        default: "Inspection failed. End the test and try again."
        }
    }
}
#endif
