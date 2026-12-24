import SwiftUI

enum AppNotice: String, CaseIterable {
  case openSAB = "GPL-3.0-or-later"
  case kotlin = "Kotlin-2.5.0"

  var content: String? {
    guard let url = Bundle.main.url(forResource: rawValue, withExtension: "txt") else { return nil }
    return try? String(contentsOf: url, encoding: .utf8)
  }
}

struct ProjectInfoView: View {
  var body: some View {
    List {
      Section("Auf deinem iPhone") {
        Label("Fahrten, Ziele und Belege speichert OpenSAB lokal. Exportierte Dateien können je nach Speicherort synchronisiert werden.", systemImage: "internaldrive")
        Text("Sicherungen mit Fahrten enthalten den vollständigen Track. Prüfe vor dem Teilen die Vorschau des jeweiligen Exports.")
        Text("Der optionale Diagnoseverlauf umfasst bis zu 25 Versuche. Du kannst ihn in der Garage löschen.")
      }
      Section("Verbundene Geräte") {
        Text("Bei freigegebener Anzeige können Inhalte auf dem Motorrad sichtbar bleiben. Die optionale Watch-Übertragung enthält Entfernungen und Tourstatus ohne Track und Ortsnamen.")
      }
      Section("Externe Dienste") {
        Text("Apple Karten kann für Suche, Karten und Wegberechnung Standort- und Zieldaten verwenden. Wetterabfragen senden Ortsnamen oder Koordinaten an Open-Meteo.")
        Link("Wetterdaten · Open-Meteo", destination: URL(string: "https://open-meteo.com/")!)
        Link("Ortsdaten · GeoNames", destination: URL(string: "https://www.geonames.org/")!)
        Link("Lizenz der Wetterdaten · CC BY 4.0", destination: URL(string: "https://creativecommons.org/licenses/by/4.0/")!)
        Text("Bei Spotify werden Geräte, Bibliothek und Wiedergabe über die Spotify Web API abgerufen oder gesteuert. Zugangsdaten für die Sitzung liegen im Schlüsselbund.")
        Link("Datenschutz bei Spotify", destination: URL(string: "https://www.spotify.com/de/legal/privacy-policy/")!)
      }
      Section("Quellen und Lizenzen") {
        Text("Die iOS-Entwicklung basiert auf der Protokollarbeit von OpenSAB und seinen Mitwirkenden. Teile davon wurden für Kotlin Multiplatform angepasst.")
        Link("OpenSAB · Android-Quellcode", destination: URL(string: "https://github.com/subenoeva/OpenSAB")!)
        ForEach(AppNotice.allCases, id: \.self) { notice in
          NavigationLink(notice.rawValue) {
            ScrollView {
              Text(verbatim: notice.content ?? "Lizenztext konnte nicht geladen werden.")
                .font(.footnote).textSelection(.enabled).padding()
            }.navigationTitle(notice.rawValue).navigationBarTitleDisplayMode(.inline)
          }
        }
      }
    }.navigationTitle("Datenschutz & Quellen").navigationBarTitleDisplayMode(.inline)
  }
}
