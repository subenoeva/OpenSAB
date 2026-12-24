import AuthenticationServices
import UIKit

@MainActor final class SpotifyBrowser {
  private final class Anchor: NSObject, ASWebAuthenticationPresentationContextProviding {
    let window: UIWindow
    init(_ window: UIWindow) { self.window = window }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
      window
    }
  }

  private var session: ASWebAuthenticationSession?
  private var anchor: Anchor?
  private var continuation: CheckedContinuation<URL, Error>?
  private var current: UUID?

  func signIn(_ url: URL) async throws -> URL {
    guard session == nil,
      let window = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene })
        .first(where: { $0.activationState == .foregroundActive })?.keyWindow
    else { throw SpotifyError.browser }
    let id = UUID()
    current = id
    anchor = Anchor(window)
    return try await withCheckedThrowingContinuation { continuation in
      self.continuation = continuation
      let browser = ASWebAuthenticationSession(
        url: url, callback: .customScheme(SpotifyLogin.scheme)
      ) { [weak self] callback, _ in
        Task { @MainActor in
          guard let self, self.current == id else { return }
          self.finish(callback)
        }
      }
      browser.prefersEphemeralWebBrowserSession = true
      browser.presentationContextProvider = anchor
      session = browser
      if !browser.start() { finish(nil, error: .browser) }
    }
  }

  private func finish(_ url: URL?, error: SpotifyError = .cancelled) {
    current = nil
    session = nil
    anchor = nil
    if let url {
      continuation?.resume(returning: url)
    } else {
      continuation?.resume(throwing: error)
    }
    continuation = nil
  }

  func cancel() {
    session?.cancel()
    finish(nil)
  }
}
