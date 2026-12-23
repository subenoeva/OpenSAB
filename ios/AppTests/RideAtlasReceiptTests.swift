import Foundation
import Testing
import UIKit

@testable import OpenSAB

@MainActor struct RideAtlasReceiptTests {
  private func route(_ longitudes: [Double]) throws -> GPXRoute {
    try GPXRoute(
      GPXSource(name: "Private Route", segments: [longitudes.map { GPXPoint(lat: 0, lon: $0) }]))
  }

  @Test func atlasRejectsOtherRidesBoundariesAndCrossings() throws {
    let ride = try route([0, 0.02, 0.05, 0.07, 0.1])
    let other = try route([0.03, 0.5])
    var atlas = RideAtlas()
    try atlas.add(ride, centers: RideAtlas.boundaries(other), radius: 500)
    let visible = ride.legs[2]
    #expect(atlas.rides == 1)
    #expect(abs(atlas.meters - (visible.end - visible.start)) < 0.01)
    #expect(Set(atlas.cells.keys) == [RideAtlas.Cell(visible.from), RideAtlas.Cell(visible.to)])
    let text = try #require(atlas.recap(year: 2026))
    #expect(text.contains("2026"))
    #expect(!text.contains("Private"))
    #expect(!text.contains("0.07"))
    #expect(!text.contains(GPXModel.distance(ride.length)))
  }

  @Test func atlasHidesCombinedSectionsAndCountsEachFieldOncePerFile() throws {
    let section = try route([0, 0.02, 0.021, 0.022, 0.03])
    var atlas = RideAtlas()
    try atlas.add(section, centers: [], radius: 500)
    #expect(atlas.cells.count == 1)
    #expect(atlas.cells.values.first == 1)
    let merged = try GPXRoute(
      .init(
        name: "Blöcke",
        segments: section.source.segments + [
          [
            GPXPoint(lat: 0, lon: 0.021), GPXPoint(lat: 0, lon: 0.5),
          ]
        ], rideBreaks: [1]))
    var hidden = RideAtlas()
    try hidden.add(merged, centers: [], radius: 500)
    #expect(hidden.cells.isEmpty)
    #expect(hidden.recap(year: 2026) == nil)
    #expect(RideAtlas.Cell(.init(lat: 0, lon: 180)) == RideAtlas.Cell(.init(lat: 0, lon: -180)))
  }

  @Test func atlasRejectsChangedBoundariesAndReplacedSourceFiles() async throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = RideStore(folder: folder)
    let id = try await store.saveRecording(route([0, 0.02, 0.04, 0.06]).source)
    let original = try await store.storedRoute(id)
    let source = try RideAtlas.Source(original)
    #expect(source.unchanged)
    var changed = try route([0, 0.02, 0.04, 0.07])
    changed.storedFile = original.storedFile
    changed.storedVersion = original.storedVersion
    #expect(try RideAtlas.Source(changed) != source)
    try Data("changed".utf8).write(to: source.file, options: .atomic)
    #expect(!source.unchanged)
  }

  private func png() -> Data {
    UIGraphicsImageRenderer(size: CGSize(width: 40, height: 40)).pngData { context in
      UIColor.orange.setFill()
      context.fill(CGRect(x: 0, y: 0, width: 40, height: 40))
    }
  }

  private func pdf(pages: Int) -> Data {
    let bounds = CGRect(x: 0, y: 0, width: 80, height: 120)
    return UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
      for _ in 0..<pages {
        context.beginPage()
        context.cgContext.fill(bounds)
      }
    }
  }

  @Test func receiptsFlattenImagesAndPDFAndRejectInvalidInput() throws {
    let image = try ServiceReceipt(importing: png())
    let jpeg = try #require(image.pages.first)
    #expect(jpeg.starts(with: [0xff, 0xd8]))
    #expect(try ServiceReceipt(importing: jpeg).pages.count == 1)
    let document = try ServiceReceipt(importing: pdf(pages: 2))
    #expect(document.pages.count == 2)
    #expect(document.pages.allSatisfy { $0.starts(with: [0xff, 0xd8]) })
    for invalid in [
      Data(), Data("not an image".utf8), pdf(pages: 6),
      Data(count: ServiceReceipt.inputLimit + 1),
    ] {
      #expect(throws: ServiceReceipt.Issue.self) { _ = try ServiceReceipt(importing: invalid) }
    }
  }

  @Test func receiptReplacementRollbackDeletionAndUnreadableIndex() async throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appending(path: "bike.json")
    let store = MaintenanceStore(file: file)
    let task = MaintenanceTask(kind: .oil, dueKM: 500).completed(at: 500)
    let record = try #require(ServiceRecord(task: task))
    let bike = MaintenanceBike(id: UUID(), name: "Test", kilometers: 500, history: [record])
    try store.save(bike)
    let data = try ServiceReceipt(importing: png())
    try store.editService(bike: bike, record: record, replacement: data)
    store.reload()
    let saved = try #require(store.bikes.first)
    var entry = try #require(saved.history?.first)
    let id = try #require(entry.receiptID)
    let path = store.receipts.file(id)
    let restored = try await ServiceReceiptReader().load(path, importing: false)
    #expect(restored.pages == data.pages)
    #expect(
      !String(decoding: try JSONEncoder().encode(BackupBike(saved)), as: UTF8.self).contains(
        id.uuidString))
    #expect(throws: MaintenanceStore.Failure.self) {
      try store.editService(bike: bike, record: record, replacement: data)
    }
    entry.cents = -1
    #expect(throws: MaintenanceStore.Failure.self) {
      try store.editService(bike: saved, record: entry, replacement: data)
    }
    #expect(
      try FileManager.default.contentsOfDirectory(atPath: store.receipts.folder.path).count == 1)
    entry.cents = 12
    try store.editService(bike: saved, record: entry, replacement: data)
    #expect(!FileManager.default.fileExists(atPath: path.path))
    let replaced = try #require(store.bikes.first)
    let second = try #require(replaced.history?.first?.receiptID)
    let newPath = store.receipts.file(second)
    try Data("unreadable".utf8).write(to: file)
    store.reload()
    #expect(store.unreadable)
    #expect(FileManager.default.fileExists(atPath: newPath.path))
    try store.erase()
    #expect(!FileManager.default.fileExists(atPath: newPath.path))
    #expect(!store.receiptCleanupPending)
  }

  @Test func attachmentRemovalHistoryAndBikeDeletionPruneFiles() throws {
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = MaintenanceStore(file: folder.appending(path: "bike.json"))
    let task = MaintenanceTask(kind: .oil, dueKM: 100).completed(at: 100)
    let record = try #require(ServiceRecord(task: task))
    let bike = MaintenanceBike(id: UUID(), name: "Test", kilometers: 100, history: [record])
    let image = try ServiceReceipt(importing: png())
    for method in 1...3 {
      try store.save(bike)
      try store.editService(bike: bike, record: record, replacement: image)
      var current = try #require(store.bikes.first)
      let id = try #require(current.history?.first?.receiptID)
      let path = store.receipts.file(id)
      #expect(FileManager.default.fileExists(atPath: path.path))
      switch method {
      case 1: try store.editService(bike: current, record: record, replacement: nil)
      case 2:
        current.history = []
        try store.save(current)
      default: try store.delete(current)
      }
      #expect(!FileManager.default.fileExists(atPath: path.path))
    }
  }
}
