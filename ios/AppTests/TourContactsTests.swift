import Foundation
import Testing

@testable import OpenSAB

struct TourContactsTests {
  @Test func numbersContainOnlyDigitsAndOptionalLeadingPlus() {
    typealias Contact = TourContacts.Favorite
    #expect(Contact.canonical(" +49 (30) 000-00 000 ") == "+493000000000")
    #expect(Contact.canonical("030 000.00") == "03000000")
    #expect(Contact.hasOptionalTrunkPrefix(" +49 (0) 30 123456"))
    #expect(Contact.hasOptionalTrunkPrefix("0049 ( 0 ) 30 123456"))
    #expect(Contact.canonical("(+49) (0) 30 123456") == nil)
    #expect(Contact.canonical("(0049) (0) 30 123456") == nil)
    #expect(Contact.canonical("(+49) (30) 123456") == "+4930123456")
    #expect(!Contact.hasOptionalTrunkPrefix("+49 (30) 123456"))
    #expect(!Contact.hasOptionalTrunkPrefix("(030) 123456"))
    for number in [
      "", "+", "123", "tel:123456", "+49 (0) 30 123456", "0049;123", "+44+4400", "01234#",
      "0123456,99", "12345*0", "12345/67890", "012345\n67890", "０１２３４５",
      String(repeating: "0", count: 16),
    ] {
      #expect(Contact(name: "Test", number: number).phone == nil)
    }
  }

  @Test func favoritesAndTemplatesArePrivateAndDeletedTogether() throws {
    let dir = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = TourContactsStore(file: dir.appending(path: "contacts.json"))
    #expect(try store.load() == TourContacts())
    let person = TourContacts.Favorite(name: "Test", number: "+493000000000")
    var book = TourContacts(favorites: [person], phrases: [.init(text: "Bis später.")])
    try store.save(book)
    #expect(try store.load() == book)
    #expect(
      try dir.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    book.favorites.append(.init(name: "Test zwei", number: person.number))
    #expect(throws: TourContacts.Issue.duplicate) { try store.save(book) }
    #expect(try store.load().favorites == [person])
    try store.save(TourContacts())
    #expect(!FileManager.default.fileExists(atPath: store.file.path))
  }

  @Test func rejectInvalidNamesAndRepeatedPhrases() throws {
    let person = TourContacts.Favorite(name: "\nName", number: "012345")
    #expect(throws: TourContacts.Issue.invalid) { try TourContacts(favorites: [person]).validate() }
    let saved = TourContacts(phrases: [.init(text: TourContacts.suggestions[0].uppercased())])
    #expect(saved.remainingSuggestions.count == TourContacts.suggestions.count - 1)
    let repeated = TourContacts(phrases: [.init(text: "Da"), .init(text: "da")])
    #expect(throws: TourContacts.Issue.duplicate) { try repeated.validate() }
    let long = TourContacts(phrases: [.init(text: String(repeating: "a", count: 321))])
    #expect(throws: TourContacts.Issue.invalid) { try long.validate() }
  }

  @Test func unreadableStoreCannotMasqueradeAsEmpty() throws {
    let file = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: file) }
    try Data("invalid".utf8).write(to: file)
    #expect(throws: TourContacts.Issue.unavailable) { try TourContactsStore(file: file).load() }
  }
}
