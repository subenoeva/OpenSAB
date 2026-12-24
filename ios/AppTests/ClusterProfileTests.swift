import Foundation
import Testing

@testable import OpenSAB

@MainActor struct ClusterProfileTests {
  private let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
  private var file: URL { folder.appending(path: "profiles.json") }
  private var store: ClusterProfileStore { ClusterProfileStore(file: file) }

  @Test func legacyLayoutRemainsActiveUntilExplicitSave() throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let suite = UUID().uuidString
    let prefs = try #require(UserDefaults(suiteName: suite))
    defer { prefs.removePersistentDomain(forName: suite) }
    prefs.set("music,-navigation,weather", forKey: "cluster.pages.v1")
    let previous = ClusterLayout.load(from: prefs)
    let original = try store.load()
    #expect(original.entries.isEmpty)
    var draft = original
    try draft.add("  Abendrunde ", layout: previous)
    try draft.add("Tour", layout: ClusterLayout(stored: "navigation"))
    #expect(try store.load() == original)
    try store.save(draft, replacing: original)
    let loaded = try store.load()
    #expect(loaded == draft)
    #expect(loaded.entries.map(\.name) == ["Abendrunde", "Tour"])
    #expect(loaded.entries[0].layout.order == [.music, .navigation, .weather])
    #expect(loaded.entries[0].layout.hidden == [.navigation])
    #expect(ClusterLayout.load(from: prefs) == previous)
    loaded.entries[1].layout.save(to: prefs)
    #expect(ClusterLayout.load(from: prefs).visible == [.navigation])
    #expect(try store.load() == loaded)
    let root = try #require(
      try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
    #expect(Set(root.keys) == ["entries"])
    let rows = try #require(root["entries"] as? [[String: Any]])
    #expect(rows.allSatisfy { Set($0.keys) == ["id", "name", "pages"] })
  }

  @Test func editingUpdatesOnlyTheSelectedCopy() throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    var book = ClusterProfiles()
    try book.add("Tour", layout: ClusterLayout())
    try book.add("Musik", layout: ClusterLayout(stored: "music"))
    let music = book.entries[1]
    let id = book.entries[0].id
    let snapshot = book.entries[0].layout
    try book.edit(id, name: "Reise")
    try book.edit(id, layout: ClusterLayout(stored: "weather"))
    #expect(book.entries[0].name == "Reise")
    #expect(book.entries[0].layout.visible == [.weather])
    #expect(book.entries[1] == music)
    #expect(snapshot == ClusterLayout())
    try store.save(book, replacing: ClusterProfiles())
    let saved = book
    book.remove(id)
    #expect(book.entries == [music])
    book.remove(music.id)
    try store.save(book, replacing: saved)
    #expect(!FileManager.default.fileExists(atPath: file.path))
    #expect(try store.load() == ClusterProfiles())
  }

  @Test func rejectsInvalidNamesAndAccidentalOverwrites() throws {
    var book = ClusterProfiles()
    try book.add("Küste", layout: ClusterLayout())
    try book.add("Abend", layout: ClusterLayout())
    let saved = book
    for name in [
      "  ", "KÜSTE", "Ku\u{308}ste", "Neu\nName", "A\u{0}B", String(repeating: "A", count: 41),
    ] {
      #expect(throws: ClusterProfiles.Issue.self) { try book.add(name, layout: ClusterLayout()) }
    }
    let id = book.entries[1].id
    #expect(throws: ClusterProfiles.Issue.self) { try book.edit(id, name: " küste ") }
    #expect(throws: ClusterProfiles.Issue.self) { try book.edit(UUID(), name: "Ausfahrt") }
    #expect(book == saved)
    while book.entries.count < ClusterProfiles.limit {
      try book.add("Tour \(book.entries.count)", layout: ClusterLayout())
    }
    #expect(throws: ClusterProfiles.Issue.self) { try book.add("Mehr", layout: ClusterLayout()) }
    #expect(book.entries.count == ClusterProfiles.limit)
  }

  @Test func staleEditorsAndMalformedFilesDoNotResetProfiles() throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let empty = ClusterProfiles()
    var book = empty
    try book.add("Tour", layout: ClusterLayout(stored: "music"))
    try store.save(book, replacing: empty)
    #expect(throws: ClusterProfiles.Issue.self) { try store.save(empty, replacing: empty) }
    #expect(try store.load() == book)
    for pages in ["-music,-navigation,-weather", "music,music", "unknown", ""] {
      let row = ["id": UUID().uuidString, "name": "Tour", "pages": pages]
      let data = try JSONSerialization.data(withJSONObject: ["entries": [row]])
      try data.write(to: file)
      #expect(throws: ClusterProfiles.Issue.self) { try store.load() }
      #expect(throws: ClusterProfiles.Issue.self) { try store.save(book, replacing: empty) }
      #expect(try Data(contentsOf: file) == data)
    }
    try Data(repeating: 0, count: 16_385).write(to: file)
    #expect(throws: ClusterProfiles.Issue.self) { try store.load() }
  }
}
