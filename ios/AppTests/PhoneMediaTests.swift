import Foundation
import Testing

@testable import OpenSAB

struct PhoneMediaTests {
  @Test func threeFixedMediaActionsAndNoSharedData() throws {
    let bundleID = try #require(Bundle.main.bundleIdentifier).lowercased()
    let names = ["OpenSAB Back", "OpenSAB Play", "OpenSAB Next"]
    #expect(PhoneMedia.Command.allCases.map(\.rawValue) == names)
    for command in PhoneMedia.Command.allCases {
      var media = PhoneMedia()
      #expect(media.begin(command, enabled: false) == nil)
      let requestValue = media.begin(command, enabled: true)
      let request = try #require(requestValue)
      let parts = try #require(URLComponents(url: request.url, resolvingAgainstBaseURL: false))
      #expect(parts.scheme == "shortcuts")
      #expect(parts.host == "x-callback-url")
      #expect(parts.path == "/run-shortcut")
      let items = try #require(parts.queryItems)
      #expect(items.map(\.name) == ["name", "x-success", "x-cancel", "x-error"])
      #expect(items.first?.value == command.rawValue)
      for result in PhoneMedia.Result.allCases {
        let callback = try #require(items.first { $0.name == "x-" + result.rawValue }?.value)
        #expect(
          callback
            == "\(bundleID).media://return/\(request.id.uuidString)/\(result.rawValue)")
      }
      #expect(media.begin(.toggle, enabled: true) == nil)
      #expect(media.pending == request)
    }
  }

  @Test func callbacksOnlyCloseMatchingRequestAndIgnorePlayerData() throws {
    for result in PhoneMedia.Result.allCases {
      var media = PhoneMedia()
      let firstValue = media.begin(.next, enabled: true)
      let first = try #require(firstValue)
      let valid = first.callback(result)
      for invalid in [
        valid + "/extra", valid + "#other", valid.replacingOccurrences(of: "return", with: "other"),
        valid.replacingOccurrences(of: PhoneMedia.scheme, with: SpotifyLogin.scheme),
        valid.replacingOccurrences(of: first.id.uuidString, with: UUID().uuidString),
        valid.replacingOccurrences(of: "://return", with: "://name@return"),
      ] {
        media.receive(try #require(URL(string: invalid)))
        #expect(media.pending == first)
        #expect(media.notice == nil)
      }
      let url = try #require(URL(string: valid + "?result=private123&errorMessage=private456"))
      media.receive(url)
      #expect(media.pending == nil)
      let notice = try #require(media.notice)
      #expect(!notice.contains("private"))
      media.receive(url)
      #expect(media.pending == nil)
      let secondValue = media.begin(.toggle, enabled: true)
      let second = try #require(secondValue)
      #expect(first.id != second.id)
      media.receive(url)
      media.timeout(first.id)
      media.unavailable(first.id)
      #expect(media.pending == second)
      #expect(media.notice == nil)
    }
  }

  @Test func failureAndTimeoutNeverRepeatACommand() throws {
    var media = PhoneMedia()
    let firstValue = media.begin(.previous, enabled: true)
    let first = try #require(firstValue)
    media.unavailable(first.id)
    #expect(media.pending == nil)
    #expect(media.notice?.contains("installiert") == true)
    let secondValue = media.begin(.toggle, enabled: true)
    let second = try #require(secondValue)
    media.timeout(second.id)
    #expect(media.pending == nil)
    let message = try #require(media.notice)
    #expect(message.contains("Keine Rückmeldung"))
    media.receive(try #require(URL(string: second.callback(.success))))
    #expect(media.notice == message)
    #expect(media.pending == nil)
  }

  @Test func dedicatedReturnSchemeAndOptionalSignedTemplates() throws {
    let registrations = try #require(
      Bundle.main.object(forInfoDictionaryKey: "CFBundleURLTypes") as? [[String: Any]])
    let schemes = registrations.flatMap { $0["CFBundleURLSchemes"] as? [String] ?? [] }
    #expect(schemes.contains(PhoneMedia.scheme))
    #expect(PhoneMedia.scheme != SpotifyLogin.scheme)
    let files = PhoneMedia.Command.allCases.compactMap(\.file)
    guard !files.isEmpty else { return }
    #expect(files.count == PhoneMedia.Command.allCases.count)
    for command in PhoneMedia.Command.allCases {
      let file = try #require(command.file)
      #expect(file.lastPathComponent == command.rawValue + ".shortcut")
      let data = try Data(contentsOf: file)
      #expect(data.starts(with: Data("AEA1".utf8)))
    }
  }
}
