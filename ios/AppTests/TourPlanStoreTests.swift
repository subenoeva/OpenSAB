import Foundation
import Testing

@testable import OpenSAB

struct TourPlanStoreTests {
  private let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
  private var file: URL { folder.appending(path: "route.json") }
  private var sidecar: URL { file.appendingPathExtension("tourplan") }
  private var plan: TourPlan {
    TourPlan(
      departure: Date(timeIntervalSince1970: 1_798_000_000), speed: 55, pauses: 15,
      reversed: true, breaks: [.init(name: "Private Pause", meters: 200, minutes: 25)])
  }

  private func setup() async throws -> GPXRoute {
    let source = GPXStore(file: file)
    try await source.save(.example)
    return try #require(try await source.load())
  }

  @Test func staleViewCannotRestoreOrEraseBookmarks() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let route = try await setup()
    let old = TourProgressStore(route: route, file: file)
    let match = TrackMatcher(route: route).match(at: 100)
    try await GPXStore(file: file).delete()
    #expect(throws: GPXError.self) { try old.save(match, reversed: false, live: false) }
    #expect(!old.hasProgress)
    let replacement = try await setup()
    let current = TourProgressStore(route: replacement, file: file)
    try current.save(match, reversed: false, live: false)
    #expect(throws: GPXError.self) { try old.removeAll() }
    #expect(throws: GPXError.self) { try old.save(nil, reversed: false, live: false) }
    #expect(current.hasProgress)
  }

  @Test func roundTripIsIndependentFromTourProgress() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let route = try await setup()
    let store = TourPlanStore(route: route, file: file)
    let marks = TourProgressStore(route: route, file: file)
    let draft = plan
    #expect(try store.load() == nil)
    try store.save(draft)
    #expect(!marks.hasProgress)
    let data = try Data(contentsOf: sidecar)
    let record = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
    #expect(Set(record.keys) == ["version", "geometry", "plan"])
    #expect(!String(decoding: data, as: UTF8.self).contains(route.name))
    try marks.save(TrackMatcher(route: route).match(at: 100), reversed: false, live: false)
    try marks.removeAll()
    let loaded = try #require(try await GPXStore(file: file).load())
    #expect(try TourPlanStore(route: loaded, file: file).load() == draft)
    try marks.save(TrackMatcher(route: route).match(at: 150), reversed: false, live: false)
    try store.delete()
    try store.delete()
    #expect(try store.load() == nil && marks.hasProgress)
  }

  @Test func replacementAndDeletionInvalidateOldEditors() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let route = try await setup()
    let source = GPXStore(file: file)
    let old = TourPlanStore(route: route, file: file)
    let draft = plan
    try old.save(draft)
    let malformed = folder.appending(path: "broken.gpx")
    try Data("invalid".utf8).write(to: malformed)
    await #expect(throws: GPXError.self) { try await source.replace(with: malformed) }
    #expect(try old.load() == draft)
    // Even replacing a route with identical geometry clears the old plan.
    let interrupted = try Data(contentsOf: sidecar)
    try await source.save(route)
    #expect(!FileManager.default.fileExists(atPath: sidecar.path))
    let fresh = try #require(try await source.load())
    let current = TourPlanStore(route: fresh, file: file)
    try interrupted.write(to: sidecar)
    #expect(try current.load() == nil)
    let next = plan
    try current.save(next)
    #expect(throws: GPXError.store) { try old.save(draft) }
    #expect(throws: GPXError.delete) { try old.delete() }
    #expect(try old.load() == nil)
    #expect(try current.load() == next)
    try await source.delete()
    #expect(!FileManager.default.fileExists(atPath: sidecar.path))
    #expect(throws: GPXError.store) { try current.save(draft) }
  }

  @Test func blockedProgressDeletionPreservesPlan() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let route = try await setup()
    let store = TourPlanStore(route: route, file: file)
    let draft = plan
    try store.save(draft)
    let blocked = file.appendingPathExtension("progress-out-practice")
    try FileManager.default.createDirectory(at: blocked, withIntermediateDirectories: false)
    await #expect(throws: GPXError.delete) { try await GPXStore(file: file).delete() }
    #expect(try store.load() == draft)
  }

  @Test func invalidPlansNeverReplaceSavedData() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let route = try await setup()
    let store = TourPlanStore(route: route, file: file)
    let draft = plan
    try store.save(draft)
    var invalid = draft
    invalid.speed = 0
    #expect(throws: GPXError.store) { try store.save(invalid) }
    #expect(try store.load() == draft)
    var record = try #require(
      try JSONSerialization.jsonObject(with: Data(contentsOf: sidecar)) as? [String: Any])
    record["plan"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(invalid))
    try JSONSerialization.data(withJSONObject: record).write(to: sidecar)
    #expect(throws: GPXError.read) { try store.load() }
    record["version"] = 2
    record["plan"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(draft))
    try JSONSerialization.data(withJSONObject: record).write(to: sidecar)
    #expect(throws: GPXError.read) { try store.load() }
    try Data(repeating: 0, count: 32_769).write(to: sidecar)
    #expect(throws: GPXError.read) { try store.load() }
    try store.delete()
  }

  @Test func staleGeometryAndUnsafeSidecarsAreRejected() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let route = try await setup()
    try TourPlanStore(route: route, file: file).save(plan)
    let data = try Data(contentsOf: sidecar)
    let source = GPXStore(file: file)
    try await source.save(route.reversedForGuidance())
    let replacement = try #require(try await source.load())
    let store = TourPlanStore(route: replacement, file: file)
    try data.write(to: sidecar)
    #expect(try store.load() == nil)
    try store.delete()
    let files = FileManager.default
    try files.createDirectory(at: sidecar, withIntermediateDirectories: false)
    #expect(throws: GPXError.read) { try store.load() }
    #expect(throws: GPXError.delete) { try store.delete() }
    try files.removeItem(at: sidecar)
    let original = try Data(contentsOf: file)
    try files.createSymbolicLink(at: sidecar, withDestinationURL: file)
    #expect(throws: GPXError.read) { try store.load() }
    #expect(throws: GPXError.read) { try store.save(plan) }
    #expect(throws: GPXError.delete) { try store.delete() }
    #expect(try Data(contentsOf: file) == original)
  }

  @Test func rideCleanupAndBackupExcludePlans() async throws {
    defer { try? FileManager.default.removeItem(at: folder) }
    let rides = RideStore(folder: folder)
    let id = try await rides.saveRecording(GPXRoute.example.source)
    let route = try await rides.storedRoute(id)
    let url = try #require(route.storedFile)
    try TourPlanStore(route: route, file: url).save(plan)
    let archive = try await BackupStore(folder: folder).create(
      menu: CockpitLayout().stored, includeRides: true)
    let payload = try JSONDecoder().decode(LocalBackup.self, from: BackupZIP.unwrap(archive))
    #expect(payload.rides.map(\.id) == [id])
    let original = try #require(payload.rides.first)
    #expect(!String(decoding: original.json, as: UTF8.self).contains("Private Pause"))
    #expect(try await rides.list().count == 1)
    try await rides.delete(id)
    #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path).isEmpty)
  }
}
