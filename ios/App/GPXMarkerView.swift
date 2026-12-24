import SwiftUI

struct GPXMarkerLabel: View {
  let model: GPXGuidance

  var body: some View {
    if let marker = model.maneuver, let turn = marker.turn {
      Label(marker.label.map { "GPX · " + $0 } ?? "GPX-Manöver", systemImage: turn.icon)
        .foregroundStyle(.mint)
        .accessibilityIdentifier("guidance.maneuver")
    }
    if let place = model.place {
      Label(place, systemImage: "mappin")
        .foregroundStyle(.mint)
        .accessibilityIdentifier("guidance.place")
    }
  }
}

struct GPXMarkerList: View {
  let route: GPXRoute
  let markers: [GPXMarker]

  var body: some View {
    List {
      Section {
        ForEach(markers.indices, id: \.self) { i in
          let marker = markers[i]
          Label {
            VStack(alignment: .leading, spacing: 4) {
              if let turn = marker.turn { Text(turn.description).font(.headline) }
              if let name = marker.label { Text(verbatim: name) }
              Text("Bei " + GPXModel.distance(marker.meters(on: route)))
                .font(.footnote).foregroundStyle(.secondary)
            }
          } icon: {
            Image(systemName: marker.turn?.icon ?? "mappin").foregroundStyle(.tint)
          }
        }
      } footer: {
        Text(
          "Entfernungen ab Tourstart. Importierte Punkte sind keine geplanten Pausen. Beschriftungen bleiben auf dem iPhone und werden nicht vorgelesen."
        )
      }
    }.navigationTitle("GPX-Hinweise").navigationBarTitleDisplayMode(.inline)
  }
}
