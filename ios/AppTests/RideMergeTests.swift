import Foundation
import Testing

@testable import OpenSAB

struct RideMergeTests {
  private func points(_ start: Int, clock: Int = 0) -> [GPXPoint] {
    (0...20).map { offset in
      GPXPoint(
        lat: 0, lon: Double(start + offset) / 1000, elevation: Double(offset),
        time: Date(timeIntervalSince1970: Double(1_800_000_000 + clock + 10 * offset)))
    }
  }

  private let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
  private var rides: URL { root.appending(path: "rides") }
  private func cleanup() { try? FileManager.default.removeItem(at: root) }

  @Test func newIndependentRidePreservesOrderBreaksAndOriginals() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let a = GPXSource(name: "Erste", segments: [points(0), points(30, clock: 400)])
    let b = GPXSource(name: "Zweite", segments: [points(200, clock: 1000)])
    let first = try await store.saveRecording(a)
    let second = try await store.saveRecording(b)
    let preview = try await store.previewMerge([second, first], name: "  Meine Tour  ")
    #expect(preview.route.name == "Meine Tour")
    #expect(preview.route.source.segments == b.segments + a.segments)
    #expect(preview.route.source.rideBreaks == [1])
    #expect(preview.parts.last?.overlaps == true)
    #expect((preview.parts.last?.gap ?? 0) > 20_000)
    #expect(try await store.list().count == 2)
    let saved = try await store.saveMerge(preview)
    #expect(saved.id != first && saved.id != second)
    #expect(saved.pointCount == 63 && saved.rideCount == 2)
    #expect(try await store.saveMerge(preview).id == saved.id)
    #expect(try await store.list().count == 3)
    #expect(try await store.storedRoute(first).source == a)
    #expect(try await store.storedRoute(second).source == b)
    try await store.delete(first)
    try await store.delete(second)
    let analysis = try await store.load(saved.id)
    #expect(analysis.route.source == preview.route.source)
    #expect(analysis.total.duration == 600)
    #expect(analysis.route.legs.filter(\.startsSegment).count == 3)
    let expected = try GPXRoute(a).length + GPXRoute(b).length
    #expect(abs(analysis.route.length - expected) < 0.001)
    #expect(try analysis.route.reversedForGuidance().source.rideBreaks == [2])
  }

  @Test func sameEndpointIsStillASeparateSegmentAndPartialTimeStaysMissing() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let a = try await store.saveRecording(.init(name: "A", segments: [points(0)]))
    let bare = points(20).map { GPXPoint(lat: $0.lat, lon: $0.lon) }
    let b = try await store.saveRecording(.init(name: "B", segments: [bare]))
    let result = try await store.previewMerge([a, b], name: "Ohne Uhrzeit")
    #expect(result.parts.last?.gap == 0)
    #expect(result.parts.last?.overlaps == false)
    #expect(result.route.source.segments.count == 2)
    #expect(RideAnalysis(route: result.route).total.duration == nil)
  }

  @Test func badSelectionDeletedOrChangedSourcesAndCancellationLeaveNoCopy() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let first = try await store.saveRecording(.init(name: "A", segments: [points(0)]))
    let second = try await store.saveRecording(.init(name: "B", segments: [points(30)]))
    for ids in [[], [first], [first, first]] {
      await #expect(throws: RideMerge.Failure.selection) {
        try await store.previewMerge(ids, name: "Tour")
      }
    }
    for name in [" ", "Hi\nDort", String(repeating: "a", count: 97)] {
      await #expect(throws: RideMerge.Failure.name) {
        try await store.previewMerge([first, second], name: name)
      }
    }
    let preview = try await store.previewMerge([first, second], name: "Tag")
    let cancelled = Task {
      withUnsafeCurrentTask { $0?.cancel() }
      return try await store.saveMerge(preview)
    }
    await #expect(throws: CancellationError.self) { try await cancelled.value }
    #expect(try await store.list().count == 2)
    try await store.delete(second)
    await #expect(throws: RideMerge.Failure.missing) { try await store.saveMerge(preview) }
    _ = try await store.saveRecording(.init(name: "B", segments: [points(90)]), id: second)
    await #expect(throws: RideMerge.Failure.changed) { try await store.saveMerge(preview) }
    #expect(try await store.list().count == 2)
  }

  @Test func nestedMergeProtectsEveryStartAndEndAfterZipRoundTrip() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let first = try await store.saveRecording(.init(name: "Privat A", segments: [points(0)]))
    let second = try await store.saveRecording(.init(name: "Privat B", segments: [points(80)]))
    let third = try await store.saveRecording(.init(name: "Privat C", segments: [points(10)]))
    let pair = try await store.previewMerge([first, second], name: "Paar")
    let ab = try await store.saveMerge(pair)
    let nested = try await store.previewMerge([ab.id, third], name: "Privat ABC")
    let saved = try await store.saveMerge(nested)
    #expect(nested.route.source.rideBreaks == [1, 2])
    let archive = root.appending(path: "backup.zip")
    let backup = BackupStore(folder: rides)
    let payload = try await backup.create(menu: CockpitLayout().stored, includeRides: true)
    try payload.write(to: archive)
    let folder = root.appending(path: "restored")
    let restorer = BackupStore(folder: folder)
    let candidate = try await restorer.read(archive)
    #expect(candidate.version == 2)
    #expect(try await restorer.merge(candidate) == 5)
    let restored = try await RideStore(folder: folder).storedRoute(saved.id)
    #expect(restored.source == nested.route.source)
    let protected = try RideExport(restored, privacy: RidePrivacy(radius: 250))
    let endpoints = restored.source.segments.flatMap { [$0[0], $0[$0.count - 1]] }
    let visible = protected.analysis.route
    #expect(visible.source.rideBreaks == nil)
    #expect(visible.source.segments.count > 3)
    for point in visible.source.segments.joined() {
      #expect(endpoints.allSatisfy { point.leg(to: $0).meters > 250 })
      #expect(point.time == nil)
    }
    for format in [RideFormat.gpx, .geoJSON, .csv] {
      let text = try String(decoding: protected.data(format), as: UTF8.self)
      #expect(!text.contains("Privat") && !text.contains("rideBreaks"))
      #expect(!text.contains(saved.id.uuidString))
    }
    let open = try RideExport(restored, privacy: RidePrivacy(radius: 0))
    let parsed = try GPXReader.parse(open.data(.gpx), fallback: "Datei")
    #expect(parsed.source.segments.count == 3)
    #expect(parsed.legs.count == restored.legs.count)
  }

  @Test func backupVersionDependsOnIncludedBoundariesAndCannotBeDowngraded() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let first = try await store.saveRecording(.init(name: "A", segments: [points(0), points(30)]))
    let second = try await store.saveRecording(.init(name: "B", segments: [points(80)]))
    let backup = BackupStore(folder: rides)
    let menu = CockpitLayout().stored
    let archive = root.appending(path: "versions.zip")
    try await backup.create(menu: menu, includeRides: true).write(to: archive)
    let original = try await backup.read(archive)
    #expect(original.version == 1 && original.rides.count == 2)

    let preview = try await store.previewMerge([first, second], name: "Tour")
    _ = try await store.saveMerge(preview)
    try await backup.create(menu: menu, includeRides: false).write(to: archive)
    let settings = try await backup.read(archive)
    #expect(settings.version == 1 && settings.rides.isEmpty)
    try await backup.create(menu: menu, includeRides: true).write(to: archive)
    let combined = try await backup.read(archive)
    #expect(combined.version == 2 && combined.rides.count == 3)
    for wrong in [
      LocalBackup(version: 1, menu: menu, rides: combined.rides),
      LocalBackup(version: 2, menu: menu, rides: original.rides),
      LocalBackup(version: 3, menu: menu, rides: combined.rides),
    ] {
      try BackupZIP.wrap(JSONEncoder().encode(wrong)).write(to: archive)
      await #expect(throws: BackupError.invalid) { _ = try await backup.read(archive) }
    }
  }

  @Test func checksNestedCountAndMalformedBoundaries() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let segments = (0..<10).map { points($0 * 40) }
    let ten = try await store.saveRecording(
      .init(name: "Zehn", segments: segments, rideBreaks: Array(1...9)))
    let other = try await store.saveRecording(.init(name: "Elf", segments: [points(0)]))
    await #expect(throws: RideMerge.Failure.limit) {
      try await store.previewMerge([ten, other], name: "Zu viele")
    }
    for breaks in [[], [-1], [0], [1, 1], [2, 1], [10], [Int.max]] {
      #expect(throws: GPXError.read) {
        try GPXRoute(.init(name: "Fehler", segments: segments, rideBreaks: breaks))
      }
    }
    #expect(throws: GPXError.read) {
      try GPXRoute(.init(name: "Fehler", segments: [points(0), [], points(1)], rideBreaks: [1]))
    }
  }

  @Test func rejectsCombinedPointOverflow() async throws {
    defer { cleanup() }
    let store = RideStore(folder: rides)
    let points = (0...25_000).map { GPXPoint(lat: 0, lon: Double($0) / 100_000) }
    let a = try await store.saveRecording(.init(name: "A", segments: [points]))
    let b = try await store.saveRecording(.init(name: "B", segments: [points]))
    await #expect(throws: GPXError.pointLimit) {
      try await store.previewMerge([a, b], name: "Überlauf")
    }
    #expect(try await store.list().count == 2)
  }
}
