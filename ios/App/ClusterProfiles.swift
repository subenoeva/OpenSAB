import Foundation
import SABReceipt
import SwiftUI

/// A snapshot of page order and visibility. Source values, permissions and
/// connection state stay with their respective owners.
struct ClusterProfiles: Equatable, Codable {
  struct Profile: Codable, Equatable, Identifiable {
    let id: UUID
    let name: String
    let pages: String

    var layout: ClusterLayout { ClusterLayout(stored: pages) }
  }

  static let limit = 12
  private(set) var entries: [Profile] = []

  enum Issue: LocalizedError {
    case name, duplicate, unavailable, changed, limit

    var errorDescription: String? {
      switch self {
      case .name: "Gib einen einzeiligen Namen mit 1 bis 40 Zeichen ein."
      case .duplicate: "Ein Profil mit diesem Namen existiert bereits."
      case .limit: "Du kannst bis zu zwölf Profile speichern."
      case .unavailable: "Profile sind gerade nicht verfügbar. Öffne die Seitenauswahl erneut."
      case .changed: "Die Profile haben sich geändert. Öffne die Seitenauswahl erneut."
      }
    }
  }

  static func normalized(_ raw: String) throws -> String {
    let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard (1...40).contains(name.count), name.utf8.count <= 256,
      !name.contains(where: { $0.isNewline }),
      name.rangeOfCharacter(from: .controlCharacters) == nil
    else { throw Issue.name }
    return name.precomposedStringWithCanonicalMapping
  }

  func validate() throws {
    guard entries.count <= Self.limit else { throw Issue.limit }
    var names = Set<String>()
    var ids = Set<UUID>()
    for entry in entries {
      // Reject malformed pages instead of restoring the layout parser's default.
      guard ids.insert(entry.id).inserted, entry.layout.stored == entry.pages,
        try Self.normalized(entry.name) == entry.name
      else { throw Issue.unavailable }
      let key = entry.name.folding(
        options: [.caseInsensitive, .widthInsensitive],
        locale: Locale(identifier: "de_DE"))
      guard names.insert(key).inserted else { throw Issue.duplicate }
    }
  }

  mutating func add(_ name: String, layout: ClusterLayout) throws {
    var next = self
    next.entries.append(Profile(id: UUID(), name: try Self.normalized(name), pages: layout.stored))
    try next.validate()
    self = next
  }

  mutating func edit(_ id: UUID, name: String? = nil, layout: ClusterLayout? = nil) throws {
    guard let index = entries.firstIndex(where: { $0.id == id }) else { throw Issue.changed }
    let old = entries[index]
    var next = self
    next.entries[index] = Profile(
      id: id, name: try Self.normalized(name ?? old.name), pages: layout?.stored ?? old.pages)
    try next.validate()
    self = next
  }

  /// Preserve profile identities across repeated imports. Reject conflicting
  /// identifiers and names before any call to the file store.
  func addingMissing(_ incoming: ClusterProfiles) throws -> Self {
    var merged = self
    for profile in incoming.entries {
      if let same = entries.first(where: { $0.id == profile.id }) {
        guard same == profile else { throw Issue.changed }
      } else {
        merged.entries.append(profile)
      }
    }
    try merged.validate()
    return merged
  }

  mutating func remove(_ id: UUID) { entries.removeAll { $0.id == id } }
}

struct ClusterProfileStore {
  var file = AppData.support.appending(path: "OpenSAB-Private/cluster-profiles-v1.json")

  func load() throws -> ClusterProfiles {
    do {
      let handle = try FileHandle(forReadingFrom: file)
      defer { try? handle.close() }
      guard let data = try handle.read(upToCount: 16_385), data.count <= 16_384 else {
        throw ClusterProfiles.Issue.unavailable
      }
      let profiles = try JSONDecoder().decode(ClusterProfiles.self, from: data)
      try profiles.validate()
      return profiles
    } catch CocoaError.fileNoSuchFile, CocoaError.fileReadNoSuchFile {
      return ClusterProfiles()
    } catch {
      throw ClusterProfiles.Issue.unavailable
    }
  }

  func save(_ profiles: ClusterProfiles, replacing original: ClusterProfiles) throws {
    try profiles.validate()
    guard try load() == original else { throw ClusterProfiles.Issue.changed }
    guard profiles != original else { return }
    if profiles.entries.isEmpty {
      try FileManager.default.removeItem(at: file)
      return
    }
    var folder = file.deletingLastPathComponent()
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try folder.setResourceValues(values)
    try JSONEncoder().encode(profiles).write(to: file, options: [.atomic, .completeFileProtection])
  }
}

struct ClusterProfileSection: View {
  @Binding var draft: ClusterLayout
  @Binding var profiles: ClusterProfiles
  @State private var name = ""
  @State private var naming = false
  @State private var templates = false
  @State private var editing: UUID?
  @State private var renaming: ClusterProfiles.Profile?
  @State private var change: Change?
  @State private var error: String?

  private enum Change {
    case replace(ClusterProfiles.Profile)
    case remove(ClusterProfiles.Profile)
  }

  var body: some View {
    Section {
      Button("Als neues Profil anlegen", systemImage: "plus.circle") {
        renaming = nil
        name = ""
        naming = true
      }
      .disabled(profiles.entries.count >= ClusterProfiles.limit)
      .accessibilityIdentifier("cluster.profiles.add")

      ForEach(profiles.entries) { profile in
        HStack {
          Button {
            draft = profile.layout
          } label: {
            HStack {
              VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: profile.name).font(.headline)
                Text(profile.layout.visible.map { $0.item.label }.joined(separator: " · "))
                  .font(.footnote).foregroundStyle(.secondary)
              }
              Spacer()
              if draft == profile.layout {
                Image(systemName: "checkmark").accessibilityLabel("Entspricht dem Entwurf")
              }
            }
            .contentShape(Rectangle())
          }
          .buttonStyle(.borderless)
          .accessibilityIdentifier("cluster.profiles.use")
          Button {
            editing = editing == profile.id ? nil : profile.id
          } label: {
            Image(systemName: editing == profile.id ? "chevron.up.circle" : "ellipsis.circle")
              .frame(minWidth: 44, minHeight: 44)
              .accessibilityLabel("Profil \(profile.name) bearbeiten")
          }
          .buttonStyle(.borderless)
          .accessibilityIdentifier("cluster.profiles.more")
        }
        if editing == profile.id {
          Button("Umbenennen", systemImage: "pencil") {
            renaming = profile
            name = profile.name
            naming = true
          }
          Button("Durch Entwurf ersetzen", systemImage: "arrow.triangle.2.circlepath") {
            change = .replace(profile)
          }.disabled(draft == profile.layout)
          Button("Profil löschen", systemImage: "trash", role: .destructive) {
            change = .remove(profile)
          }
        }
      }
      Button("Vorlage wählen", systemImage: "rectangle.stack") {
        templates = true
      }
      .accessibilityIdentifier("cluster.profiles.samples")
      .confirmationDialog("Vorlage wählen", isPresented: $templates, titleVisibility: .visible) {
        Button("Nur Navigation") { draft = ClusterLayout(stored: "navigation") }
        Button("Musik vor Wetter und Navigation") {
          draft = ClusterLayout(stored: "music,weather,navigation")
        }
        Button("Abbrechen", role: .cancel) {}
      }
    } header: {
      Text("Profile auf diesem iPhone")
    } footer: {
      Text(
        "Tippe auf ein Profil, um die Seiten zu übernehmen. Ein Haken zeigt passende Profile. Erst „Sichern“ übernimmt alle Änderungen. Bis zu zwölf Profile bleiben lokal und sind von der ZIP-Sicherung ausgenommen."
      )
    }
    .alert(renaming == nil ? "Neues Profil" : "Profil umbenennen", isPresented: $naming) {
      TextField("Profilname", text: $name)
        .autocorrectionDisabled()
        .accessibilityIdentifier("cluster.profiles.name")
      Button(renaming == nil ? "Anlegen" : "Umbenennen") {
        modify {
          if let renaming {
            try profiles.edit(renaming.id, name: name)
          } else {
            try profiles.add(name, layout: draft)
          }
        }
      }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text("Das Profil merkt sich die Reihenfolge und Sichtbarkeit der Seiten.")
    }
    .confirmationDialog(
      "Profil ändern?",
      isPresented: Binding(
        get: { change != nil }, set: { if !$0 { change = nil } }),
      titleVisibility: .visible, presenting: change
    ) { action in
      switch action {
      case .replace(let profile):
        Button("Ersetzen", role: .destructive) {
          modify { try profiles.edit(profile.id, layout: draft) }
        }
      case .remove(let profile):
        Button("Löschen", role: .destructive) { profiles.remove(profile.id) }
      }
      Button("Abbrechen", role: .cancel) {}
    } message: { action in
      switch action {
      case .replace(let profile): Text("„\(profile.name)“ erhält die aktuelle Seitenauswahl.")
      case .remove(let profile):
        Text("„\(profile.name)“ wird entfernt. Die aktuelle Seitenauswahl bleibt erhalten.")
      }
    }
    .alert("Profil", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
      Button("OK") { error = nil }
    } message: {
      Text(error ?? "")
    }
  }

  private func modify(_ body: () throws -> Void) {
    do { try body() } catch { self.error = error.localizedDescription }
  }
}
