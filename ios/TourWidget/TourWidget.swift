import ActivityKit
import SwiftUI
import WidgetKit

@main struct TourWidget: Widget {
  var body: some WidgetConfiguration {
    ActivityConfiguration(for: TourAttributes.self) { context in
      TourCard(context: context)
        .activityBackgroundTint(Color(red: 0.045, green: 0.09, blue: 0.14))
        .activitySystemActionForegroundColor(.mint)
    } dynamicIsland: { context in
      let info = context.state
      return DynamicIsland {
        DynamicIslandExpandedRegion(.leading) {
          Label(info.example ? "Übung" : "OpenSAB", systemImage: info.symbol).foregroundStyle(.mint)
        }
        DynamicIslandExpandedRegion(.trailing) {
          Text(context.isStale ? "Veraltet" : info.distance).bold().monospacedDigit()
        }
        DynamicIslandExpandedRegion(.bottom) {
          if !context.isStale {
            VStack {
              Text(
                [info.phase.rawValue, info.caption].filter { !$0.isEmpty }.joined(separator: " · ")
              )
              .font(.subheadline)
              ProgressView(value: info.progress).tint(.mint)
            }
          }
        }
      } compactLeading: {
        Image(systemName: context.isStale ? "clock" : info.example ? "play.circle" : info.symbol)
          .foregroundStyle(.mint)
      } compactTrailing: {
        Text(
          context.isStale
            ? "–" : info.example ? "Demo" : info.distance.isEmpty ? "GPX" : info.distance
        )
        .font(.caption2.bold()).monospacedDigit().minimumScaleFactor(0.7)
      } minimal: {
        Image(systemName: context.isStale ? "clock" : info.example ? "play.circle" : info.symbol)
          .foregroundStyle(.mint)
      }
    }
    .supplementalActivityFamilies([.small])
  }
}

private struct TourCard: View {
  let context: ActivityViewContext<TourAttributes>
  @Environment(\.activityFamily) private var family

  var body: some View {
    let compact = family == .small
    let info = context.state
    VStack(alignment: .leading, spacing: compact ? 3 : 8) {
      HStack {
        Label(
          info.example ? "Übung" : "OpenSAB", systemImage: context.isStale ? "clock" : info.symbol
        )
        .foregroundStyle(.mint)
        Spacer()
        if !context.isStale {
          Text(info.distance).monospacedDigit().bold()
        }
      }.font(compact ? .caption : .headline)
      Text(
        context.isStale
          ? "Keine aktuellen Daten"
          : [info.phase.rawValue, info.caption].filter { !$0.isEmpty }.joined(separator: " · ")
      )
      .font(compact ? .caption2 : .subheadline)
      if !context.isStale {
        if let stop = info.nextHalt {
          Text("Halt in " + stop).font(.caption).foregroundStyle(.orange)
        }
        if let minutes = info.remainingMinutes, !compact || info.nextHalt == nil {
          Text("Noch ca. \(minutes) min").font(.caption)
        }
        ProgressView(value: info.progress).tint(.mint)
      }
    }
    .foregroundStyle(.white)
    .padding(compact ? 4 : 16)
  }
}
