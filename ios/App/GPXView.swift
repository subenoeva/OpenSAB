import SwiftUI
import UniformTypeIdentifiers

extension GPXReader {
  /// Some document providers do not register GPX and return generic data.
  /// Inspect the bytes regardless of the advertised content type.
  static var importTypes: [UTType] {
    guard let gpx = UTType(filenameExtension: "gpx"), !gpx.isDynamic else { return [.data] }
    return [gpx, .xml]
  }
}

struct GPXView: View {
  @Bindable var model: GPXModel
  @Environment(\.scenePhase) private var scenePhase
  @State private var choosing = false
  @State private var replacing = false
  @State private var deleting = false
  @State private var scrub: Double?
  @State private var resumeAfterScrub = false
  @State private var useElevation = true

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 18) {
        preview
        controls
        NavigationLink {
          GuidanceView(route: model.route)
            .onAppear { model.pause() }
        } label: {
          Label("GPX-Navigation · Einstieg wählen", systemImage: "location.north.circle")
        }.accessibilityIdentifier("gpx.navigate")
        NavigationLink {
          TourPreparationView(route: model.route).onAppear { model.pause() }
        } label: {
          Label("Tour vorbereiten", systemImage: "checklist")
        }.accessibilityIdentifier("gpx.prepare")
        files
      }
      .disabled(model.isBusy)
      .frame(maxWidth: 560).frame(maxWidth: .infinity)
      .padding(.horizontal, 18).padding(.vertical, 12)
    }
    .navigationTitle("GPX-Simulation")
    .navigationBarTitleDisplayMode(.inline)
    .background(Color(uiColor: .systemGroupedBackground))
    .onChange(of: scenePhase) {
      if scenePhase != .active {
        model.pause()
        resumeAfterScrub = false
      }
    }
    .fileImporter(
      isPresented: $choosing,
      allowedContentTypes: GPXReader.importTypes
    ) { result in
      switch result {
      case .success(let url):
        Task { await model.importFile(url) }
      case .failure:
        model.error = GPXError.read.rawValue
      }
    }
    .confirmationDialog(
      "Gespeicherte Strecke ersetzen?", isPresented: $replacing, titleVisibility: .visible
    ) {
      Button("Neue GPX-Datei wählen") { choosing = true }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text(
        "Nach erfolgreichem Import werden die bisherige Strecke, ihr Tourplan und der Navigationsfortschritt entfernt."
      )
    }
    .confirmationDialog(
      "Importierte Strecke löschen?", isPresented: $deleting, titleVisibility: .visible
    ) {
      Button("Strecke löschen", role: .destructive) { Task { await model.deleteImport() } }
      Button("Abbrechen", role: .cancel) {}
    } message: {
      Text(
        "Tourplan und Navigationsfortschritt werden ebenfalls gelöscht. Die Originaldatei bleibt erhalten."
      )
    }
    .alert(
      "GPX-Strecke",
      isPresented: Binding(get: { model.error != nil }, set: { if !$0 { model.error = nil } })
    ) {
      Button("OK") { model.error = nil }
    } message: {
      Text(model.error ?? "")
    }
  }

  private var fraction: Double { scrub ?? model.progress }

  private var preview: some View {
    VStack(alignment: .leading, spacing: 10) {
      HStack {
        Label(
          model.isReplay ? "Fahrtenbuch" : model.isImported ? "Importiert" : "Beispieltour",
          systemImage: "point.topleft.down.to.point.bottomright.curvepath")
        Spacer()
        Text(GPXModel.distance(model.route.length)).monospacedDigit()
      }
      .font(.subheadline.weight(.semibold))
      .foregroundStyle(.mint)
      Text(model.route.name).font(.title2.bold()).lineLimit(2)
      GPXSketch(route: model.route, meters: fraction * model.route.length, elevation: useElevation)
        .frame(height: 170)
      if model.route.plot.heightRange != nil {
        Toggle("3D · Höhen überhöht", isOn: $useElevation).font(.footnote)
      }
      guidance
    }
    .foregroundStyle(.white)
    .padding(18)
    .background(
      LinearGradient(
        colors: [
          Color(red: 0.12, green: 0.19, blue: 0.26), Color(red: 0.04, green: 0.08, blue: 0.13),
        ],
        startPoint: .topLeading, endPoint: .bottomTrailing),
      in: RoundedRectangle(cornerRadius: 26))
  }

  private var guidance: some View {
    let meters = fraction * model.route.length
    let index = model.route.index(at: meters)
    return HStack(spacing: 14) {
      if index < model.route.legs.count {
        let leg = model.route.legs[index]
        let direction = GPXModel.compass(leg.bearing)
        Image(systemName: "arrow.up")
          .rotationEffect(.degrees(leg.bearing))
          .font(.title.bold()).foregroundStyle(.mint)
          .frame(width: 42, height: 42)
          .background(.mint.opacity(0.13), in: Circle())
          .accessibilityHidden(true)
        VStack(alignment: .leading, spacing: 3) {
          Text("\(GPXModel.distance(leg.end - meters)) · \(direction.name)")
            .font(.headline).monospacedDigit()
          Text(
            index == model.route.legs.count - 1
              ? "Bis zum Ziel" : "Bis Punkt \(leg.destinationNumber)"
          )
          .font(.subheadline).foregroundStyle(.white.opacity(0.8))
        }
      } else {
        Label("Ziel erreicht", systemImage: "flag.checkered").font(.headline).foregroundStyle(.mint)
      }
    }
    .frame(minHeight: 46)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("gpx.guidance")
  }

  private var controls: some View {
    VStack(spacing: 10) {
      HStack {
        Text("\(Int((fraction * 100).rounded(.down))) %")
        Spacer()
        Text("Noch \(GPXModel.distance((1 - fraction) * model.route.length))")
      }
      .font(.subheadline.weight(.medium)).monospacedDigit()
      Slider(
        value: Binding(
          get: { fraction },
          set: { value in
            if scrub != nil { scrub = value } else { model.seek(value) }
          }
        ),
        in: 0...1,
        onEditingChanged: { editing in
          if editing {
            resumeAfterScrub = model.isPlaying
            model.pause()
            scrub = model.progress
          } else if let value = scrub {
            scrub = nil
            model.seek(value)
            if resumeAfterScrub && !model.hasArrived { model.play() }
            resumeAfterScrub = false
          }
        }
      ).accessibilityLabel("Streckenfortschritt").accessibilityIdentifier("gpx.progress")

      HStack {
        Button {
          model.pause()
          model.seek(0)
        } label: {
          Image(systemName: "backward.end.fill").frame(width: 44, height: 44)
        }
        .accessibilityLabel("Zum Start").accessibilityIdentifier("gpx.reset")
        Spacer()
        Button(action: model.previous) {
          Image(systemName: "backward.fill").frame(width: 44, height: 44)
        }
        .accessibilityLabel("Vorheriger Punkt").accessibilityIdentifier("gpx.previous")
        .disabled(model.progress == 0)
        Spacer()
        Button {
          if model.isPlaying { model.pause() } else { model.play() }
        } label: {
          Image(systemName: model.isPlaying ? "pause.fill" : "play.fill")
            .font(.title2)
            .frame(width: 54, height: 54)
            .background(Color.accentColor, in: Circle())
            .foregroundStyle(.white)
        }
        .accessibilityLabel(
          model.isPlaying ? "Pause" : model.hasArrived ? "Neu starten" : "Abspielen"
        )
        .accessibilityIdentifier("gpx.play")
        Spacer()
        Button(action: model.next) {
          Image(systemName: "forward.fill").frame(width: 44, height: 44)
        }
        .accessibilityLabel("Nächster Punkt").accessibilityIdentifier("gpx.next")
        .disabled(model.hasArrived)
        Spacer()
        Button {
          model.seek(1)
        } label: {
          Image(systemName: "flag.checkered").frame(width: 44, height: 44)
        }
        .accessibilityLabel("Zum Ziel").accessibilityIdentifier("gpx.finish")
        .disabled(model.hasArrived)
      }
      .disabled(scrub != nil)
      Picker("Wiedergabetempo", selection: $model.rate) {
        ForEach([1, 2, 4], id: \.self) { speed in Text("\(speed)×").tag(speed) }
      }
      .pickerStyle(.segmented)
      .accessibilityIdentifier("gpx.rate")
    }
    .padding(16)
    .background(
      Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
  }

  private var files: some View {
    VStack(alignment: .leading, spacing: 12) {
      if model.isBusy {
        ProgressView("Strecke wird geladen …")
      } else if model.isReplay {
        Button("Wiedergabe aus Fahrtenbuch beenden", action: model.endReplay)
          .buttonStyle(.bordered).accessibilityIdentifier("gpx.endReplay")
      } else {
        Button {
          model.pause()
          if model.hasStoredFile { replacing = true } else { choosing = true }
        } label: {
          Label(model.hasStoredFile ? "GPX ersetzen" : "GPX importieren", systemImage: "folder")
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered).controlSize(.large).accessibilityIdentifier("gpx.import")
        if model.hasStoredFile {
          Button(role: .destructive) {
            model.pause()
            deleting = true
          } label: {
            Label("Import löschen", systemImage: "trash").frame(maxWidth: .infinity, minHeight: 44)
          }.accessibilityIdentifier("gpx.delete")
        }
      }
      Group {
        Text(
          "Die Simulation folgt den GPX-Punkten im Zeitraffer. Sie nutzt weder Standort noch Straßenkarten. Der Pfeil zeigt die Himmelsrichtung zum nächsten Punkt."
        )
        if model.route.isSegmented {
          Text("Lücken zwischen Abschnitten werden übersprungen.")
        }
        if !model.isReplay {
          Text(
            "GPX in UTF-8 bis 5 MB und 50.000 Punkte. Verwendet wird der erste nutzbare Track, sonst die erste Route oder die Wegpunkte in Dateireihenfolge. Auch importierte Punktnamen bleiben lokal. Den Fortschritt kannst du in der Navigation separat löschen."
          )
        }
      }.font(.footnote).foregroundStyle(.secondary)
    }
  }
}

struct GPXSketch: View {
  let route: GPXRoute
  let meters: Double
  var elevation = false
  var zoneRadius: Double?
  var startedAt = 0.0
  var legIndex: Int?
  var showCursor = true
  var swapEndpoints = false
  var stopMeters: [Double] = []
  var selectedStop: Int?

  var body: some View {
    Canvas { context, size in
      let plot = route.plot
      let rect = plot.bounds
      let scale = min(
        max(1, size.width - 44) / max(1e-10, rect.width),
        max(1, size.height - 44) / max(1e-10, rect.height))
      let range = elevation ? plot.heightRange : nil
      let rise = range == nil ? 0 : max(0, size.height - 44) * 0.38
      func screen(_ point: CGPoint, _ z: Double? = nil) -> CGPoint {
        var height = 0.0
        if let range, let z {
          height = (z - range.lowerBound) / (range.upperBound - range.lowerBound)
        }
        return CGPoint(
          x: size.width / 2 + scale * (point.x - rect.midX),
          y: size.height / 2 + scale * (point.y - rect.midY) * (range == nil ? 1 : 0.62)
            + rise * (0.5 - height))
      }
      func dot(_ at: CGPoint, _ radius: CGFloat, _ color: Color) {
        let rect = CGRect(x: at.x - radius, y: at.y - radius, width: radius * 2, height: radius * 2)
        context.fill(Path(ellipseIn: rect), with: .color(color))
      }

      // A privacy zone is anchored to the end of the chosen leg. At a gap the
      // next leg starts at the same mileage, but can be many kilometres away.
      let index = legIndex ?? route.index(at: zoneRadius == nil ? meters : meters.nextDown)
      let firstActive = route.index(at: startedAt)
      let i = min(index, route.legs.count - 1)
      let leg = route.legs[i]
      let fraction = min(1, max(0, (meters - leg.start) / (leg.end - leg.start)))
      let start = screen(plot.lines[i].start, leg.from.elevation)
      let end = screen(plot.lines[i].end, leg.to.elevation)
      let cursor = CGPoint(
        x: start.x + (end.x - start.x) * fraction, y: start.y + (end.y - start.y) * fraction)
      var path = Path()
      var past = Path()
      var walls = Path()
      var last = CGPoint.zero
      var base = CGPoint.zero
      for j in route.legs.indices {
        let line = plot.lines[j]
        if route.legs[j].startsSegment {
          last = screen(line.start, route.legs[j].from.elevation)
          base = screen(line.start)
          path.move(to: last)
          if j > firstActive && j <= i { past.move(to: last) }
        }
        let to = screen(line.end, route.legs[j].to.elevation)
        let endpoint = j == route.legs.count - 1 || route.legs[j + 1].startsSegment
        if j == firstActive && j <= i {
          let leg = route.legs[j]
          let from = screen(line.start, leg.from.elevation)
          let t = (startedAt - leg.start) / (leg.end - leg.start)
          past.move(to: CGPoint(x: from.x + (to.x - from.x) * t, y: from.y + (to.y - from.y) * t))
        }
        if !endpoint && j != firstActive && j != i && abs(to.x - last.x) + abs(to.y - last.y) < 1 {
          continue
        }
        if range != nil {
          walls.move(to: base)
          walls.addLine(to: last)
          walls.addLine(to: to)
          base = screen(line.end)
          walls.addLine(to: base)
          walls.closeSubpath()
        }
        path.addLine(to: to)
        if j >= firstActive && j <= i { past.addLine(to: j == i ? cursor : to) }
        last = to
      }
      let stroke = StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round)
      context.fill(
        walls,
        with: .linearGradient(
          Gradient(colors: [.mint.opacity(0.5), .cyan.opacity(0.05)]),
          startPoint: .zero, endPoint: CGPoint(x: 0, y: size.height)))
      context.stroke(path, with: .color(.white.opacity(0.45)), style: stroke)
      context.stroke(past, with: .color(.mint), style: stroke)
      let first = screen(plot.lines[0].start, route.legs.first?.from.elevation)
      let finish = screen(plot.lines[route.legs.count - 1].end, route.legs.last?.to.elevation)
      dot(swapEndpoints ? finish : first, 7, .mint)
      dot(swapEndpoints ? finish : first, 4, .black)
      dot(swapEndpoints ? first : finish, 7, .white)
      dot(swapEndpoints ? first : finish, 4, .orange)
      func drawStop(_ number: Int) {
        let position = stopMeters[number]
        let j = min(route.index(at: position), route.legs.count - 1)
        let part = route.legs[j]
        let t = (position - part.start) / (part.end - part.start)
        let a = screen(plot.lines[j].start, part.from.elevation)
        let b = screen(plot.lines[j].end, part.to.elevation)
        let center = CGPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t)
        if selectedStop == number { dot(center, 14, .white) }
        dot(center, 11, .black)
        dot(center, 9.5, .orange)
        context.draw(
          Text("\(number + 1)").font(.system(size: 12, weight: .bold)).foregroundColor(.black),
          at: center)
      }
      for number in stopMeters.indices where number != selectedStop { drawStop(number) }
      if let selectedStop, stopMeters.indices.contains(selectedStop) { drawStop(selectedStop) }
      if let zoneRadius {
        let radius = min(hypot(size.width, size.height), scale * zoneRadius / 111_195)
        dot(cursor, radius, .orange.opacity(0.35))
        dot(cursor, 7, .white)
        dot(cursor, 5, .orange)
      } else if showCursor && index < route.legs.count {
        dot(cursor, 13, .mint.opacity(0.28))
        dot(cursor, 8, .mint)
        context.translateBy(x: cursor.x, y: cursor.y)
        context.rotate(by: .radians(atan2(end.x - start.x, start.y - end.y)))
        var arrow = Path()
        arrow.move(to: CGPoint(x: 0, y: -15))
        arrow.addLine(to: CGPoint(x: 8, y: 7))
        arrow.addLine(to: CGPoint(x: 0, y: 4))
        arrow.addLine(to: CGPoint(x: -8, y: 7))
        arrow.closeSubpath()
        context.fill(arrow, with: .color(.white))
        context.stroke(arrow, with: .color(.black.opacity(0.75)), lineWidth: 1.5)
      }
    }
    .overlay(alignment: .topTrailing) {
      VStack(spacing: 0) {
        Image(systemName: "arrow.up")
        Text("N")
      }.font(.caption2.bold()).foregroundStyle(.white.opacity(0.8)).padding(6)
    }
    .background(.black.opacity(0.24), in: RoundedRectangle(cornerRadius: 16))
    .accessibilityHidden(true)
  }
}
