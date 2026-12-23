import ContactsUI
import MessageUI
import SwiftUI

struct TourContactsView: View {
  private let store = TourContactsStore()
  @State private var book = TourContacts()
  @State private var loaded = false
  @State private var editor: Editor?
  @State private var error: String?
  @State private var deleteAll = false
  @Environment(\.scenePhase) private var phase

  private enum Editor: Identifiable {
    case person(TourContacts.Favorite)
    case phrase(TourContacts.Phrase)
    var id: UUID {
      switch self {
      case .person(let person): person.id
      case .phrase(let phrase): phrase.id
      }
    }
  }

  var body: some View {
    List {
      if let error { Text(error) }
      if loaded {
        Section {
          ForEach(book.favorites) { person in
            NavigationLink {
              FavoriteDetail(person: person, book: book)
            } label: {
              VStack(alignment: .leading) {
                Text(person.name)
                Text(person.number).font(.footnote).foregroundStyle(.secondary)
              }.privacySensitive()
            }
            .swipeActions(allowsFullSwipe: false) {
              Button("Löschen", role: .destructive) {
                var copy = book
                copy.favorites.removeAll { $0.id == person.id }
                _ = save(copy)
              }
              Button("Bearbeiten") { editor = .person(person) }
            }
          }
          if book.favorites.count < 30 {
            Button("Favorit hinzufügen", systemImage: "person.badge.plus") {
              editor = .person(.init(name: "", number: ""))
            }.accessibilityIdentifier("contacts.add")
          }
        } header: {
          Text("Favoriten")
        } footer: {
          Text(
            "Nur im Stand bedienen. Öffne einen Favoriten, um einen Anruf zu bestätigen oder einen Nachrichtenentwurf zu prüfen. Du entscheidest in Nachrichten, ob du ihn sendest."
          )
        }
        Section {
          ForEach(book.phrases) { item in
            Button {
              editor = .phrase(item)
            } label: {
              Text(item.text).foregroundStyle(.primary).privacySensitive()
            }.swipeActions(allowsFullSwipe: false) {
              Button("Löschen", role: .destructive) {
                var copy = book
                copy.phrases.removeAll { $0.id == item.id }
                _ = save(copy)
              }
            }
          }
          if book.phrases.count < 30 {
            Button("Vorlage hinzufügen", systemImage: "plus.bubble") {
              editor = .phrase(.init(text: ""))
            }.accessibilityIdentifier("contacts.phrase")
          }
        } header: {
          Text("Eigene Vorlagen")
        } footer: {
          Text(
            "Deine Einträge bleiben auf diesem iPhone. Sie stehen weder im OpenSAB-Backup noch auf dem Motorrad. Es gibt keinen Zugriff auf eingehende Nachrichten."
          )
        }
        if book != TourContacts() {
          Button("Favoriten und Vorlagen löschen", role: .destructive) { deleteAll = true }
            .accessibilityIdentifier("contacts.clear")
            .confirmationDialog(
              "Alle OpenSAB-Favoriten und eigenen Vorlagen löschen?", isPresented: $deleteAll,
              titleVisibility: .visible
            ) {
              Button("Alle löschen", role: .destructive) { _ = save(TourContacts()) }
            }
        }
      } else {
        Button("Erneut laden") { reload() }
      }
    }
    .navigationTitle("Telefon & Nachrichten").navigationBarTitleDisplayMode(.inline)
    .redacted(reason: phase == .active ? [] : .placeholder)
    .onAppear { reload() }
    .onChange(of: phase) { _, value in
      if value == .active && !loaded { reload() }
    }
    .sheet(item: $editor) { item in
      switch item {
      case .person(let person):
        ContactEditor(person: person, book: book, save: save)
      case .phrase(let phrase):
        ContactEditor(phrase: phrase, book: book, save: save)
      }
    }
  }

  private func reload() {
    do {
      book = try store.load()
      loaded = true
      error = nil
    } catch {
      book = TourContacts()
      loaded = false
      self.error = error.localizedDescription
    }
  }

  private func save(_ value: TourContacts) -> String? {
    guard loaded else { return "Die Daten sind gerade gesperrt." }
    do {
      try store.save(value)
      error = nil
      book = value
      return nil
    } catch {
      let reason =
        (error as? TourContacts.Issue)?.errorDescription
        ?? "Speichern fehlgeschlagen. Prüfe den freien Speicherplatz."
      self.error = reason
      return reason
    }
  }
}

private struct ContactEditor: View {
  @State var person: TourContacts.Favorite?
  @State var phrase: TourContacts.Phrase?
  let book: TourContacts
  let save: (TourContacts) -> String?
  @State private var error: String?
  @State private var showContacts = false
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase

  var body: some View {
    NavigationStack {
      Form {
        if person != nil {
          Section {
            TextField(
              "Name", text: Binding(get: { person?.name ?? "" }, set: { person?.name = $0 })
            )
            .accessibilityIdentifier("contacts.name")
            TextField(
              "Telefonnummer",
              text: Binding(get: { person?.number ?? "" }, set: { person?.number = $0 })
            )
            .keyboardType(.phonePad).accessibilityIdentifier("contacts.number")
            Button("Aus Kontakten auswählen", systemImage: "person.crop.circle") {
              showContacts = true
            }
          } footer: {
            Text(
              "Am besten die Ländervorwahl verwenden. OpenSAB speichert nach Bestätigung eine eigene Kopie von Name und ausgewählter Nummer."
            )
          }
        } else {
          Section {
            TextField(
              "Nachricht", text: Binding(get: { phrase?.text ?? "" }, set: { phrase?.text = $0 }),
              axis: .vertical
            )
            .lineLimit(3...8).accessibilityIdentifier("contacts.text")
          } footer: {
            Text("\(phrase?.text.count ?? 0) von 320 Zeichen")
          }
          Section("Als Ausgangspunkt") {
            ForEach(TourContacts.suggestions, id: \.self) { example in
              Button(example) { phrase?.text = example }
            }
          }
        }
        if let error { Text(error) }
      }
      .privacySensitive()
      .redacted(reason: phase == .active ? [] : .placeholder)
      .navigationTitle(person == nil ? "Vorlage" : "Favorit")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button("Sichern") { commit() }.accessibilityIdentifier("contacts.save")
        }
      }
      .sheet(isPresented: $showContacts) {
        NumberPicker { name, number in
          showContacts = false
          person?.name = name
          person?.number = number
        }
      }
    }
  }

  private func commit() {
    var copy = book
    if var person {
      person.name = person.name.trimmingCharacters(in: .whitespacesAndNewlines)
      guard let digits = TourContacts.Favorite.canonical(person.number) else {
        error =
          TourContacts.Favorite.hasOptionalTrunkPrefix(person.number)
          ? "Entferne die eingeklammerte Null (0) nach der Ländervorwahl."
          : "Verwende 5 bis 15 Ziffern, optional mit + am Anfang."
        return
      }
      person.number = digits
      copy.favorites.removeAll { $0.id == person.id }
      copy.favorites.append(person)
      copy.favorites.sort { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    } else if var phrase {
      phrase.text = phrase.text.trimmingCharacters(in: .whitespacesAndNewlines)
      if let index = copy.phrases.firstIndex(where: { $0.id == phrase.id }) {
        copy.phrases[index] = phrase
      } else {
        copy.phrases.append(phrase)
      }
    }
    error = save(copy)
    if error == nil { dismiss() }
  }
}

private struct NumberPicker: UIViewControllerRepresentable {
  let selected: (String, String) -> Void
  @Environment(\.dismiss) private var dismiss

  func makeCoordinator() -> Coordinator { Coordinator(owner: self) }
  func makeUIViewController(context: Context) -> CNContactPickerViewController {
    let picker = CNContactPickerViewController()
    picker.displayedPropertyKeys = [CNContactPhoneNumbersKey]
    picker.predicateForEnablingContact = NSPredicate(format: "phoneNumbers.@count > 0")
    picker.predicateForSelectionOfContact = NSPredicate(value: false)
    picker.predicateForSelectionOfProperty = NSPredicate(
      format: "key == %@", CNContactPhoneNumbersKey)
    picker.delegate = context.coordinator
    return picker
  }
  func updateUIViewController(_ controller: CNContactPickerViewController, context: Context) {}

  @MainActor final class Coordinator: NSObject, @preconcurrency CNContactPickerDelegate {
    let owner: NumberPicker
    init(owner: NumberPicker) { self.owner = owner }
    func contactPickerDidCancel(_ picker: CNContactPickerViewController) { owner.dismiss() }
    func contactPicker(
      _ picker: CNContactPickerViewController, didSelect property: CNContactProperty
    ) {
      guard let value = property.value as? CNPhoneNumber else {
        owner.dismiss()
        return
      }
      let contact = property.contact
      let given = contact.isKeyAvailable(CNContactGivenNameKey) ? contact.givenName : ""
      let family = contact.isKeyAvailable(CNContactFamilyNameKey) ? contact.familyName : ""
      let full = [given, family].filter { !$0.isEmpty }.joined(separator: " ")
      let name =
        full.isEmpty && contact.isKeyAvailable(CNContactOrganizationNameKey)
        ? contact.organizationName : full
      owner.selected(name, value.stringValue)
    }
  }
}

private struct FavoriteDetail: View {
  let person: TourContacts.Favorite
  let book: TourContacts
  @State private var confirmCall = false
  @State private var draft: String?
  @State private var error: String?
  @Environment(\.openURL) private var openURL
  @Environment(\.scenePhase) private var phase

  var body: some View {
    List {
      Section {
        Text(person.name).font(.title2.bold())
        Text(person.number).foregroundStyle(.secondary)
        Button("Anrufen", systemImage: "phone") { confirmCall = true }
          .confirmationDialog(
            "Anruf bei \(person.name) über \(person.number)?", isPresented: $confirmCall,
            titleVisibility: .visible
          ) {
            Button("Telefon öffnen") {
              if let url = person.phone {
                openURL(url) { ok in
                  if !ok { Task { @MainActor in error = "Telefon ist nicht verfügbar." } }
                }
              }
            }
          }
      }
      if let error { Text(error) }
      if MFMessageComposeViewController.canSendText() {
        Section {
          ForEach(book.phrases) { phrase in
            Button(phrase.text) { draft = phrase.text }
          }
          ForEach(book.remainingSuggestions, id: \.self) { text in
            Button(text) { draft = text }
          }
        } header: {
          Text("Nachricht vorbereiten")
        } footer: {
          Text("Tippen öffnet einen Entwurf. Prüfe Empfänger und Text vor dem Senden.")
        }
      } else {
        Text("Auf diesem Gerät ist Nachrichten nicht verfügbar.")
      }
    }
    .privacySensitive()
    .redacted(reason: phase == .active ? [] : .placeholder)
    .navigationTitle("Favorit").navigationBarTitleDisplayMode(.inline)
    .sheet(isPresented: Binding(get: { draft != nil }, set: { if !$0 { draft = nil } })) {
      if let draft {
        MessageDraft(number: person.number, text: draft) { failed in
          self.draft = nil
          error = failed ? "Die Nachricht konnte nicht gesendet werden." : nil
        }
      }
    }
  }
}

private struct MessageDraft: UIViewControllerRepresentable {
  let number: String
  let text: String
  let completed: (Bool) -> Void
  func makeCoordinator() -> Coordinator { Coordinator(owner: self) }
  func makeUIViewController(context: Context) -> MFMessageComposeViewController {
    let controller = MFMessageComposeViewController()
    controller.recipients = [number]
    controller.body = text
    controller.messageComposeDelegate = context.coordinator
    return controller
  }
  func updateUIViewController(_ controller: MFMessageComposeViewController, context: Context) {}

  @MainActor
  final class Coordinator: NSObject, @preconcurrency MFMessageComposeViewControllerDelegate {
    let owner: MessageDraft
    init(owner: MessageDraft) { self.owner = owner }
    func messageComposeViewController(
      _ controller: MFMessageComposeViewController, didFinishWith result: MessageComposeResult
    ) {
      owner.completed(result == .failed)
    }
  }
}
