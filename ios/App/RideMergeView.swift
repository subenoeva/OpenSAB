import SwiftUI

struct RideMergeView: View {
  let store: RideStore
  let entries: [RideStore.Entry]
  let saved: (RideStore.Entry) -> Void
  @Environment(\.dismiss) private var dismiss
  @State private var selected: [RideStore.Entry] = []
  @State private var name = ""

  private var rideCount: Int { selected.reduce(0) { $0 + $1.rideCount } }
  private var pointCount: Int { selected.reduce(0) { $0 + $1.pointCount } }
  private var title: String { name.isEmpty ? "Tour aus \(rideCount) Fahrten" : name }
  private var available: [RideStore.Entry] {
    let ids = Set(selected.map(\.id))
    return entries.filter { !ids.contains($0.id) }
  }
  private var nameOK: Bool { (try? RideMerge.checkedName(title)) != nil }

  var body: some View {
    NavigationStack {
      List {
        Section {
          TextField("Name der neuen Fahrt", text: $name)
            .accessibilityIdentifier("merge.name")
          if !nameOK {
            Text(RideMerge.Failure.name.rawValue).font(.footnote).foregroundStyle(.orange)
          }
          if !selected.isEmpty {
            LabeledContent(
              "Strecke", value: GPXModel.distance(selected.reduce(0) { $0 + ($1.length ?? 0) }))
          }
        } footer: {
          Text(
            "Wähle mindestens zwei Einträge. Bis zu zehn Teilfahrten und 50.000 Punkte passen in eine neue Fahrt. Alle Originale bleiben erhalten."
          )
        }
        if !selected.isEmpty {
          Section {
            ForEach(Array(selected.enumerated()), id: \.element.id) { index, entry in
              HStack {
                Text("\(index + 1)").font(.headline.monospacedDigit()).foregroundStyle(.secondary)
                row(entry)
                Spacer()
                Button("Entfernen", systemImage: "minus.circle") {
                  selected.removeAll { $0.id == entry.id }
                }
                .labelStyle(.iconOnly).buttonStyle(.borderless)
                .accessibilityLabel("\(entry.name) aus der Auswahl entfernen")
                .accessibilityIdentifier("merge.remove." + entry.id.uuidString)
              }
            }
            .onMove { selected.move(fromOffsets: $0, toOffset: $1) }
          } header: {
            Text("Reihenfolge · \(rideCount) von 10 Teilfahrten")
          } footer: {
            Text("Ziehe die Einträge am Griff in die gewünschte Reihenfolge.")
          }
          .environment(\.editMode, .constant(.active))
        }
        if !available.isEmpty {
          Section("Fahrten hinzufügen") {
            ForEach(available) { entry in
              let limit = entry.rideCount + rideCount > GPXSource.maximumRides
              let points = entry.pointCount + pointCount > GPXReader.maxPoints
              Button {
                selected.append(entry)
              } label: {
                HStack {
                  Image(systemName: "plus.circle")
                  VStack(alignment: .leading) {
                    row(entry)
                    if limit || points {
                      Text(limit ? "Mehr als zehn Teilfahrten" : "Mehr als 50.000 Punkte")
                        .font(.footnote)
                    }
                  }
                }
              }
              .disabled(limit || points)
              .accessibilityIdentifier("merge.choose." + entry.id.uuidString)
            }
          }
        }
      }
      .scrollDismissesKeyboard(.interactively)
      .navigationTitle("Fahrten verbinden").navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Abbrechen") { dismiss() }.accessibilityIdentifier("merge.cancel")
        }
        ToolbarItem(placement: .confirmationAction) {
          NavigationLink("Vorschau") {
            RideMergePreview(store: store, ids: selected.map(\.id), name: title, saved: saved)
          }
          .disabled(selected.count < 2 || !nameOK)
          .accessibilityIdentifier("merge.preview")
        }
      }
    }
  }

  private func row(_ entry: RideStore.Entry) -> some View {
    VStack(alignment: .leading, spacing: 3) {
      Text(entry.name).font(.headline).foregroundStyle(.primary)
      if let length = entry.length {
        let date = (entry.date ?? entry.imported).formatted(date: .abbreviated, time: .shortened)
        Text("\(GPXModel.distance(length)) · \(entry.date == nil ? "Hinzugefügt " : "")\(date)")
          .font(.subheadline).foregroundStyle(.secondary)
      }
      if entry.rideCount > 1 {
        Text("\(entry.rideCount) Teilfahrten").font(.caption).foregroundStyle(.secondary)
      }
    }
  }
}

private struct RideMergePreview: View {
  let store: RideStore
  let ids: [UUID]
  let name: String
  let saved: (RideStore.Entry) -> Void
  @State private var preview: RideMerge?
  @State private var saving = false
  @State private var failure: String?

  var body: some View {
    List {
      if let preview {
        Section {
          Text(preview.route.name).font(.headline)
          GPXSketch(route: preview.route, meters: preview.route.length, showCursor: false)
            .frame(height: 160).padding(6)
            .background(
              Color(red: 0.06, green: 0.11, blue: 0.18), in: RoundedRectangle(cornerRadius: 16)
            )
            .accessibilityHidden(true)
          LabeledContent("Strecke", value: GPXModel.distance(preview.route.length))
          LabeledContent("GPX-Abschnitte", value: preview.route.source.segments.count.formatted())
        } footer: {
          Text(
            "Start und Ziel jeder Teilfahrt bleiben beim Teilen mit aktivem Schutzradius ausgeblendet."
          )
        }
        Section {
          ForEach(Array(preview.parts.enumerated()), id: \.element.id) { index, part in
            VStack(alignment: .leading, spacing: 4) {
              if let gap = part.gap {
                Label("Lücke · \(GPXModel.distance(gap)) Luftlinie", systemImage: "arrow.right")
                  .font(.footnote).foregroundStyle(gap > 1000 ? Color.orange : Color.secondary)
              }
              Text("\(index + 1). \(part.name)").font(.headline)
              Text(GPXModel.distance(part.length)).foregroundStyle(.secondary)
              if part.overlaps {
                Label(
                  "Beginn vor Ende der vorherigen Fahrt", systemImage: "exclamationmark.triangle"
                )
                .font(.footnote).foregroundStyle(.orange)
              }
            }
          }
        } header: {
          Text("Reihenfolge")
        } footer: {
          Text(
            "Lücken zählen weder zur Strecke noch zur Fahrzeit. Die neue Fahrt ändert keine Wartungskilometer."
          )
        }
        Section {
          if saving {
            ProgressView("Fahrt wird gesichert …")
          } else {
            Button("Als neue Fahrt sichern", systemImage: "plus.circle") {
              guard !saving else { return }
              saving = true
              Task {
                defer { saving = false }
                do { saved(try await store.saveMerge(preview)) } catch {
                  failure = error.localizedDescription
                }
              }
            }.accessibilityIdentifier("merge.save")
          }
        }
      } else if failure == nil {
        ProgressView("Vorschau wird erstellt …")
      }
      if let failure {
        Label(failure, systemImage: "exclamationmark.triangle")
      }
    }
    .navigationTitle("Vorschau").navigationBarTitleDisplayMode(.inline)
    .navigationBarBackButtonHidden(saving)
    .interactiveDismissDisabled(saving)
    .task {
      guard preview == nil else { return }
      do { preview = try await store.previewMerge(ids, name: name) } catch is CancellationError {
      } catch { failure = error.localizedDescription }
    }
  }
}
