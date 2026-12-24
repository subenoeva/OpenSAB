import Foundation

/// Favorites are explicit copies. No address book IDs, sent messages or call history.
struct TourContacts: Equatable, Codable {
  struct Favorite: Identifiable, Codable, Equatable {
    var id = UUID()
    var name: String
    var number: String

    static func hasOptionalTrunkPrefix(_ raw: String) -> Bool {
      guard raw.utf8.count <= 100 else { return false }
      let compact = raw.filter { !$0.isWhitespace }
      guard compact.contains("(0)") else { return false }
      let prefix = compact.filter { !"()-.".contains($0) }
      return prefix.hasPrefix("+") || prefix.hasPrefix("00")
    }

    static func canonical(_ raw: String) -> String? {
      guard raw.utf8.count <= 100, !hasOptionalTrunkPrefix(raw) else { return nil }
      var result = ""
      for character in raw {
        if (character.isWhitespace && !character.isNewline) || "()-.".contains(character) {
          continue
        }
        guard (character.isASCII && character.isNumber) || (character == "+" && result.isEmpty)
        else { return nil }
        result.append(character)
      }
      let digits = result.dropFirst(result.hasPrefix("+") ? 1 : 0)
      guard (5...15).contains(digits.count) else { return nil }
      return result
    }

    var phone: URL? {
      guard let canonical = Self.canonical(number) else { return nil }
      return URL(string: "tel:" + canonical)
    }
  }

  struct Phrase: Identifiable, Codable, Equatable {
    var id = UUID()
    var text: String
  }

  var favorites: [Favorite] = []
  var phrases: [Phrase] = []
  static let suggestions = [
    "Ich bin unterwegs und melde mich in der nächsten Pause.",
    "Ich bin gut angekommen.",
    "Meine Ankunft verzögert sich. Ich melde mich später.",
    "Wo treffen wir uns?",
  ]

  var remainingSuggestions: [String] {
    let own = Set(phrases.map { $0.text.lowercased() })
    return Self.suggestions.filter { !own.contains($0.lowercased()) }
  }

  enum Issue: LocalizedError {
    case unavailable, duplicate, invalid
    var errorDescription: String? {
      switch self {
      case .duplicate: "Diese Nummer oder Vorlage ist bereits gespeichert."
      case .invalid: "Bitte prüfe Name, Telefonnummer und Textlänge."
      case .unavailable:
        "Die Daten sind momentan nicht lesbar. Entsperre das iPhone und versuche es erneut."
      }
    }
  }

  func validate() throws {
    guard favorites.count <= 30, phrases.count <= 30,
      favorites.allSatisfy({ item in
        let name = item.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return (1...60).contains(name.count) && name == item.name
          && !name.contains(where: { $0.isNewline })
          && Favorite.canonical(item.number) == item.number
      }),
      phrases.allSatisfy({
        (1...320).contains($0.text.count)
          && $0.text.trimmingCharacters(in: .whitespacesAndNewlines) == $0.text
      })
    else { throw Issue.invalid }
    guard Set(favorites.map(\.id)).count == favorites.count,
      Set(favorites.map(\.number)).count == favorites.count,
      Set(phrases.map(\.id)).count == phrases.count,
      Set(phrases.map { $0.text.lowercased() }).count == phrases.count
    else { throw Issue.duplicate }
  }
}

struct TourContactsStore {
  var file = AppData.support.appending(path: "OpenSAB-Private/contacts.json")

  func load() throws -> TourContacts {
    do {
      let data = try Data(contentsOf: file)
      let book = try JSONDecoder().decode(TourContacts.self, from: data)
      try book.validate()
      return book
    } catch CocoaError.fileReadNoSuchFile { return TourContacts() } catch {
      throw TourContacts.Issue.unavailable
    }
  }

  func save(_ book: TourContacts) throws {
    try book.validate()
    if book == TourContacts() {
      do { try FileManager.default.removeItem(at: file) } catch CocoaError.fileNoSuchFile {}
      return
    }
    var folder = file.deletingLastPathComponent()
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try folder.setResourceValues(values)
    try JSONEncoder().encode(book).write(to: file, options: [.atomic, .completeFileProtection])
  }
}
