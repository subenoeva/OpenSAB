import MapKit
import SwiftUI

struct HomeDestination: Codable, Equatable, Sendable {
  let name: String
  let latitude: Double
  let longitude: Double

  var valid: Bool {
    !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && name.count <= 200
      && GPXPoint(lat: latitude, lon: longitude).isValid
  }
  var coordinate: String { String(format: "%.5f, %.5f", latitude, longitude) }
}

struct HomeStore {
  enum Failure: Error { case invalid }
  var file = AppData.support.appending(path: "OpenSAB-Private/home.json")

  func load() throws -> HomeDestination? {
    do {
      let value = try JSONDecoder().decode(HomeDestination.self, from: Data(contentsOf: file))
      guard value.valid else { throw Failure.invalid }
      return value
    } catch CocoaError.fileReadNoSuchFile { return nil }
  }

  func save(_ value: HomeDestination) throws {
    guard value.valid else { throw Failure.invalid }
    var folder = file.deletingLastPathComponent()
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    var flags = URLResourceValues()
    flags.isExcludedFromBackup = true
    try folder.setResourceValues(flags)
    try JSONEncoder().encode(value).write(to: file, options: [.atomic, .completeFileProtection])
  }

  func delete() throws {
    do { try FileManager.default.removeItem(at: file) } catch CocoaError.fileNoSuchFile {}
  }
}

struct HomeView: View {
  private let store = HomeStore()
  @State private var home: HomeDestination?
  @State private var query = ""
  @State private var results: [HomeDestination] = []
  @State private var selected: HomeDestination?
  @State private var deleting = false
  @State private var error: String?
  @State private var busy = false
  @State private var request: Task<Void, Never>?
  @State private var details = false
  @Environment(\.scenePhase) private var scene

  var body: some View {
    List {
      if let home {
        Section {
          Button("Route nach Hause", systemImage: "house.fill") { navigate(home) }
            .accessibilityIdentifier("home.go")
          DisclosureGroup("Gespeichertes Ziel", isExpanded: $details) {
            destination(home).privacySensitive()
            Button("Heimziel löschen", role: .destructive) { deleting = true }
          }
        } footer: {
          Text(
            "Öffnet eine Autoroute in Apple Karten. Nur auf diesem iPhone gespeichert, außerhalb der ZIP-Sicherung."
          )
        }
      }
      Section {
        TextField("Adresse oder Ort", text: $query)
          .autocorrectionDisabled().textContentType(.fullStreetAddress)
          .submitLabel(.search).onSubmit { search() }
          .accessibilityIdentifier("home.query")
        Button("In Apple Karten suchen", systemImage: "magnifyingglass") { search() }
          .disabled(!canSearch).accessibilityIdentifier("home.search")
        if busy { ProgressView("Suche …") }
      } header: {
        Text(home == nil ? "Ziel suchen" : "Anderes Ziel suchen")
      } footer: {
        Text(
          "Nur beim Suchen erhält Apple deinen Suchtext. Du kannst einen Treffpunkt in der Nähe statt deiner genauen Adresse wählen."
        )
      }
      if let error { Text(error) }
      if !results.isEmpty {
        Section("Treffer") {
          ForEach(Array(results.enumerated()), id: \.offset) { _, place in
            Button {
              selected = place
            } label: {
              destination(place)
            }
          }
        }
      }
    }
    .navigationTitle("Nach Hause")
    .navigationBarTitleDisplayMode(.inline)
    .onAppear { reload() }
    .onChange(of: query) { cancel() }
    .onChange(of: scene) { _, phase in
      if phase == .active { reload() }
      if phase == .background {
        details = false
        query = ""
        selected = nil
        cancel()
      }
    }
    .onDisappear { cancel() }
    .confirmationDialog(
      "Ziel übernehmen?",
      isPresented: Binding(get: { selected != nil }, set: { if !$0 { selected = nil } }),
      titleVisibility: .visible, presenting: selected
    ) { place in
      Button("Einmalig in Karten öffnen") { navigate(place) }
      Button(home == nil ? "Als Zuhause speichern" : "Zuhause ersetzen") {
        do {
          try store.save(place)
          home = place
          query = ""
          details = false
          cancel()
        } catch { self.error = "Heimziel konnte nicht gespeichert werden." }
      }
      Button("Abbrechen", role: .cancel) {}
    } message: { place in
      Text(place.name + " · " + place.coordinate)
    }
    .confirmationDialog(
      "Heimziel von diesem iPhone löschen?", isPresented: $deleting, titleVisibility: .visible
    ) {
      Button("Löschen", role: .destructive) {
        do {
          try store.delete()
          home = nil
          details = false
        } catch { self.error = "Löschen fehlgeschlagen." }
      }
    }
  }

  private func destination(_ place: HomeDestination) -> some View {
    VStack(alignment: .leading) {
      Text(place.name)
      Text(place.coordinate).font(.footnote).foregroundStyle(.secondary)
    }
  }

  private func reload() {
    do { home = try store.load() } catch {
      home = nil
      self.error = "Heimziel momentan nicht lesbar."
    }
  }

  private var canSearch: Bool {
    !busy && (2...160).contains(query.trimmingCharacters(in: .whitespacesAndNewlines).count)
  }

  private func cancel() {
    request?.cancel()
    request = nil
    busy = false
    results = []
    error = nil
  }

  private func search() {
    guard canSearch else { return }
    cancel()
    busy = true
    let options = MKLocalSearch.Request()
    options.naturalLanguageQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
    request = Task {
      defer { if !Task.isCancelled { busy = false } }
      do {
        let response = try await MKLocalSearch(request: options).start()
        guard !Task.isCancelled else { return }
        results = response.mapItems.prefix(8).compactMap { item in
          let point = item.location.coordinate
          let name = item.address?.fullAddress ?? item.name ?? ""
          let value = HomeDestination(
            name: name, latitude: point.latitude, longitude: point.longitude)
          return value.valid ? value : nil
        }
        if results.isEmpty { error = "Keine passenden Ziele gefunden." }
      } catch {
        if !Task.isCancelled { self.error = "Kein Ergebnis. Prüfe Adresse und Internetverbindung." }
      }
    }
  }

  private func navigate(_ value: HomeDestination) {
    let item = MKMapItem(
      location: CLLocation(latitude: value.latitude, longitude: value.longitude), address: nil)
    let opened = item.openInMaps(launchOptions: [
      MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeDriving
    ])
    if !opened { error = "Apple Karten konnte nicht geöffnet werden." }
  }
}
