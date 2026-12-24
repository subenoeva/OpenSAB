import SwiftUI

/// A second layout for the current route. It never creates another GPS session.
struct TourFocus: View {
  let model: GPXGuidance
  let state: TourAttributes.ContentState
  @Binding var showMap: Bool
  @Binding var showMusic: Bool
  @Environment(\.verticalSizeClass) private var vertical
  @Environment(\.dynamicTypeSize) private var type

  var body: some View {
    GeometryReader { proxy in
      VStack(spacing: 0) {
        ScrollView {
          VStack(spacing: 18) {
            HStack {
              Label(state.example ? "Übung" : "GPS", systemImage: state.symbol)
              Spacer()
              Text(model.reversed ? "Rückweg" : "Originalrichtung")
            }.font(.headline).foregroundStyle(.mint)
            let horizontal = vertical == .compact && !type.isAccessibilitySize
            let layout =
              horizontal
              ? AnyLayout(HStackLayout(spacing: 20)) : AnyLayout(VStackLayout(spacing: 20))
            layout {
              VStack(alignment: .leading, spacing: 10) {
                Text(model.cue ?? model.signal ?? state.phase.rawValue)
                  .font(.largeTitle.bold()).fixedSize(horizontal: false, vertical: true)
                  .accessibilityIdentifier("focus.cue")
                GPXMarkerLabel(model: model)
                if let estimate = model.estimate {
                  TourScheduleLabel(estimate: estimate)
                }
                RouteWeatherHint(model: model)
                if !state.distance.isEmpty {
                  Text(state.distance).font(.system(.title, design: .rounded, weight: .semibold))
                    .foregroundStyle(.mint).monospacedDigit()
                  if let bearing = model.returnBearing {
                    Text("Luftlinie · " + bearing)
                      .accessibilityIdentifier("focus.bearing")
                  } else {
                    Text(state.caption).font(.subheadline)
                  }
                }
              }.frame(maxWidth: .infinity, alignment: .leading)
              if let match = model.state?.match {
                GPXSketch(
                  route: model.route, meters: match.meters,
                  startedAt: model.start?.meters ?? match.meters, legIndex: match.index,
                  showCursor: state.phase == .tracking,
                  stopMeters: model.schedule?.stops.map(\.meters) ?? []
                )
                .frame(
                  minHeight: 125, idealHeight: horizontal ? 155 : min(300, proxy.size.height * 0.34)
                )
                .padding(12)
                .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 18))
                .accessibilityHidden(true)
              }
            }
            ProgressView(value: state.progress).tint(.mint).accessibilityLabel("Tourfortschritt")
            if model.paused {
              Button("Navigation fortsetzen", systemImage: "location") { model.resume() }
                .buttonStyle(.borderedProminent).controlSize(.large)
            }
          }
          .padding(20)
        }
        let controls =
          type.isAccessibilitySize ? AnyLayout(VStackLayout()) : AnyLayout(HStackLayout())
        controls {
          Button {
            showMusic = true
          } label: {
            Label("Musik", systemImage: "music.note").frame(maxWidth: .infinity)
          }.accessibilityIdentifier("focus.music")
          Button {
            showMap = true
          } label: {
            Label("Karte", systemImage: "map").frame(maxWidth: .infinity)
          }.disabled(model.position == nil).accessibilityIdentifier("focus.map")
        }.buttonStyle(.bordered).controlSize(.large).tint(.mint)
          .padding(.horizontal, 20)
          .padding(.vertical, 8)
      }
    }
    .foregroundStyle(.white)
    .background(
      LinearGradient(
        colors: [Color(red: 0.075, green: 0.15, blue: 0.22), .black],
        startPoint: .topLeading, endPoint: .bottomTrailing
      ).ignoresSafeArea()
    )
    .toolbarColorScheme(.dark, for: .navigationBar)
  }
}
