import MapKit
import SwiftUI

struct RideMapReplay: View {
  @Environment(\.scenePhase) private var scenePhase
  @State private var playback: GPXModel
  @State private var resumeAfterScrub = false

  init(route: GPXRoute) {
    _playback = State(initialValue: GPXModel(preview: route))
  }

  var body: some View {
    TourMapView(
      route: playback.route, meters: playback.meters,
      position: TourMapGeometry.point(on: playback.route, at: playback.meters),
      followPlayback: true
    )
    .safeAreaInset(edge: .bottom, spacing: 0) {
      HStack(spacing: 14) {
        Button {
          if playback.isPlaying { playback.pause() } else { playback.play() }
        } label: {
          Image(
            systemName: playback.isPlaying
              ? "pause.fill" : playback.hasArrived ? "arrow.counterclockwise" : "play.fill"
          )
          .frame(width: 44, height: 44)
        }
        .accessibilityLabel(playback.isPlaying ? "Pause" : "Abspielen")
        .accessibilityIdentifier("tourmap.play")
        Slider(value: Binding(get: { playback.progress }, set: { playback.seek($0) })) {
          Text("Streckenposition")
        } onEditingChanged: { editing in
          if editing {
            resumeAfterScrub = playback.isPlaying
            playback.pause()
          } else if resumeAfterScrub && !playback.hasArrived {
            playback.play()
          }
        }
        .accessibilityValue(GPXModel.distance(playback.meters))
        Text(GPXModel.distance(playback.meters)).monospacedDigit().font(.footnote)
        Button("\(playback.rate)×") {
          playback.rate = playback.rate >= 4 ? 1 : playback.rate * 2
        }
        .frame(minWidth: 44, minHeight: 44)
        .accessibilityLabel("Tempo \(playback.rate)×")
        .accessibilityIdentifier("tourmap.rate")
      }
      .padding(.horizontal)
      .padding(.bottom, 4)
      .background(.bar)
    }
    .onChange(of: scenePhase) { _, phase in
      if phase != .active {
        resumeAfterScrub = false
        playback.pause()
      }
    }
    .onDisappear { playback.pause() }
  }
}

/// Created only when the user explicitly opens the map. All positions are
/// supplied by the existing navigation or replay session.
struct TourMapView: View {
  let route: GPXRoute
  var meters: Double = 0
  var position: GPXPoint?
  var entry: GPXPoint?
  var approach: [GPXPoint] = []
  var startedAt: Double = 0
  var waitingForFix = false
  var followPlayback = false
  var instruction: String?
  var onSelect: ((GPXPoint) -> Void)? = nil

  @State private var style = TourMapStyle.standard
  @State private var focus = MapFocus(target: .overview)
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    VStack(spacing: 12) {
      Picker("Kartendarstellung", selection: $style) {
        ForEach(TourMapStyle.allCases, id: \.self) { Text($0.rawValue).tag($0) }
      }
      .pickerStyle(.segmented)
      .accessibilityIdentifier("tourmap.style")
      .padding(.horizontal)

      if let instruction {
        Text(instruction).font(.headline)
          .multilineTextAlignment(.center).padding(.horizontal)
          .accessibilityIdentifier("tourmap.instruction")
      }
      GeometryReader { proxy in
        RouteMap(data: self, style: style, focus: focus, animated: !reduceMotion, size: proxy.size)
      }

      if onSelect != nil {
        Button("Kartenmitte wählen oder lange auf die Karte drücken") {
          focus = MapFocus(target: .pickCenter)
        }
        .font(.footnote)
        .multilineTextAlignment(.center)
        .padding(.horizontal)
        .accessibilityLabel("Kartenmitte als Einstieg wählen")
        .accessibilityIdentifier("tourmap.select")
      }

      ViewThatFits(in: .horizontal) {
        HStack(spacing: 16) { legend }
        VStack(alignment: .leading) { legend }
      }
      .font(.caption)

      HStack {
        focusButton("Übersicht", icon: "arrow.up.left.and.arrow.down.right", target: .overview)
        if entry != nil {
          focusButton("Einstieg", icon: "mappin", target: .entry)
        }
        focusButton(
          position != nil || meters > 0 ? "Position" : "Start", icon: "scope", target: .current)
      }
      .font(.subheadline)
      .buttonStyle(.bordered)
      .padding(.horizontal)
      Text(style == .relief ? "Apple Karten · 3D je nach Region und Zoom" : "Kartendaten von Apple")
        .font(.caption2)
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.center)
    }
    .padding(.vertical, 8)
    .background(Color(uiColor: .systemGroupedBackground))
    .navigationTitle("Streckenkarte")
    .navigationBarTitleDisplayMode(.inline)
  }

  @ViewBuilder private var legend: some View {
    Label("Strecke", systemImage: "line.diagonal").foregroundStyle(.blue)
    if meters > startedAt {
      Label("Zurückgelegt", systemImage: "checkmark").foregroundStyle(.teal)
    }
    if approach.count >= 2 {
      Label("Anfahrt", systemImage: "arrow.turn.down.right").foregroundStyle(.orange)
    }
  }

  private func focusButton(_ name: String, icon: String, target: MapFocus.Target) -> some View {
    Button {
      focus = MapFocus(target: target)
    } label: {
      ViewThatFits(in: .horizontal) {
        Label(name, systemImage: icon).fixedSize()
        Label(name, systemImage: icon).labelStyle(.iconOnly)
      }
    }
    .accessibilityIdentifier("tourmap.\(target.rawValue)")
  }
}

private enum TourMapStyle: String, CaseIterable {
  case standard = "Karte"
  case satellite = "Satellit"
  case relief = "3D-Relief"
}

private struct MapFocus {
  enum Target: String {
    case overview = "fit"
    case current = "center"
    case entry
    case pickCenter
  }
  let target: Target
  let id = UUID()
}

extension GPXPoint {
  fileprivate var tourCoordinate: CLLocationCoordinate2D {
    CLLocationCoordinate2D(latitude: min(85, max(-85, lat)), longitude: lon)
  }
}

private struct RouteMap: UIViewRepresentable {
  let data: TourMapView
  let style: TourMapStyle
  let focus: MapFocus
  let animated: Bool
  let size: CGSize

  func makeCoordinator() -> Coordinator { Coordinator() }

  func makeUIView(context: Context) -> MKMapView {
    let map = MKMapView(frame: CGRect(origin: .zero, size: size))
    map.accessibilityIdentifier = "tourmap.map"
    map.delegate = context.coordinator
    context.coordinator.longPress.delegate = context.coordinator
    map.addGestureRecognizer(context.coordinator.longPress)
    let scale = MKScaleView(mapView: map)
    scale.scaleVisibility = .visible
    scale.translatesAutoresizingMaskIntoConstraints = false
    map.addSubview(scale)
    NSLayoutConstraint.activate([
      scale.leadingAnchor.constraint(equalTo: map.layoutMarginsGuide.leadingAnchor),
      scale.topAnchor.constraint(equalTo: map.layoutMarginsGuide.topAnchor),
    ])
    return map
  }

  func updateUIView(_ map: MKMapView, context: Context) {
    context.coordinator.update(map, self)
  }

  static func dismantleUIView(_ map: MKMapView, coordinator: Coordinator) {
    map.delegate = nil
  }

  /// Cache the static route and the previous approach independently of rider updates.
  @MainActor final class Coordinator: NSObject, MKMapViewDelegate, UIGestureRecognizerDelegate {
    private var segments: [[GPXPoint]] = []
    private var geometry: TourMapGeometry?
    private var lines: [MKPolyline] = []
    private var course: MKMultiPolyline?
    private var traveled: MKMultiPolyline?
    private var partial: MKMultiPolyline?
    private var whole = 0..<0
    private var approach: MKMultiPolyline?
    private var road: [GPXPoint] = []
    private var highlighted: Range<Double>?
    private var style: TourMapStyle?
    private var lastFocus: UUID?
    private var lastCenter: GPXPoint?
    private let start = MKPointAnnotation()
    private let end = MKPointAnnotation()
    private let entry = MKPointAnnotation()
    private let rider = MKPointAnnotation()
    private var onSelect: ((GPXPoint) -> Void)?
    lazy var longPress = UILongPressGestureRecognizer(target: self, action: #selector(selectPoint))

    func gestureRecognizer(
      _ gestureRecognizer: UIGestureRecognizer,
      shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
      otherGestureRecognizer is UILongPressGestureRecognizer
    }

    @objc private func selectPoint(_ gesture: UILongPressGestureRecognizer) {
      guard gesture.state == .began, let map = gesture.view as? MKMapView else { return }
      let location = gesture.location(in: map)
      guard !(map.hitTest(location, with: nil) is UIControl) else { return }
      let coordinate = map.convert(location, toCoordinateFrom: map)
      choose(coordinate)
    }

    private func choose(_ coordinate: CLLocationCoordinate2D) {
      let point = GPXPoint(lat: coordinate.latitude, lon: coordinate.longitude)
      if point.isValid { onSelect?(point) }
    }

    private func replace(
      _ key: ReferenceWritableKeyPath<Coordinator, MKMultiPolyline?>, with lines: [MKPolyline],
      on map: MKMapView
    ) {
      if let previous = self[keyPath: key] { map.removeOverlay(previous) }
      // MapKit can request a renderer synchronously during addOverlay.
      self[keyPath: key] = lines.isEmpty ? nil : MKMultiPolyline(lines)
      if let overlay = self[keyPath: key] {
        map.addOverlay(overlay, level: overlay === approach ? .aboveLabels : .aboveRoads)
      }
    }

    private func polyline(_ points: [GPXPoint]) -> MKPolyline {
      MKPolyline(coordinates: points.map(\.tourCoordinate), count: points.count)
    }

    private func polylines(_ geometry: TourMapGeometry) -> [MKPolyline] {
      geometry.pieces.map { polyline($0.vertices.map(\.point)) }
    }

    func update(_ map: MKMapView, _ view: RouteMap) {
      let data = view.data
      onSelect = data.onSelect
      longPress.isEnabled = onSelect != nil
      let route = data.route
      let routeChanged = segments != route.source.segments
      if routeChanged {
        segments = route.source.segments
        let prepared = TourMapGeometry(route)
        geometry = prepared
        lines = polylines(prepared)
        replace(\.course, with: lines, on: map)
      }
      guard let geometry else { return }
      let from = data.startedAt.isFinite ? min(route.length, max(0, data.startedAt)) : 0
      let to = data.meters.isFinite ? min(route.length, max(0, data.meters)) : 0
      let progress = from..<max(from, to)
      if routeChanged || progress != highlighted {
        highlighted = progress
        let selection = geometry.highlight(progress)
        if routeChanged || selection.whole != whole {
          whole = selection.whole
          replace(\.traveled, with: Array(lines[whole]), on: map)
        }
        replace(\.partial, with: selection.partial.map { polyline($0) }, on: map)
      }
      if road != data.approach || routeChanged {
        road = data.approach
        let path = try? GPXRoute(GPXSource(name: "Anfahrt", segments: [road]))
        replace(\.approach, with: path.map { polylines(TourMapGeometry($0)) } ?? [], on: map)
      }

      let current =
        data.position.flatMap { $0.isValid ? $0 : nil }
        ?? TourMapGeometry.point(on: route, at: to)
      let selectedEntry = data.entry.flatMap { $0.isValid ? $0 : nil }
      place(start, "Start", at: route.legs.first?.from, on: map)
      place(end, "Ziel", at: route.legs.last?.to, on: map)
      place(entry, "Einstieg", at: selectedEntry, on: map)
      place(
        rider, "Position",
        at: !data.waitingForFix && (data.position != nil || to > 0) ? current : nil, on: map)

      let changedStyle = view.style != style
      if changedStyle {
        style = view.style
        switch view.style {
        case .standard:
          map.preferredConfiguration = MKStandardMapConfiguration(elevationStyle: .flat)
        case .satellite:
          map.preferredConfiguration = MKHybridMapConfiguration(elevationStyle: .realistic)
        case .relief:
          map.preferredConfiguration = MKStandardMapConfiguration(elevationStyle: .realistic)
        }
      }
      let pitch: CGFloat = view.style == .relief ? 52 : 0
      let follow =
        view.focus.target == .current && !data.waitingForFix
        && (data.followPlayback || data.instruction != nil) && data.position != nil
      let moved = lastCenter.map { $0.leg(to: current).meters >= 4 } ?? true
      if routeChanged || lastFocus != view.focus.id || (follow && moved) {
        lastCenter = current
        lastFocus = view.focus.id
        switch routeChanged ? .overview : view.focus.target {
        case .overview:
          var bounds = geometry.bounds
          bounds.add(current)
          if let point = data.entry { bounds.add(point) }
          for point in road { bounds.add(point) }
          let center = GPXPoint(lat: (bounds.south + bounds.north) / 2, lon: bounds.centerLongitude)
          let span = MKCoordinateSpan(
            latitudeDelta: min(170, max(0.002, (bounds.north - bounds.south) * 1.4)),
            longitudeDelta: min(359, max(0.002, bounds.longitudeSpan * 1.4)))
          map.setRegion(
            MKCoordinateRegion(center: center.tourCoordinate, span: span),
            animated: !routeChanged && view.animated)
        case .current, .entry:
          let target = view.focus.target == .entry ? selectedEntry ?? current : current
          map.setCamera(
            MKMapCamera(
              lookingAtCenter: target.tourCoordinate, fromDistance: 900, pitch: pitch, heading: 0),
            animated: view.animated)
        case .pickCenter:
          // Do not call back into SwiftUI while updating the representable.
          let center = map.centerCoordinate
          Task { @MainActor [weak self] in self?.choose(center) }
        }
      } else if changedStyle {
        map.setCamera(
          MKMapCamera(
            lookingAtCenter: map.centerCoordinate,
            fromDistance: map.camera.centerCoordinateDistance, pitch: pitch,
            heading: map.camera.heading), animated: view.animated)
      }
    }

    private func place(
      _ marker: MKPointAnnotation, _ title: String, at point: GPXPoint?, on map: MKMapView
    ) {
      guard let point, point.isValid else {
        if marker.title != nil {
          map.removeAnnotation(marker)
          marker.title = nil
        }
        return
      }
      let coordinate = point.tourCoordinate
      if marker.coordinate.latitude != coordinate.latitude
        || marker.coordinate.longitude != coordinate.longitude
      {
        marker.coordinate = coordinate
      }
      if marker.title == nil {
        marker.title = title
        map.addAnnotation(marker)
      }
    }

    func mapView(_ map: MKMapView, viewFor annotation: any MKAnnotation) -> MKAnnotationView? {
      guard let marker = annotation as? MKPointAnnotation else { return nil }
      let view = MKMarkerAnnotationView(annotation: marker, reuseIdentifier: nil)
      view.canShowCallout = true
      if marker === rider {
        view.markerTintColor = .systemTeal
        view.glyphImage = UIImage(systemName: "location.fill")
        view.displayPriority = .required
      } else if marker === entry {
        view.markerTintColor = .systemOrange
        view.glyphImage = UIImage(systemName: "arrow.turn.down.right")
        view.displayPriority = .defaultHigh
      } else {
        view.markerTintColor = .systemBlue
        view.glyphImage = UIImage(systemName: marker === start ? "play.fill" : "flag.checkered")
        view.displayPriority = .defaultLow
      }
      return view
    }

    func mapView(_ map: MKMapView, rendererFor overlay: any MKOverlay) -> MKOverlayRenderer {
      guard let path = overlay as? MKMultiPolyline else {
        return MKOverlayRenderer(overlay: overlay)
      }
      let renderer = MKMultiPolylineRenderer(multiPolyline: path)
      renderer.lineCap = .round
      renderer.lineJoin = .round
      renderer.lineWidth = 5
      if path === traveled || path === partial {
        renderer.strokeColor = .systemTeal
        renderer.lineWidth = 7
      } else if path === approach {
        renderer.strokeColor = .systemOrange
        renderer.lineDashPattern = [8, 6]
      } else {
        renderer.strokeColor = .systemBlue
      }
      return renderer
    }
  }
}
