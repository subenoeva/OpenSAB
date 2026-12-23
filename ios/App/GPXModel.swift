import Foundation
import Observation

/// Keep document access, XML parsing and local persistence off the UI thread.
actor GPXStore {
  let file: URL

  init(file: URL) { self.file = file }

  private func read(_ url: URL, maxBytes: Int = GPXReader.maxBytes) throws -> Data {
    guard url.isFileURL else { throw GPXError.read }
    let info = try url.resourceValues(forKeys: [
      .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey,
    ])
    guard info.isRegularFile == true, info.isSymbolicLink != true else { throw GPXError.read }
    if let size = info.fileSize, size > maxBytes { throw GPXError.size }
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    var data = Data()
    while let chunk = try handle.read(upToCount: min(65_536, maxBytes - data.count + 1)),
      !chunk.isEmpty
    {
      data.append(chunk)
      guard data.count <= maxBytes else { throw GPXError.size }
    }
    return data
  }

  func load() throws -> GPXRoute? {
    guard FileManager.default.fileExists(atPath: file.path) else { return nil }
    let version = TourPlanStore.SourceVersion(file)
    var route = try GPXRoute(
      JSONDecoder().decode(GPXSource.self, from: read(file, maxBytes: 8_000_000)))
    route.storedFile = file
    route.storedVersion = version
    return route
  }

  func replace(with url: URL, keepMeasurements: Bool = false) throws -> GPXRoute {
    let access = url.startAccessingSecurityScopedResource()
    defer { if access { url.stopAccessingSecurityScopedResource() } }
    var route = try GPXReader.parse(
      read(url), fallback: url.deletingPathExtension().lastPathComponent)
    if !keepMeasurements {
      let coordinates = route.source.segments.map { $0.map { GPXPoint(lat: $0.lat, lon: $0.lon) } }
      route = try GPXRoute(GPXSource(name: route.name, segments: coordinates, markers: route.source.markers))
    }
    route.storedVersion = try persist(route)
    route.storedFile = file
    return route
  }

  func save(_ route: GPXRoute) throws {
    _ = try persist(route)
  }

  private func persist(_ route: GPXRoute) throws -> TourPlanStore.SourceVersion? {
    do {
      var folder = file.deletingLastPathComponent()
      try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try folder.setResourceValues(values)
      let data = try JSONEncoder().encode(route.source)
      guard data.count <= 8_000_000 else { throw GPXError.store }
      return try TourPlanStore.fileLock.withLock {
        #if os(iOS)
          try data.write(to: file, options: [.atomic, .completeFileProtection])
        #else
          try data.write(to: file, options: .atomic)
        #endif
        // A failed import must not discard the old plan or progress.
        try? TourProgressStore.removeAll(for: file)
        try? TourPlanStore.remove(for: file)
        return TourPlanStore.SourceVersion(file)
      }
    } catch { throw GPXError.store }
  }

  func delete() throws {
    try TourPlanStore.fileLock.withLock {
      try TourProgressStore.removeAll(for: file)
      try TourPlanStore.remove(for: file)
      if FileManager.default.fileExists(atPath: file.path) {
        try FileManager.default.removeItem(at: file)
      }
    }
  }
}

@MainActor @Observable final class GPXModel {
  private let store: GPXStore
  private(set) var route = GPXRoute.example
  private(set) var isImported = false
  private(set) var hasStoredFile = false
  private(set) var isReplay = false
  private var savedImport: GPXRoute?
  private var queuedReplay: GPXRoute?
  private(set) var meters = 0.0
  private(set) var isPlaying = false
  private(set) var isBusy = false
  var error: String?
  var rate = 1
  @ObservationIgnored private var ticker: Task<Void, Never>?

  init(
    storeURL: URL = AppData.support.appending(path: "OpenSAB-GPX/route.json"),
    preview: GPXRoute? = nil
  ) {
    store = GPXStore(file: storeURL)
    // The map owns a separate, paused playhead. Never load a different simulation file over it.
    if let preview {
      route = preview
      isImported = !preview.isExample
      isReplay = true
      return
    }
    if FileManager.default.fileExists(atPath: storeURL.path) {
      isBusy = true
      hasStoredFile = true
      Task { [weak self] in await self?.restore() }
    }
  }

  private func restore() async {
    defer { finishLoading() }
    do {
      select(try await store.load())
    } catch {
      self.error =
        "Die gespeicherte Strecke konnte nicht geöffnet werden. Du kannst sie ersetzen oder löschen."
    }
  }

  func importFile(_ url: URL) async {
    guard !isBusy else { return }
    pause()
    isBusy = true
    error = nil
    defer { finishLoading() }
    do {
      select(try await store.replace(with: url))
    } catch {
      self.error = (error as? GPXError ?? .read).rawValue
    }
  }

  func deleteImport() async {
    guard !isBusy else { return }
    pause()
    isBusy = true
    error = nil
    defer { finishLoading() }
    do {
      try await store.delete()
      select(nil)
    } catch { self.error = GPXError.delete.rawValue }
  }

  private func select(_ imported: GPXRoute?) {
    savedImport = imported
    isReplay = false
    route = imported ?? .example
    isImported = imported != nil
    hasStoredFile = isImported
    meters = 0
  }

  private func finishLoading() {
    isBusy = false
    if let queuedReplay {
      self.queuedReplay = nil
      replay(queuedReplay)
    }
  }

  /// Replay in memory. Leave the user's separately imported simulation file alone.
  func replay(_ route: GPXRoute) {
    guard !isBusy else {
      queuedReplay = route
      return
    }
    pause()
    self.route = route
    isReplay = true
    isImported = !route.isExample
    meters = 0
    play()
  }

  func endReplay() {
    queuedReplay = nil
    guard isReplay else { return }
    pause()
    route = savedImport ?? .example
    isImported = savedImport != nil
    isReplay = false
    meters = 0
  }

  var progress: Double { meters / route.length }
  var hasArrived: Bool { meters >= route.length }
  var index: Int { route.index(at: meters) }
  var bearing: Double? { bearing(at: 0) }

  func bearing(at sampleIndex: Int) -> Double? {
    guard (0..<5).contains(sampleIndex), index + sampleIndex < route.legs.count else { return nil }
    return route.legs[index + sampleIndex].bearing
  }

  static func distance(_ meters: Double) -> String {
    if meters > 0 && meters < 1 { return "< 1 m" }
    if meters < 999.5 { return "\(Int(meters.rounded())) m" }
    return String(format: "%.1f km", locale: Locale(identifier: "de_DE"), meters / 1_000)
  }

  static func compass(_ degrees: Double) -> (abbreviation: String, name: String) {
    let names = [
      ("N", "Norden"), ("NO", "Nordosten"), ("O", "Osten"), ("SO", "Südosten"),
      ("S", "Süden"), ("SW", "Südwesten"), ("W", "Westen"), ("NW", "Nordwesten"),
    ]
    return names[Int((degrees / 45).rounded()) % names.count]
  }

  /// Keep imported names and coordinates out of the cockpit, logs and speech.
  var samples: [CockpitSample] {
    if hasArrived {
      return [
        CockpitSample(
          title: "Ziel erreicht", detail: "GPX · \(Self.distance(route.length))",
          speech: "Ziel der Simulation erreicht.")
      ]
    }
    let current = index
    return (current..<min(current + 5, route.legs.count)).map { i in
      let leg = route.legs[i]
      let point = i == route.legs.count - 1 ? "Ziel" : "Punkt \(leg.destinationNumber)"
      let direction = Self.compass(leg.bearing)
      let distance = Self.distance(leg.end - max(meters, leg.start))
      return CockpitSample(
        title: distance, detail: "\(direction.abbreviation) · \(point)",
        speech:
          "\(distance) Richtung \(direction.name) bis \(point == "Ziel" ? "zum Ziel" : point).")
    }
  }

  func play() {
    guard !isPlaying, !isBusy else { return }
    if hasArrived { meters = 0 }
    isPlaying = true
    ticker = Task { [weak self] in
      while !Task.isCancelled {
        do { try await Task.sleep(for: .milliseconds(500)) } catch { return }
        guard !Task.isCancelled, let self, self.isPlaying else { return }
        self.advance(seconds: 0.5)
      }
    }
  }

  func pause() {
    queuedReplay = nil
    ticker?.cancel()
    ticker = nil
    isPlaying = false
  }

  func advance(seconds: Double) {
    guard isPlaying, seconds.isFinite, seconds > 0 else { return }
    // Compress long tracks to at most two minutes per pass at normal demo speed.
    let duration = min(max(route.length / 50, 12), 120)
    seek(progress + seconds * Double(rate) / duration)
  }

  func seek(_ fraction: Double) {
    guard fraction.isFinite else { return }
    meters = min(1, max(0, fraction)) * route.length
    if hasArrived { pause() }
  }

  func next() {
    guard !hasArrived else { return }
    meters = route.legs[index].end
    if hasArrived { pause() }
  }

  func previous() {
    let i = min(index, route.legs.count - 1)
    meters = route.legs[i].start < meters ? route.legs[i].start : route.legs[max(0, i - 1)].start
  }
}
