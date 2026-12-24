import Foundation
import SwiftUI

/// A snapshot of the itinerary in travel order. Stop names stay on this phone.
/// The clock follows actual progress, never the departure date of a saved plan.
struct TourSchedule {
  struct Stop {
    let number: Int
    let name: String
    let meters: Double
    let minutes: Int
    let segmentStart: Int
  }

  struct Estimate {
    let next: Stop?
    let ahead: Double?
    let remaining: TimeInterval?
    var approaching: Bool { (ahead ?? .infinity) <= 500 }
    func arrival(at now: Date) -> Date? { remaining.map { now.addingTimeInterval($0) } }
  }

  let stops: [Stop]
  private let length: Double
  private let secondsPerMeter: Double
  private let lastSegment: Int

  init(plan: TourPlan, original: GPXRoute, route: GPXRoute, reversed: Bool) {
    length = route.length
    secondsPerMeter = 3.6 / Double(plan.speed) + Double(plan.pauses) * 60 / original.length
    lastSegment = route.legs.lastIndex(where: \.startsSegment) ?? 0
    var adjusted = plan
    adjusted.reversed = reversed
    stops = adjusted.ordered.enumerated().map { indexInPlan, pause in
      // The end of one segment and the start of the next share a mileage.
      // Anchor the marker to its original leg, including after reversal.
      let originalIndex = original.index(at: pause.meters)
      let index = reversed ? route.legs.count - 1 - originalIndex : originalIndex
      let leg = route.legs[index]
      let distance = adjusted.distanceFromStart(pause, on: original)
      return Stop(
        number: indexInPlan + 1, name: pause.name,
        meters: min(leg.end.nextDown, max(leg.start, distance)),
        minutes: pause.minutes,
        segmentStart: route.legs[...index].lastIndex(where: \.startsSegment) ?? 0)
    }
  }

  func seconds(from start: Double, to end: Double) -> TimeInterval {
    let dwell = stops.filter { $0.meters > start + 0.001 && $0.meters < end - 0.001 }
      .reduce(0) { $0 + $1.minutes }
    return max(0, end - start) * secondsPerMeter + Double(dwell) * 60
  }

  func estimate(at match: TrackMatch) -> Estimate {
    // At or beyond a planned stop, let the actual clock account for any dwell.
    let upcoming = stops.filter { $0.meters > match.meters + 0.001 }
    let next = upcoming.first.flatMap { $0.segmentStart <= match.index ? $0 : nil }
    let dwell = upcoming.reduce(0) { $0 + $1.minutes }
    let seconds = max(0, length - match.meters) * secondsPerMeter + Double(dwell) * 60
    return Estimate(
      next: next, ahead: next.map { $0.meters - match.meters },
      remaining: match.index >= lastSegment ? seconds : nil)
  }
}

/// Deliberately separate from turn cues, helmet audio and lock screen content.
struct TourScheduleLabel: View {
  let estimate: TourSchedule.Estimate

  var body: some View {
    VStack(alignment: .leading, spacing: 5) {
      if let next = estimate.next, let ahead = estimate.ahead {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
          Image(systemName: "\(next.number).circle.fill")
            .accessibilityLabel("Halt \(next.number)")
          Text("\(next.name) · in \(GPXModel.distance(ahead))")
            .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
        .font(estimate.approaching ? .headline : .subheadline)
        .foregroundStyle(estimate.approaching ? Color.orange : .white)
        .accessibilityIdentifier(estimate.approaching ? "tour.approaching" : "tour.next")
      }
      if let seconds = estimate.remaining {
        TimelineView(.periodic(from: .now, by: 60)) { context in
          if let time = estimate.arrival(at: context.date) {
            let today = Calendar.current.isDate(context.date, inSameDayAs: time)
            let eta = time.formatted(date: today ? .omitted : .abbreviated, time: .shortened)
            let minutes = Int((seconds / 60).rounded(.up))
            let duration = minutes < 60 ? "\(minutes) min" : "\(minutes / 60) h \(minutes % 60) min"
            Text("Ziel ca. \(eta) · noch \(duration)").accessibilityIdentifier("tour.arrival")
          }
        }
      } else {
        Text("Zielzeit offen · GPX-Lücke voraus").accessibilityIdentifier("tour.gap")
      }
    }.font(.subheadline.monospacedDigit())
  }
}
