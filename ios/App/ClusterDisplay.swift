import Foundation
import Observation
import SABReceipt

/// Only explicitly supplied values are eligible for the stand test. Never read demo fixtures here.
@MainActor final class ClusterFeed {
  static let shared = ClusterFeed()
  weak var display: ClusterDisplay?

  var navigation: String? {
    didSet { if navigation != oldValue { display?.projection.refreshStand() } }
  }
  var weather: String? { didSet { if weather != oldValue { display?.projection.refreshStand() } } }
  var music: String? { didSet { if music != oldValue { display?.projection.refreshStand() } } }

  /// Conservative one-line subset of the measured TFT range, including the truncation mark.
  static func line(_ value: String?) -> String? {
    guard let value else { return nil }
    var text = value.precomposedStringWithCanonicalMapping
    for (from, to) in [
      ("ä", "ae"), ("ö", "oe"), ("ü", "ue"), ("Ä", "Ae"), ("Ö", "Oe"), ("Ü", "Ue"),
      ("ß", "ss"), ("ẞ", "SS"), ("°", " "), ("−", "-"), ("–", "-"), ("…", "..."),
    ] {
      text = text.replacingOccurrences(of: from, with: to)
    }
    text = text.folding(options: [.diacriticInsensitive, .widthInsensitive], locale: nil)
    let line = text.split { !$0.isASCII || $0.isWhitespace || !("!"..."~").contains($0) }
      .joined(separator: " ")
    guard !line.isEmpty else { return nil }
    return line.count <= 30 ? line : String(line.prefix(27)) + "..."
  }
}

@Observable @MainActor final class ClusterDisplay {
  let device: UUID?
  var inHondaMenu = false
  let projection: KMPProjection
  let layout: ClusterLayout
  private(set) var confirmed: PageConfirmation?
  private(set) var page: PageConfirmation?

  init(device: UUID? = nil, feed: ClusterFeed, layout: ClusterLayout = ClusterLayout()) {
    self.device = device
    self.layout = layout
    projection = KMPProjection(standPages: layout.visible.map(\.item))
    feed.display = self
    projection.standValues = {
      (
        layout.hidden.contains(.navigation) ? nil : ClusterFeed.line(feed.navigation),
        layout.hidden.contains(.weather) ? nil : ClusterFeed.line(feed.weather),
        layout.hidden.contains(.music) ? nil : ClusterFeed.line(feed.music)
      )
    }
    projection.onStandPage = { [weak self] confirmed, ready in
      if self?.confirmed !== confirmed { self?.confirmed = confirmed }
      let active = ready ? confirmed : nil
      if self?.page !== active { self?.page = active }
    }
  }
}
