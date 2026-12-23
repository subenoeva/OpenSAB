import Foundation
import ImageIO
import SwiftUI
import UniformTypeIdentifiers

/// The app only keeps flattened preview pages. No input filename, EXIF data,
/// embedded PDF attachments, scripts or external links are copied into the archive.
struct ServiceReceipt: Sendable {
  enum Issue: LocalizedError {
    case unsupported, size, read

    var errorDescription: String? {
      switch self {
      case .unsupported: "Wähle ein JPEG, PNG oder ungeschütztes PDF mit bis zu fünf Seiten."
      case .size: "Der Beleg ist zu groß. Wähle eine kleinere Datei mit höchstens 10 MB."
      case .read: "Der Beleg lässt sich nicht lesen. Prüfe die Datei und versuche es erneut."
      }
    }
  }

  static let inputLimit = 10_000_000
  static let archiveLimit = 16_000_000
  private static let edge = 2048
  let pages: [Data]

  init(importing data: Data) throws {
    guard !data.isEmpty, data.count <= Self.inputLimit else { throw Issue.size }
    if data.starts(with: "%PDF-".utf8) {
      guard let provider = CGDataProvider(data: data as CFData),
        let document = CGPDFDocument(provider), !document.isEncrypted,
        (1...5).contains(document.numberOfPages)
      else { throw Issue.unsupported }
      pages = try (1...document.numberOfPages).map { number in
        try Task.checkCancellation()
        guard let page = document.page(at: number) else { throw Issue.read }
        let box = page.getBoxRect(.cropBox)
        guard box.width.isFinite, box.height.isFinite,
          (1...50_000).contains(box.width), (1...50_000).contains(box.height),
          box.minX.isFinite, box.minY.isFinite
        else { throw Issue.unsupported }
        let scale = CGFloat(Self.edge) / max(box.width, box.height)
        let rotated = page.rotationAngle % 180 != 0
        let width = Int(((rotated ? box.height : box.width) * scale).rounded())
        let height = Int(((rotated ? box.width : box.height) * scale).rounded())
        return try Self.jpeg(width: width, height: height) { context, rect in
          context.concatenate(
            page.getDrawingTransform(.cropBox, rect: rect, rotate: 0, preserveAspectRatio: true))
          context.drawPDFPage(page)
        }
      }
    } else {
      guard let source = CGImageSourceCreateWithData(data as CFData, nil),
        let type = CGImageSourceGetType(source) as String?,
        [UTType.jpeg.identifier, UTType.png.identifier].contains(type),
        CGImageSourceGetCount(source) == 1, CGImageSourceGetStatus(source) == .statusComplete,
        let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
        let width = properties[kCGImagePropertyPixelWidth] as? Int,
        let height = properties[kCGImagePropertyPixelHeight] as? Int,
        (1...20_000).contains(width), (1...20_000).contains(height), width * height <= 50_000_000
      else { throw Issue.unsupported }
      let options: [CFString: Any] = [
        kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceCreateThumbnailWithTransform: true,
        kCGImageSourceThumbnailMaxPixelSize: Self.edge,
      ]
      guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
        CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete
      else { throw Issue.read }
      pages = [try Self.jpeg(width: image.width, height: image.height) { $0.draw(image, in: $1) }]
    }
    guard pages.reduce(0, { $0 + $1.count }) < Self.archiveLimit - 1024 else { throw Issue.size }
  }

  private static func jpeg(
    width: Int, height: Int, draw: (CGContext, CGRect) -> Void
  ) throws -> Data {
    guard (1...edge).contains(width), (1...edge).contains(height),
      let context = CGContext(
        data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
    else { throw Issue.read }
    let rect = CGRect(x: 0, y: 0, width: width, height: height)
    context.setFillColor(gray: 1, alpha: 1)
    context.fill(rect)
    draw(context, rect)
    let buffer = NSMutableData()
    guard let image = context.makeImage(),
      let target = CGImageDestinationCreateWithData(
        buffer, UTType.jpeg.identifier as CFString, 1, nil)
    else { throw Issue.read }
    CGImageDestinationAddImage(
      target, image, [kCGImageDestinationLossyCompressionQuality: 0.88] as CFDictionary)
    guard CGImageDestinationFinalize(target) else { throw Issue.read }
    return buffer as Data
  }

  init(archive: Data) throws {
    guard archive.count <= Self.archiveLimit else { throw Issue.size }
    pages = try PropertyListDecoder().decode([Data].self, from: archive)
    guard (1...5).contains(pages.count),
      pages.allSatisfy({ page in
        guard let source = CGImageSourceCreateWithData(page as CFData, nil),
          CGImageSourceGetType(source) as String? == UTType.jpeg.identifier,
          CGImageSourceGetStatus(source) == .statusComplete,
          let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = props[kCGImagePropertyPixelWidth] as? Int,
          let height = props[kCGImagePropertyPixelHeight] as? Int
        else { return false }
        return (1...Self.edge).contains(width) && (1...Self.edge).contains(height)
      })
    else { throw Issue.read }
  }
}

struct ServiceReceiptArchive: Sendable {
  let folder: URL

  init(index: URL) {
    folder = index.deletingLastPathComponent().appending(path: index.lastPathComponent + "-Belege")
  }

  func file(_ id: UUID) -> URL {
    folder.appending(path: id.uuidString + ".receipt")
  }

  func write(_ receipt: ServiceReceipt, id: UUID) throws {
    var directory = folder
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try directory.setResourceValues(values)
    let bytes = try PropertyListEncoder().encode(receipt.pages)
    guard bytes.count <= ServiceReceipt.archiveLimit else { throw ServiceReceipt.Issue.size }
    try bytes.write(to: file(id), options: [.atomic, .completeFileProtection])
  }

  /// Called only against a successfully read or committed index.
  func prune(keeping ids: Set<UUID>) throws {
    let manager = FileManager.default
    let paths: [URL]
    do {
      paths = try manager.contentsOfDirectory(
        at: folder, includingPropertiesForKeys: [.isRegularFileKey])
    } catch CocoaError.fileReadNoSuchFile { return }
    for path in paths {
      guard let id = UUID(uuidString: path.deletingPathExtension().lastPathComponent),
        path.lastPathComponent == file(id).lastPathComponent, !ids.contains(id),
        try path.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true
      else { continue }
      try manager.removeItem(at: path)
    }
  }
}

actor ServiceReceiptReader {
  func load(_ url: URL, importing: Bool) throws -> ServiceReceipt {
    let access = importing && url.startAccessingSecurityScopedResource()
    defer { if access { url.stopAccessingSecurityScopedResource() } }
    var failure: NSError?
    var result: Data?
    var problem: ServiceReceipt.Issue = .read
    let limit = importing ? ServiceReceipt.inputLimit : ServiceReceipt.archiveLimit
    NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &failure) { file in
      do {
        let info = try file.resourceValues(forKeys: [
          .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey,
        ])
        guard info.isRegularFile == true, info.isSymbolicLink == false else { return }
        guard (info.fileSize ?? 0) <= limit else {
          problem = .size
          return
        }
        let input = try FileHandle(forReadingFrom: file)
        defer { try? input.close() }
        var bytes = Data()
        while let block = try input.read(upToCount: 65_536), !block.isEmpty {
          guard bytes.count + block.count <= limit else {
            problem = .size
            return
          }
          bytes.append(block)
        }
        result = bytes
      } catch { problem = .read }
    }
    guard failure == nil, let result else { throw problem }
    try Task.checkCancellation()
    return try importing ? ServiceReceipt(importing: result) : ServiceReceipt(archive: result)
  }
}
