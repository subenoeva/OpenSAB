import CoreLocation
import Foundation

enum RecordingPermission {
  case unknown, allowed, denied, imprecise
}

enum RecordingEvent {
  case permissionChanged
  case point(GPXPoint, accuracy: Double)
  case unavailable
  case failed
}

@MainActor protocol RecordingGPS: AnyObject {
  var permission: RecordingPermission { get }
  var handler: ((RecordingEvent) -> Void)? { get set }
  func request()
  func start()
  func stop()
}

/// Opening the dashboard or the recorder does not create a location manager.
@MainActor
final class RecordingLocation: NSObject, RecordingGPS, @preconcurrency CLLocationManagerDelegate {
  var handler: ((RecordingEvent) -> Void)?
  private let background: Bool

  init(background: Bool = true) {
    self.background = background
    super.init()
  }

  private lazy var manager: CLLocationManager = {
    let source = CLLocationManager()
    source.delegate = self
    source.desiredAccuracy = kCLLocationAccuracyBest
    // Stationary fixes distinguish traffic stops from actual loss of reception.
    source.distanceFilter = kCLDistanceFilterNone
    source.activityType = .automotiveNavigation
    #if os(iOS)
      source.pausesLocationUpdatesAutomatically = false
      source.showsBackgroundLocationIndicator = background
      source.allowsBackgroundLocationUpdates =
        background
        && (Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])?.contains(
          "location") == true
    #endif
    return source
  }()

  var permission: RecordingPermission {
    switch manager.authorizationStatus {
    case .notDetermined: .unknown
    case .authorizedAlways, .authorizedWhenInUse:
      manager.accuracyAuthorization == .fullAccuracy ? .allowed : .imprecise
    default: .denied
    }
  }

  func setBackground(_ enabled: Bool) {
    #if os(iOS)
      guard !background else { return }
      guard enabled || backgroundRequested else { return }
      backgroundRequested = enabled
      manager.showsBackgroundLocationIndicator = enabled
      manager.allowsBackgroundLocationUpdates =
        enabled
        && (Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])?.contains(
          "location") == true
    #endif
  }

  private var backgroundRequested = false
  func request() { manager.requestWhenInUseAuthorization() }
  func start() { manager.startUpdatingLocation() }
  func stop() { manager.stopUpdatingLocation() }

  func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
    handler?(.permissionChanged)
  }

  func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
    for fix in locations {
      guard !background || fix.sourceInformation?.isSimulatedBySoftware != true else { continue }
      let point = GPXPoint(
        lat: fix.coordinate.latitude, lon: fix.coordinate.longitude,
        elevation: (0...40).contains(fix.verticalAccuracy) ? fix.altitude : nil,
        time: fix.timestamp)
      handler?(.point(point, accuracy: fix.horizontalAccuracy))
    }
  }

  func locationManager(_ manager: CLLocationManager, didFailWithError error: any Error) {
    handler?((error as? CLError)?.code == .locationUnknown ? .unavailable : .failed)
  }
}
