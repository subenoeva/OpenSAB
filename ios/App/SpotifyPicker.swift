import SwiftUI

struct SpotifyIssue: View {
  let error: SpotifyError
  let retryAfter: Date

  var body: some View {
    Label(error.rawValue, systemImage: "exclamationmark.triangle")
    if error == .rate || error == .quota {
      let start = Date.now
      if start < retryAfter {
        VStack(alignment: .leading, spacing: 4) {
          Text("Verbleibende Wartezeit")
          Text(timerInterval: start...retryAfter, countsDown: true)
            .font(.headline).monospacedDigit()
          Text("Danach bitte selbst erneut versuchen.").font(.footnote).foregroundStyle(.secondary)
        }
      } else {
        Text("Die Wartezeit ist vorbei. Bitte erneut versuchen.")
      }
    }
  }
}

struct SpotifyPicker: View {
  let model: SpotifyModel
  let collection: SpotifyCollection
  let shown: SpotifyPlayback
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase
  @State private var offset = 0
  @State private var reload = UUID()
  @State private var page: SpotifyPage?
  @State private var error: SpotifyError?
  @State private var selection: SpotifySelection?
  @State private var applying = false

  var body: some View {
    NavigationStack {
      List {
        if let error {
          SpotifyIssue(error: error, retryAfter: model.retryAfter)
          if model.active && (error == .offline || error == .unavailable) {
            Button("Seite erneut laden", systemImage: "arrow.clockwise") {
              self.error = nil
              reload = UUID()
            }
          }
        } else if let page {
          choices(page)
        } else {
          ProgressView("Spotify wird abgefragt …")
        }
      }
      .privacySensitive()
      .redacted(reason: phase == .active ? [] : .placeholder)
      .disabled(applying || phase != .active)
      .navigationTitle(collection.rawValue)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Fertig") { dismiss() }.disabled(applying)
        }
      }
      .interactiveDismissDisabled(applying)
      .task(id: reload) {
        do {
          let result = try await model.page(collection, offset: offset)
          guard !Task.isCancelled else { return }
          page = result
        } catch {
          guard !Task.isCancelled else { return }
          self.error = (error as? SpotifyError) ?? .unavailable
        }
      }
      .onChange(of: phase) { if phase != .active { dismiss() } }
      .alert(
        collection == .devices ? "Wiedergabe übertragen?" : "Wiedergabe starten?",
        isPresented: Binding(get: { selection != nil }, set: { if !$0 { selection = nil } }),
        presenting: selection
      ) { item in
        Button(collection == .devices ? "Übertragen" : "Abspielen") {
          applying = true
          Task {
            await model.select(item, shown: shown) {
              UIApplication.shared.applicationState == .active && phase == .active
            }
            applying = false
            dismiss()
          }
        }
        Button("Abbrechen", role: .cancel) {}
      } message: { item in
        if collection == .devices {
          Text(
            "Von „\(shown.device.name)“ auf „\(item.title)“ wechseln. Laufende Musik kann dort sofort hörbar sein. Prüfe vorher die Lautstärke."
          )
        } else {
          Text(
            "„\(item.title)“ auf „\(shown.device.name)“ starten? Dies ersetzt die aktuelle Wiedergabe."
          )
        }
      }
    }
  }

  @ViewBuilder private func choices(_ page: SpotifyPage) -> some View {
    Section {
      if page.items.isEmpty {
        Text(
          collection == .devices
            ? "Keine weiteren eindeutig benannten, steuerbaren Geräte verfügbar."
            : "Auf dieser Seite ist nichts abspielbar.")
      }
      ForEach(page.items.indices, id: \.self) { i in
        let item = page.items[i]
        HStack {
          Button {
            selection = item
          } label: {
            VStack(alignment: .leading) {
              Text(verbatim: item.title).font(.headline)
              if let subtitle = item.subtitle {
                Text(verbatim: subtitle).font(.subheadline).foregroundStyle(.secondary)
              }
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
          }
          if let link = item.link {
            Link(destination: link) {
              Image(systemName: "arrow.up.forward.app")
                .frame(minWidth: 44, minHeight: 44)
                .accessibilityLabel("In Spotify öffnen")
            }
          }
        }
        .buttonStyle(.borderless)
      }
    } header: {
      Text("Spotify · \(shown.device.name)")
    } footer: {
      if collection == .devices {
        Text(
          "Öffne Spotify auf dem Zielgerät. Private, gesperrte und gleichnamige Geräte werden ausgeblendet."
        )
      }
    }
    if offset > 0 || page.hasMore {
      Section {
        if offset > 0 {
          Button("Vorherige Seite") {
            self.page = nil
            offset -= SpotifyPage.size
            reload = UUID()
          }
        }
        if page.hasMore {
          Button("Nächste Seite") {
            self.page = nil
            offset += SpotifyPage.size
            reload = UUID()
          }
        }
      }
    }
  }
}
