import AppIntents

struct OpenToursIntent: AppIntent {
  static let title: LocalizedStringResource = "Touren öffnen"
  static var supportedModes: IntentModes { .foreground(.immediate) }

  @MainActor func perform() async throws -> some IntentResult {
    try HubRouter.shared.open(.tours)
    return .result()
  }
}

struct OpenGarageIntent: AppIntent {
  static let title: LocalizedStringResource = "Garage anzeigen"
  static var supportedModes: IntentModes { .foreground(.immediate) }

  @MainActor func perform() async throws -> some IntentResult {
    try HubRouter.shared.open(.garage)
    return .result()
  }
}

struct HubShortcuts: AppShortcutsProvider {
  static var appShortcuts: [AppShortcut] {
    AppShortcut(intent: OpenToursIntent(), phrases: ["Touren in \(.applicationName) öffnen"],
      shortTitle: "Touren öffnen", systemImageName: "map")
    AppShortcut(intent: OpenGarageIntent(), phrases: ["Garage in \(.applicationName) anzeigen"],
      shortTitle: "Garage anzeigen", systemImageName: "wrench.and.screwdriver")
  }
}
