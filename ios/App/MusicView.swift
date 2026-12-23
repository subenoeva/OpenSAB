import SwiftUI

struct MusicView: View {
  var foregroundNavigation = false
  private enum Source: String { case apple, spotify, phone }
  @Environment(\.scenePhase) private var scenePhase
  @Environment(\.openURL) private var openURL
  @Bindable private var session = MusicSession.shared
  private var model: MusicModel { session.apple }
  private var spotify: SpotifyModel { session.spotify }
  private var shareTitle: Bool { session.shareTitle }
  private var handlebar: HandlebarMusic { session.handlebar }
  @State private var picker: SpotifyCollection?
  @State private var browser = SpotifyBrowser()
  @AppStorage("music.source.v1") private var source = Source.apple
  @State private var media = PhoneMedia()
  @State private var mediaSetup = false
  @AppStorage("music.shortcuts.enabled") private var shortcutsEnabled = false
  @State private var clientID = ""
  @State private var activation: Task<Void, Never>?

  private var snapshot: MusicSnapshot? {
    switch source {
    case .apple: model.snapshot
    case .spotify: spotify.playback?.snapshot
    case .phone: nil
    }
  }

  var body: some View {
    Form {
      Picker("Player", selection: $source) {
        Text("Apple Musik").tag(Source.apple)
        Text("Spotify").tag(Source.spotify)
        Text("iPhone").tag(Source.phone)
      }
      .pickerStyle(.segmented)
      .accessibilityIdentifier("music.source")
      if let snapshot {
        playback(snapshot)
      }
      switch source {
      case .apple:
        appleControls
      case .spotify:
        spotifyControls
      case .phone:
        PhoneMediaView(
          foregroundNavigation: foregroundNavigation, enabled: shortcutsEnabled,
          media: $media, setup: $mediaSetup)
      }
      if snapshot?.song != nil {
        Section {
          Toggle(
            source == .spotify ? "Status im Cockpit anzeigen" : "Titel im Cockpit anzeigen",
            isOn: $session.shareTitle
          )
          .accessibilityIdentifier("music.share")
          if source == .apple && shareTitle {
            Toggle(
              "Interpret ergänzen",
              isOn: Binding(get: { model.shareArtist }, set: { model.shareArtist = $0 }))
          }
        } footer: {
          Text(
            source == .spotify
              ? "Das Cockpit zeigt Wiedergabe oder Pause, solange die Freigabe aktiv ist. Titel und Interpret bleiben auf dem iPhone."
              : "Nur für diese Freigabe. Längere Angaben können gekürzt werden.")
        }
        if shareTitle, let player = handlebarPlayer {
          handlebarSection(player)
        }
      }
    }
    .navigationTitle("Musik")
    .navigationBarTitleDisplayMode(.inline)
    .disabled(scenePhase != .active)
    .sheet(isPresented: $mediaSetup) { PhoneMediaSetup(enabled: $shortcutsEnabled) }
    .sheet(item: $picker) { section in
      if let remote = spotify.playback {
        SpotifyPicker(model: spotify, collection: section, shown: remote)
      }
    }
    .onOpenURL { url in media.receive(url) }
    .onChange(of: shortcutsEnabled) { media = PhoneMedia() }
    .task(id: media.pending?.id) {
      guard let id = media.pending?.id else { return }
      do {
        try await Task.sleep(for: .seconds(15))
        media.timeout(id)
      } catch {}
    }
    .onAppear { session.enter() }
    .onDisappear {
      activation?.cancel()
      browser.cancel()
      session.leave()
    }
    .onChange(of: source, initial: true) { previous, current in
      if previous != current {
        media = PhoneMedia()
        mediaSetup = false
        stop()
      }
      if source == .spotify { spotify.inspect() }
    }
    .onChange(of: snapshot) {
      if snapshot?.song == nil { session.shareTitle = false }
      publish()
    }
    .onChange(of: shareTitle) {
      if !shareTitle {
        handlebar.disarm()
        model.shareArtist = false
      }
      publish()
    }
    .onChange(of: model.shareArtist) {
      handlebar.disarm()
      publish()
    }
    .onChange(of: handlebar.armed) { if !handlebar.armed { session.keep = false } }
    .onChange(of: spotify.playback?.device.controllable) {
      if source == .spotify && spotify.playback?.device.controllable != true {
        handlebar.disarm()
        picker = nil
      }
    }
    .onChange(of: spotify.playback?.device.id) { old, new in
      if old != new {
        handlebar.disarm()
        session.shareTitle = false
        picker = nil
      }
    }
    .onChange(of: scenePhase) {
      if scenePhase != .active { handlebar.disarm() }
      if scenePhase == .background { stop() }
      if scenePhase == .active { model.refresh() }
      publish()
    }
    .task(id: spotify.active && scenePhase == .active && picker == nil && !session.detached) {
      while spotify.active && scenePhase == .active && picker == nil && !session.detached {
        do { try await Task.sleep(for: .seconds(20)) } catch { return }
        await spotify.refresh()
      }
    }
    .task(id: model.pending) {
      guard let id = model.pending else { return }
      do {
        try await Task.sleep(for: .seconds(3))
        model.checkResponse(id)
      } catch {}
    }
  }

  private var handlebarPlayer: HandlebarMusic.Player? {
    switch source {
    case .apple: return .apple(model)
    case .spotify:
      guard let remote = spotify.playback, remote.device.controllable,
        let id = remote.device.id else { return nil }
      return .spotify(spotify, id)
    case .phone: return nil
    }
  }

  private func handlebarSection(_ player: HandlebarMusic.Player) -> some View {
    let display = ClusterFeed.shared.display
    let ready = handlebar.canArm(display, player: player)
    return Section {
      Toggle(
        "Am Lenker steuern",
        isOn: Binding(
          get: { handlebar.armed },
          set: { enabled in
            if enabled { handlebar.arm(display, player: player) } else { handlebar.disarm() }
          })
      )
      .disabled(!handlebar.armed && !ready)
      .accessibilityIdentifier("music.handlebar")
      if handlebar.armed {
        Toggle("In OpenSAB aktiv bleiben", isOn: $session.keep)
          .accessibilityIdentifier("music.keep")
        Label("Hoch / runter · voriger / nächster Titel", systemImage: "arrow.up.arrow.down")
        Label("Auswahl · Wiedergabe oder Pause", systemImage: "playpause")
        Label("Zurück · Steuerung beenden", systemImage: "arrow.uturn.left")
        if let notice = handlebar.notice { Text(notice).font(.footnote) }
      } else if !ready {
        Text(
          "Öffne im KMP-Standtest die Seite Musik am Motorrad und warte auf die bestätigte Anzeige."
        )
      }
    } header: {
      Text("Lenkertest im Stand")
    } footer: {
      Text(
        "Mit „In OpenSAB aktiv bleiben“ kannst du die Musikansicht nach Abschluss laufender Spotify-Befehle verlassen. Das Wechseln der Cockpit-Seite, Sperren, Wechseln der App oder Trennen beendet die Lenkersitzung."
      )
    }
  }

  private var appleControls: some View {
    Section {
      switch model.access {
      case .allowed:
        Button("Steuerung deaktivieren", systemImage: "power") { stop() }
          .accessibilityIdentifier("music.disable")
      case .undetermined:
        HStack {
          ProgressView()
          Text("Zugriff wird geprüft …")
        }
      default:
        permission
        Button("Steuerung aktivieren", systemImage: "music.note") {
          activation = Task { await model.enable() }
        }
        .accessibilityIdentifier("music.enable")
      }
    } header: {
      Text("Musik-App von Apple")
    } footer: {
      Text(
        "Die Steuerung gilt für die Musik-App auf diesem iPhone. OpenSAB speichert Titel und Interpret nicht. Die Warteschlange bleibt erhalten. Beim Verlassen läuft die Musik weiter."
      )
    }
  }

  private var spotifyControls: some View {
    Section {
      if let error = spotify.error {
        SpotifyIssue(error: error, retryAfter: spotify.retryAfter)
      }
      if spotify.busy {
        ProgressView("Spotify wird abgefragt …")
        Button("Abbrechen", role: .cancel) { stop() }
      } else if spotify.saved {
        Button(
          spotify.active ? "Aktualisieren" : "Steuerung aktivieren", systemImage: "arrow.clockwise"
        ) {
          activation = Task { await spotify.refresh() }
        }
        .accessibilityIdentifier("spotify.refresh")
        if spotify.active {
          Button("Steuerung deaktivieren", systemImage: "power") { stop() }
        }
        if !spotify.library {
          Button("Bibliothek freigeben", systemImage: "books.vertical") {
            stop()
            activation = Task { await spotify.allowLibrary(signIn: browser.signIn) }
          }
          Text(
            "Optional. Melde dich mit demselben Konto neu an. Zum Anzeigen deiner Playlists und Lieblingssongs fragt Spotify nach zwei Leserechten."
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
      } else if spotify.error == .storage {
        Button("Zugang prüfen") { spotify.inspect() }
      } else {
        Link(
          "Spotify Developer Dashboard",
          destination: URL(string: "https://developer.spotify.com/dashboard")!)
        VStack(alignment: .leading, spacing: 6) {
          Text("Lege dort eine Web-API-App an und hinterlege diese Redirect URI exakt.")
          Text(SpotifyLogin.redirect)
            .font(.footnote.monospaced()).textSelection(.enabled)
            .accessibilityIdentifier("spotify.redirect")
        }
        TextField("Client-ID", text: $clientID)
          .textInputAutocapitalization(.never).autocorrectionDisabled().privacySensitive()
          .accessibilityIdentifier("spotify.client")
        Text("Gib nur die Client-ID ein. Das Client Secret bleibt im Dashboard.").font(.footnote)
        Button("Mit Spotify anmelden", systemImage: "person.crop.circle") {
          activation = Task {
            await spotify.connect(clientID, signIn: browser.signIn)
            if spotify.saved { clientID = "" }
          }
        }
        .disabled(clientID.isEmpty)
        .accessibilityIdentifier("spotify.connect")
      }
      if let remote = spotify.playback, remote.device.controllable, !spotify.busy {
        pickerButton(.devices, symbol: "hifispeaker.2")
        if spotify.library {
          pickerButton(.playlists, symbol: "music.note.list")
          pickerButton(.tracks, symbol: "heart")
        }
      }
      if spotify.playback == nil {
        Link("In Spotify öffnen", destination: SpotifyPlayback.spotify)
      }
      if spotify.saved || spotify.error == .storage {
        Button("Spotify-Zugang vom iPhone entfernen", role: .destructive) {
          stop()
          spotify.logout()
        }
        .accessibilityIdentifier("spotify.logout")
        Link(
          "Zugriff bei Spotify verwalten",
          destination: URL(string: "https://www.spotify.com/account/apps/")!)
      }
    } header: {
      Text("Spotify Connect")
    } footer: {
      Text(
        "Erfordert Spotify Premium und Internet. Die Steuerung gilt für das angezeigte Gerät, auch für externe Lautsprecher. OpenSAB liest den Status bei aktiver Steuerung alle 20 Sekunden. Beim Verlassen läuft die Musik weiter. Der Zugang bleibt im Schlüsselbund dieses iPhones."
      )
    }
  }

  private func pickerButton(_ section: SpotifyCollection, symbol: String) -> some View {
    Button(section.rawValue, systemImage: symbol) {
      handlebar.disarm()
      session.shareTitle = false
      picker = section
    }
  }

  @ViewBuilder private var permission: some View {
    switch model.access {
    case .denied:
      Text("Erlaube OpenSAB in den Einstellungen den Zugriff auf Medien und Apple Music.")
      if let url = URL(string: UIApplication.openSettingsURLString) {
        Button("Einstellungen öffnen", systemImage: "gear") { openURL(url) }
      }
    case .restricted:
      Text("Der Medienzugriff ist auf diesem iPhone eingeschränkt.")
    case .unavailable:
      Text("Der Medienzugriff ist derzeit nicht verfügbar.")
    default:
      Text("Steuere die Wiedergabe der integrierten Musik-App. Wähle dort zuerst einen Titel aus.")
    }
  }

  private func playback(_ snapshot: MusicSnapshot) -> some View {
    let remote = spotify.playback
    return Section {
      VStack(alignment: .leading, spacing: 8) {
        Label(status(snapshot.playback), systemImage: "music.note")
          .font(.subheadline.bold()).foregroundStyle(.mint)
        if let remote {
          Text("Spotify · \(remote.device.name)").font(.headline)
        }
        if let song = snapshot.song {
          Text(song.title)
            .font(.title2.bold()).lineLimit(3)
          if let artist = song.artist {
            Text(artist).font(.headline).lineLimit(2)
          }
        } else {
          Text("Keine Titeldaten verfügbar").font(.headline)
        }
      }
      .privacySensitive()
      .redacted(reason: scenePhase == .active ? [] : .placeholder)
      .padding(.vertical, 8)
      .foregroundStyle(.white)
      .listRowBackground(
        LinearGradient(
          colors: [
            Color(red: 0.12, green: 0.19, blue: 0.26), Color(red: 0.04, green: 0.08, blue: 0.13),
          ],
          startPoint: .topLeading, endPoint: .bottomTrailing))
      if let remote {
        Link("In Spotify öffnen", destination: remote.url)
      }
      HStack {
        control("Zurück", "backward.fill", "previous", .previous, snapshot)
        if snapshot.playback == .playing {
          control("Pause", "pause.fill", "pause", .pause, snapshot)
        } else {
          control("Wiedergabe", "play.fill", "play", .play, snapshot)
        }
        control("Weiter", "forward.fill", "next", .next, snapshot)
      }
      .buttonStyle(.borderless)
      .disabled(model.pending != nil || spotify.busy)
      if let message = model.message {
        Label(message, systemImage: "exclamationmark.triangle")
      }
      if source == .apple {
        Button("Aktualisieren", systemImage: "arrow.clockwise") { model.refresh() }
      }
    } footer: {
      if let remote, remote.device.isPrivateSession {
        Text("Private Spotify-Sitzung. Titel und Steuerung bleiben ausgeblendet.")
      } else if let remote, !remote.device.controllable {
        Text("Spotify erlaubt für dieses Gerät keine Fernsteuerung.")
      } else if snapshot.song == nil && source == .apple {
        Text("Wähle in der Musik-App einen Titel aus und aktiviere die Steuerung danach erneut.")
      } else if snapshot.playback != .playing {
        Text("Titelwechsel sind während der Wiedergabe möglich.")
      }
    }
  }

  private func control(
    _ title: String, _ symbol: String, _ id: String, _ command: MusicCommand,
    _ snapshot: MusicSnapshot
  ) -> some View {
    let remote = spotify.playback
    return Button {
      if let remote {
        activation = Task { await spotify.send(command, shown: remote) }
      } else if source == .apple {
        model.send(command, shown: snapshot)
      }
    } label: {
      Label(title, systemImage: symbol)
        .labelStyle(.iconOnly).font(.title2)
        .frame(maxWidth: .infinity, minHeight: 52)
        .contentShape(Rectangle())
    }
    .disabled(!(remote?.allows(command) ?? snapshot.allows(command)))
    .accessibilityIdentifier("music.\(id)")
  }

  private func status(_ playback: MusicSnapshot.Playback) -> String {
    switch playback {
    case .playing: "Wiedergabe"
    case .paused: "Pausiert"
    case .stopped: "Gestoppt"
    case .interrupted: "Unterbrochen"
    case .seeking: "Spulen"
    }
  }

  private func publish() {
    ClusterFeed.shared.music =
      scenePhase == .active && shareTitle
      ? snapshot?.clusterLine(spotify: source == .spotify, artist: model.shareArtist) : nil
  }

  private func stop() {
    handlebar.disarm()
    activation?.cancel()
    activation = nil
    browser.cancel()
    picker = nil
    session.stop()
    clientID = ""
  }
}
