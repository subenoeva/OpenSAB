import OpenSABKit
import SwiftUI

@main
struct OpenSABApp: App {
    var body: some Scene {
        WindowGroup {
            #if OPENSAB_STATIONARY && !targetEnvironment(simulator)
            StationaryView()
            #else
            PreviewView()
            #endif
        }
    }
}

// OpenSABKit delivers every callback on the main dispatcher. Detach when the
// view goes away so Kotlin no longer owns this Swift object.
@MainActor @Observable
final class PreviewModel: NSObject, @preconcurrency PreviewObserver {
    let session = SessionPreview()
    private(set) var state = PreviewState.stopped
    private(set) var menu: PreviewMenuPage?

    func attach() {
        session.observe(observer: self)
    }

    func detach() {
        session.observe(observer: nil)
        menu = nil
        session.stop()
    }

    func changed(state: PreviewState) {
        self.state = state
        menu = session.menu
    }

    func press(_ button: PreviewButton, on drawing: PreviewMenuPage) {
        // The rendered instance guards against a touch delivered after a redraw.
        if session.pressMenu(page: drawing, button: button) {
            menu = session.menu
        }
    }

    var status: LocalizedStringKey {
        switch state {
        case .stopped: "Simulation stopped"
        case .starting: "Starting simulation…"
        case .honda: "Honda menu"
        case .display: "OpenSAB display"
        case .stopping: "Stopping simulation…"
        default: "Simulation unavailable"
        }
    }
}

private struct PreviewView: View {
    @State private var model = PreviewModel()

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Text("Offline simulation")
                        .font(.headline)
                        .accessibilityIdentifier("demo.mode")
                    Text("This demo never connects to a motorcycle.")
                        .foregroundStyle(.secondary)
                    Text(model.status)
                        .font(.title2.bold())
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 24)
                        .background(.quaternary, in: RoundedRectangle(cornerRadius: 20))
                        .accessibilityIdentifier("demo.state")

                    if model.state == .stopped {
                        Button("Start simulation") { model.session.start() }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("demo.start")
                        NavigationLink("Simulate Bluetooth inspection") { InspectionView() }
                            .buttonStyle(.bordered)
                            .accessibilityIdentifier("demo.inspection")
                        #if DEBUG && targetEnvironment(simulator)
                        NavigationLink("Simulate shared session") { SessionLabView() }
                            .buttonStyle(.bordered)
                            .accessibilityIdentifier("demo.session")
                        #endif
                    } else {
                        if model.state == .honda {
                            Button("Show OpenSAB") { model.session.grant() }
                                .buttonStyle(.borderedProminent)
                                .accessibilityIdentifier("demo.grant")
                        } else if model.state == .display {
                            Button("Return to Honda") { model.session.releaseScreen() }
                                .buttonStyle(.borderedProminent)
                                .accessibilityIdentifier("demo.release")
                        }
                        Button("Stop simulation") { model.session.stop() }
                            .buttonStyle(.bordered)
                            .disabled(model.state == .stopping)
                            .accessibilityIdentifier("demo.stop")
                        if let drawing = model.menu {
                            PreviewMenuView(page: drawing) { model.press($0, on: drawing) }
                        }
                    }
                }
                .controlSize(.large)
                .multilineTextAlignment(.center)
                .padding()
            }
            .navigationTitle("OpenSAB")
        }
        .onAppear { model.attach() }
        .onDisappear { model.detach() }
    }
}
