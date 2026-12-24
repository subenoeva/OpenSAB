import SwiftUI
import UniformTypeIdentifiers

extension RideFormat {
  var contentType: UTType {
    switch self {
    case .gpx: UTType(filenameExtension: "gpx") ?? .xml
    case .geoJSON: UTType(filenameExtension: "geojson") ?? .json
    case .csv: .commaSeparatedText
    case .postcard: .png
    }
  }
}

struct RideDocument: FileDocument {
  static let readableContentTypes = RideFormat.allCases.map(\.contentType)
  let data: Data

  init(data: Data) { self.data = data }

  init(configuration: ReadConfiguration) throws {
    guard let data = configuration.file.regularFileContents else { throw GPXError.read }
    self.data = data
  }

  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: data)
  }
}

private actor RideExportWorker {
  func process(_ route: GPXRoute, _ privacy: RidePrivacy) throws -> RideExport {
    try Task.checkCancellation()
    return try RideExport(route, privacy: privacy)
  }

  func encode(_ export: RideExport, format: RideFormat) throws -> Data {
    try export.data(format)
  }
}

struct RideExportView: View {
  let route: GPXRoute
  @State private var worker = RideExportWorker()
  @State private var radius = 500
  @State private var extra = false
  @State private var stop = 0.5
  @State private var format = RideFormat.postcard
  @State private var preview: RideExport?
  @State private var postcard: UIImage?
  @State private var clipped = false
  @State private var encoding = false
  @State private var document: RideDocument?
  @State private var choosing = false
  @State private var error = false
  @State private var saved = false

  private var stopIndex: Int { min(route.index(at: stop * route.length), route.legs.count - 1) }
  private var privacy: RidePrivacy {
    RidePrivacy(radius: radius, stopIndex: radius > 0 && extra ? stopIndex : nil)
  }

  var body: some View {
    List {
      Section {
        Picker("Dateiformat", selection: $format) {
          ForEach(RideFormat.allCases) { item in Text(item.rawValue).tag(item) }
        }.accessibilityIdentifier("rides.format")
        if let preview, preview.privacy == privacy {
          if format == .postcard, let postcard {
            Image(uiImage: postcard).resizable().scaledToFit()
              .accessibilityIdentifier("rides.postcard")
              .accessibilityLabel("Postkarte · \(GPXModel.distance(preview.analysis.route.length))")
          } else {
            GPXSketch(route: preview.analysis.route, meters: preview.analysis.route.length)
              .frame(height: 180)
              .background(
                Color(red: 0.06, green: 0.11, blue: 0.18), in: RoundedRectangle(cornerRadius: 16))
            LabeledContent(
              "Sichtbare Strecke", value: GPXModel.distance(preview.analysis.route.length))
          }
        } else {
          // Keep the controls still while dragging. Never display an image
          // produced with the previous privacy settings during recomputation.
          Group {
            if format == .postcard {
              Color.clear.aspectRatio(4 / 5, contentMode: .fit)
            } else {
              Color.clear.frame(height: 180)
            }
          }.overlay {
            if clipped {
              Label(
                "Außerhalb der Zonen verbleibt kein zusammenhängendes Punktpaar. Verkleinere den Radius, wenn du mehr zeigen möchtest.",
                systemImage: "eye.slash")
            } else {
              ProgressView("Vorschau wird erstellt …")
            }
          }
        }
      } header: {
        Text("Exportvorschau")
      } footer: {
        Text(
          format == .postcard
            ? "Das Bild enthält die sichtbare Streckenform und daraus berechnete Werte, ohne Ortsnamen oder Zeitstempel."
            : "Die Datei enthält die sichtbaren Koordinaten und vorhandene Höhen, ohne Namen oder Zeitstempel."
        )
      }
      zones
      if let preview, preview.privacy == privacy {
        Section {
          if encoding {
            ProgressView("Datei wird erstellt …")
          } else {
            Button("\(format.rawValue) sichern", systemImage: "square.and.arrow.down") {
              Task { await save(preview) }
            }
            .accessibilityIdentifier("rides.save")
            if format == .postcard, let postcard {
              let card = Image(uiImage: postcard)
              ShareLink(item: card, preview: SharePreview("OpenSAB", image: card)) {
                Label("Postkarte teilen", systemImage: "square.and.arrow.up")
              }.accessibilityIdentifier("rides.share")
            }
            if saved {
              Label("Gesichert", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
            }
          }
        } footer: {
          Text(
            "Prüfe die Vorschau. Die Form einer Strecke kann auch mit ausgeblendeten Punkten wiedererkennbar sein. Wer die Datei erhält, bestimmst du beim Sichern oder Teilen."
          )
        }
      }
    }
    .navigationTitle("Postkarte & Export")
    .navigationBarTitleDisplayMode(.inline)
    .disabled(encoding)
    .task(id: privacy) {
      let requested = privacy
      preview = nil
      postcard = nil
      document = nil
      saved = false
      clipped = false
      do {
        try await Task.sleep(for: .milliseconds(150))
        let result = try await worker.process(route, requested)
        guard !Task.isCancelled, requested == privacy else { return }
        postcard = RidePostcard(analysis: result.analysis).render()
        preview = result
      } catch {
        if !Task.isCancelled, requested == privacy { clipped = true }
      }
    }
    .onChange(of: format) { saved = false }
    .fileExporter(
      isPresented: $choosing, document: document, contentType: format.contentType,
      defaultFilename: "OpenSAB.\(format.fileExtension)"
    ) { result in
      document = nil
      switch result {
      case .success: saved = true
      case .failure: error = true
      }
    }
    .alert("Export fehlgeschlagen", isPresented: $error) {
      Button("OK") {}
    } message: {
      Text("Die Datei konnte nicht gesichert werden.")
    }
  }

  private var zones: some View {
    Section {
      Picker("Start und Ziel ausblenden", selection: $radius) {
        ForEach([100, 250, 500, 1_000, 2_000, 5_000, 0], id: \.self) { value in
          Text(value == 0 ? "Aus" : GPXModel.distance(Double(value))).tag(value)
        }
      }.accessibilityIdentifier("rides.radius")
      if radius > 0 {
        if route.source.rideCount > 1 {
          Text(
            "Der Radius schützt Start und Ziel aller \(route.source.rideCount) Teilfahrten, auch wenn du dort später erneut vorbeikommst."
          )
          .font(.footnote).foregroundStyle(.secondary)
        }
        Toggle("Weiteren Ort ausblenden", isOn: $extra)
        if extra {
          let point = route.legs[stopIndex].end
          VStack(alignment: .leading) {
            Text("Zusätzliche Zone bei \(GPXModel.distance(point))")
              .font(.subheadline)
            GPXSketch(route: route, meters: point, zoneRadius: Double(radius))
              .frame(height: 120)
              .background(
                Color(red: 0.06, green: 0.11, blue: 0.18), in: RoundedRectangle(cornerRadius: 16)
              )
              .clipShape(RoundedRectangle(cornerRadius: 16))
            Slider(value: $stop, in: 0...1).accessibilityLabel("Mittelpunkt der zusätzlichen Zone")
            Text("Originalstrecke · Nur zur Auswahl").font(.caption).foregroundStyle(.secondary)
          }
        }
      } else {
        Label(
          "Alle Punkte einschließlich Start und Ziel sind sichtbar.",
          systemImage: "exclamationmark.triangle"
        )
        .foregroundStyle(.orange)
      }
    } header: {
      Text("Privatzonen")
    } footer: {
      Text(
        "Der Radius gilt für diesen Export. Punkte und Verbindungen, die eine Zone berühren könnten, werden ausgelassen. Die gespeicherte Fahrt bleibt unverändert."
      )
    }
  }

  private func save(_ export: RideExport) async {
    guard privacy == export.privacy, !encoding else { return }
    encoding = true
    defer { encoding = false }
    do {
      let data: Data
      if format == .postcard {
        guard let png = postcard?.pngData() else {
          throw GPXError.store
        }
        data = png
      } else {
        data = try await worker.encode(export, format: format)
      }
      document = RideDocument(data: data)
      choosing = true
    } catch { self.error = true }
  }
}

/// The share image is rendered from filtered geometry, never a screenshot.
struct RidePostcard: View {
  let analysis: RideAnalysis

  var body: some View {
    GeometryReader { proxy in
      let width = proxy.size.width
      VStack(alignment: .leading, spacing: width * 0.035) {
        HStack {
          Label("OpenSAB", systemImage: "motorcycle")
          Spacer()
          Text(analysis.route.isExample ? "DEMO" : "TOUR").tracking(width * 0.008)
        }
        .font(.system(size: width * 0.048, weight: .semibold, design: .rounded))
        .foregroundStyle(.mint)
        GPXSketch(route: analysis.route, meters: analysis.route.length, elevation: true)
        Text(GPXModel.distance(analysis.route.length))
          .font(.system(size: width * 0.145, weight: .bold, design: .rounded))
          .lineLimit(1).minimumScaleFactor(0.55)
        HStack(spacing: width * 0.05) {
          if let ascent = analysis.total.ascent {
            Label("\(Int(ascent.rounded())) m", systemImage: "mountain.2.fill")
          }
          if let curves = analysis.curves {
            Label(
              "≈ \(curves) Kurven", systemImage: "point.topleft.down.to.point.bottomright.curvepath"
            )
          } else if analysis.total.ascent == nil {
            Text("Meine Strecke")
          }
        }
        .font(.system(size: width * 0.047, weight: .medium, design: .rounded))
        .lineLimit(1).minimumScaleFactor(0.5)
      }
      .padding(width * 0.06)
      .foregroundStyle(.white)
      .frame(width: width, height: proxy.size.height)
      .background(
        LinearGradient(
          colors: [
            Color(red: 0.12, green: 0.21, blue: 0.29), Color(red: 0.035, green: 0.055, blue: 0.11),
          ],
          startPoint: .topLeading, endPoint: .bottomTrailing))
    }
    .accessibilityElement(children: .combine)
  }

  func render() -> UIImage? {
    let renderer = ImageRenderer(content: self.frame(width: 540, height: 675))
    renderer.scale = 2
    renderer.isOpaque = true
    return renderer.uiImage
  }
}
