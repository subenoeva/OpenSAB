import AVFAudio
import Combine
import SwiftUI

struct HelmetListeners: ViewModifier {
  let audio: HelmetAudio
  @Environment(\.scenePhase) private var phase

  func body(content: Content) -> some View {
    content
      .onAppear { audio.setForeground(phase == .active) }
      .onChange(of: phase) { _, value in audio.setForeground(value == .active) }
      .onReceive(events(AVAudioSession.routeChangeNotification)) { event in
        let reason = event.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
        audio.refresh(
          previousOutputLost: reason
            == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue)
      }
      .onReceive(interruptions) { audio.interruption($0) }
      .onReceive(events(AVAudioSession.mediaServicesWereLostNotification)) { _ in
        audio.mediaServices(lost: true)
      }
      .onReceive(events(AVAudioSession.mediaServicesWereResetNotification)) { _ in
        audio.mediaServices(lost: false)
      }
  }

  /// A recommendation only re-enables the controls. It never resumes an old cue.
  private var interruptions: AnyPublisher<Bool, Never> {
    if #available(iOS 27, *) {
      let interruption = events(AVAudioSession.didBecomeInactiveNotification)
        .filter { event in
          let context =
            event.userInfo?[AVAudioSession.deactivationContextKey]
            as? AVAudioSession.DeactivationContext
          return context?.source != .app
        }
        .map { _ in true }
      let available = events(AVAudioSession.resumptionRecommendationNotification)
        .merge(with: events(AVAudioSession.didBecomeActiveNotification))
        .map { _ in false }
      return interruption.merge(with: available).eraseToAnyPublisher()
    }
    return events(AVAudioSession.interruptionNotification).map { event in
      let type = event.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
      return type != AVAudioSession.InterruptionType.ended.rawValue
    }.eraseToAnyPublisher()
  }

  private func events(_ name: Notification.Name) -> some Publisher<Notification, Never> {
    NotificationCenter.default.publisher(for: name).receive(on: DispatchQueue.main)
  }
}

struct HelmetAudioView: View {
  let audio: HelmetAudio
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        Section {
          Label(
            audio.route?.label ?? "Keine eindeutige Ausgabe",
            systemImage: audio.route?.kind == .bluetooth ? "headphones" : "speaker.wave.2"
          )
          .font(.headline)
          .privacySensitive()
          .accessibilityIdentifier("helmet.output")
          if let status = audio.status { Text(status) }
          Button("Ausgabe aktualisieren", systemImage: "arrow.clockwise") { audio.recheck() }
            .accessibilityIdentifier("helmet.refresh")
        } header: {
          Text("Aktuelle iOS-Ausgabe")
        } footer: {
          Text(
            "Wähle das Headset im Kontrollzentrum. Die Motorradverbindung allein reicht nicht aus."
          )
          .lineLimit(nil)
          .fixedSize(horizontal: false, vertical: true)
        }

        Section {
          Text("„\(CockpitSpeech.phrase)“")
          Button("Ansage testen", systemImage: "play.fill") { audio.test() }
            .disabled(!audio.available)
            .accessibilityIdentifier("helmet.test")
          if audio.sampleRequested {
            Button("Stopp", systemImage: "stop.fill") { audio.stopTest() }
              .accessibilityIdentifier("helmet.stop")
          }
        } header: {
          Text("Hörprobe im Stand")
        } footer: {
          Text(
            "Prüfe zuerst die Lautstärke. Höre selbst nach, ob die Stimme im Helm ankommt. Die Probe ändert die Einstellung für Sprachhinweise nicht."
          )
          .lineLimit(nil)
          .fixedSize(horizontal: false, vertical: true)
        }
      }
      .navigationTitle("Audioausgabe")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button("Fertig") {
            audio.stopTest()
            dismiss()
          }.accessibilityIdentifier("helmet.done")
        }
      }
    }
    .onDisappear { audio.setChecking(false) }
  }
}
