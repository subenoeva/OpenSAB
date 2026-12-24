import SwiftUI

struct TourBreakEditor: View {
  let route: GPXRoute
  @Binding var plan: TourPlan
  @State var draft: TourPlan.Break
  @Environment(\.dismiss) private var dismiss
  @State private var removing = false

  private var existing: Bool { plan.breaks.contains { $0.id == draft.id } }
  private var distance: Binding<Double> {
    Binding {
      plan.distanceFromStart(draft, on: route)
    } set: { value in
      let meters = min(max(value, 1), route.length - 1)
      draft.meters = plan.reversed ? route.length - meters : meters
    }
  }

  private var updated: TourPlan {
    var trimmed = draft
    trimmed.name = draft.name.trimmingCharacters(in: .whitespacesAndNewlines)
    return plan.replacing(trimmed)
  }

  var body: some View {
    NavigationStack {
      Form {
        Section {
          let ordered = updated.ordered
          GPXSketch(
            route: route, meters: 0, showCursor: false,
            swapEndpoints: plan.reversed, stopMeters: ordered.map(\.meters),
            selectedStop: ordered.firstIndex { $0.id == draft.id }
          )
          .frame(height: 130).padding(6)
          .background(
            Color(red: 0.045, green: 0.09, blue: 0.14), in: RoundedRectangle(cornerRadius: 12))
          LabeledContent("Ab Start", value: positionText)
            .monospacedDigit()
          if route.length > 2 {
            Slider(value: distance, in: 1...(route.length - 1))
              .accessibilityLabel("Streckenposition")
              .accessibilityValue(positionText)
              .accessibilityIdentifier("break.position")
            Stepper(
              "Position anpassen", onIncrement: { distance.wrappedValue += step },
              onDecrement: { distance.wrappedValue -= step })
          }
        } footer: {
          Text(
            "Der Halt bleibt beim Umkehren am selben Ort. Der Punkt liegt auf dem GPX-Track. Prüfe selbst, wo du anhalten kannst."
          )
        }
        Section {
          LabeledContent("Name") {
            TextField("Name des Halts", text: $draft.name)
              .multilineTextAlignment(.trailing)
              .accessibilityIdentifier("break.name")
          }
          Stepper("Aufenthalt · \(draft.minutes) min", value: $draft.minutes, in: 0...240, step: 5)
            .accessibilityIdentifier("break.duration")
          if let stop = updated.stops(on: route).first(where: { $0.pause?.id == draft.id }) {
            LabeledContent(
              "Ankunft", value: stop.eta.formatted(date: .abbreviated, time: .shortened))
            LabeledContent(
              "Weiterfahrt", value: stop.leave.formatted(date: .abbreviated, time: .shortened))
          }
        } footer: {
          if !updated.isValid(on: route) {
            Text(
              "Gib einen Namen mit 1 bis 40 Zeichen ein und lass mindestens einen Meter Abstand zu anderen Halten, Start und Ziel."
            )
            .foregroundStyle(.orange)
          }
        }
        if existing {
          Button("Halt entfernen", role: .destructive) { removing = true }
            .accessibilityIdentifier("break.delete")
            .confirmationDialog(
              "Halt entfernen?", isPresented: $removing, titleVisibility: .visible
            ) {
              Button("Entfernen", role: .destructive) {
                plan.breaks.removeAll { $0.id == draft.id }
                dismiss()
              }
              Button("Abbrechen", role: .cancel) {}
            }
        }
      }
      .navigationTitle(existing ? "Halt bearbeiten" : "Neuer Halt")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Abbrechen") { dismiss() }.accessibilityIdentifier("break.cancel")
        }
        ToolbarItem(placement: .confirmationAction) {
          Button("Fertig") {
            plan = updated
            dismiss()
          }.disabled(!updated.isValid(on: route))
            .accessibilityIdentifier("break.done")
        }
      }
    }
  }

  private var positionText: String {
    "\(Int(distance.wrappedValue.rounded()).formatted()) m"
  }

  private var step: Double { route.length >= 10_000 ? 100 : route.length >= 100 ? 10 : 1 }
}
