import Foundation
import SABSession
import Testing

@testable import OpenSAB

@MainActor struct SessionHistoryTests {
  private func withStore(_ action: (SessionHistory, URL, UserDefaults) throws -> Void) throws {
    let suite = UUID().uuidString
    let preferences = try #require(UserDefaults(suiteName: suite))
    let folder = URL.temporaryDirectory.appending(path: suite)
    let file = folder.appending(path: "history.json")
    defer {
      preferences.removePersistentDomain(forName: suite)
      try? FileManager.default.removeItem(at: folder)
    }
    let history = SessionHistory(file: file, settings: preferences, build: 17)
    try action(history, file, preferences)
  }

  @Test func explicitOptInCoversOnlyNewCompletedAttempts() throws {
    try withStore { history, file, _ in
      let session = Session(simulation: true)
      #expect(!history.enabled && !history.unavailable)
      history.begin(session: session)
      session.connectingToDevice()
      history.setEnabled(true)
      session.cancelConnection()
      history.record(session: session, diagnostic: false)
      history.begin(session: session)
      session.connectingToDevice()
      history.setEnabled(false)
      history.setEnabled(true)
      session.connectionFailed(.timeout)
      history.record(session: session, diagnostic: false)
      #expect(history.rows.isEmpty)
      #expect(!FileManager.default.fileExists(atPath: file.path))
    }
  }

  @Test func summaryAllowlistAndOneShotCompletion() throws {
    try withStore { _, file, preferences in
      var now = ContinuousClock.now
      let history = SessionHistory(file: file, settings: preferences, build: 17, now: { now })
      let session = Session(simulation: false)
      let btu = SimulatedBTU()
      history.setEnabled(true)
      history.begin(session: session)
      session.begin(btu, profile: btu.profile, vault: btu.vault, diagnostic: true)
      history.record(session: session, diagnostic: true)
      #expect(history.rows.isEmpty)
      now = now.advanced(by: .milliseconds(7500))
      session.stop()
      history.record(session: session, diagnostic: true)
      history.record(session: session, diagnostic: true)
      #expect(
        history.rows.map(\.value) == [
          .init(build: 17, kind: .services, seconds: 7, outcome: .reached, inputs: 0)
        ])
      let data = try Data(contentsOf: file)
      let payload = try #require(try JSONSerialization.jsonObject(with: data) as? [[String: Any]])
      #expect(Set(payload[0].keys) == ["build", "kind", "seconds", "outcome", "inputs"])
      let reopened = SessionHistory(file: file, settings: preferences)
      #expect(reopened.enabled)
      #expect(reopened.rows.map(\.value) == history.rows.map(\.value))
    }
  }

  @Test func reconnectBoundSelectiveDeleteAndErase() throws {
    try withStore { history, file, _ in
      let session = Session(simulation: true)
      history.setEnabled(true)
      for index in 0...SessionHistory.capacity {
        history.begin(session: session)
        session.connectingToDevice()
        if index == SessionHistory.capacity {
          session.cancelConnection()
        } else {
          session.connectionFailed(.timeout)
        }
        history.record(session: session, diagnostic: false)
      }
      #expect(history.rows.count == 25)
      #expect(history.rows.first?.value.kind == .simulation)
      #expect(history.rows.first?.value.outcome == .cancelled)
      let first = try #require(history.rows.first?.id)
      history.delete(first)
      history.delete(first)
      history.reload()
      #expect(history.rows.count == 24)
      #expect(history.rows.allSatisfy { $0.value.outcome == .failure })
      history.erase()
      #expect(history.rows.isEmpty && !FileManager.default.fileExists(atPath: file.path))
    }
  }

  @Test func malformedHistoryIsNeverOverwrittenByANewAttempt() throws {
    try withStore { history, file, _ in
      try FileManager.default.createDirectory(
        at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
      let bytes = Data("invalid".utf8)
      try bytes.write(to: file)
      history.reload()
      #expect(history.unavailable)
      let session = Session(simulation: false)
      history.setEnabled(true)
      history.begin(session: session)
      session.connectionFailed(.timeout)
      history.record(session: session, diagnostic: false)
      #expect(try Data(contentsOf: file) == bytes)
      history.erase()
      #expect(!history.unavailable)
    }
  }
}

extension SessionHistoryTests {
  @Test func delayedWriteOnlyOnceAndShareAllowlist() throws {
    try withStore { history, file, _ in
      history.setEnabled(true)
      try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
      try Data("unreadable".utf8).write(to: file)
      history.reload()
      let session = Session(simulation: true)
      history.begin(session: session)
      session.connectingToDevice()
      session.connectionFailed(.timeout)
      history.record(session: session, diagnostic: false)
      #expect(history.unavailable && history.rows.isEmpty && history.pendingCount == 1)
      try Data("[]".utf8).write(to: file)
      history.retryAfterUnlock()
      history.retryAfterUnlock()
      #expect(history.rows.count == 1 && history.pendingCount == 0)
      let attempt = try #require(history.rows.first?.value)
      #expect(attempt.sharedText == "OpenSAB iOS build 17 · simulation · \(attempt.seconds) s · 0 inputs · failed")
    }
  }
}

extension SessionHistoryTests {
  @Test(arguments: [true, false])
  func optOutAndEraseDropDeferredWork(erase: Bool) throws {
    try withStore { history, file, _ in
      history.setEnabled(true)
      try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
      try Data("unreadable".utf8).write(to: file)
      history.reload()
      let session = Session(simulation: true)
      history.begin(session: session)
      session.connectingToDevice()
      session.cancelConnection()
      history.record(session: session, diagnostic: false)
      #expect(history.pendingCount == 1)
      if erase { history.erase() } else { history.setEnabled(false) }
      #expect(history.pendingCount == 0)
      try Data("[]".utf8).write(to: file)
      history.setEnabled(true)
      history.retryAfterUnlock()
      history.reload()
      #expect(history.rows.isEmpty)
    }
  }
}
