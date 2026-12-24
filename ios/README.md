# OpenSAB for iOS

Experimental self-build in German. There is no App Store release. Start in the simulator. The full KMP menu on a real TFT, handlebar input with a locked iPhone and repeated ignition cycles still need verification on a stationary motorcycle.

## Build

Use an Apple silicon Mac with Xcode with Swift 6, the iOS and watchOS 26 SDKs, an iPhone simulator, XcodeGen and JDK 17. Keep the whole checkout together. Xcode runs `KMP/xcode.sh` to build the Kotlin framework from source. Allow time for the first dependency download. The iOS Gradle build uses the repository wrapper, Kotlin version catalog and the actual common and Apple sources in `sab/protocol`. It can run without an Android SDK. When updating Kotlin, review the version-specific simulator test cache workaround in both builds and refresh the runtime notice under `LICENSES/`.

From the repository root run

```sh
cd ios
xcodegen generate
open OpenSAB.xcodeproj
```

Select the **OpenSAB** scheme and an iPhone simulator. Open **Fahren → KMP-Simulation** to explore the menu without Bluetooth. **Übersicht → Verbinden & testen → Simulation starten** runs the connection demo separately. Try **Touren → Hafenrunde · Demo** for a sample route.

The simulator demo has more pages than the stationary bike test. On the bike, the KMP test menu covers navigation, weather and music. Swift owns Bluetooth, credentials, cryptography and audio. Keep the Swift session available as a fallback. An acknowledgement of a mode request does not grant display access. Wait for the mode notification and use the handlebar switch if needed.

For a physical iPhone, set the project build setting `OPENSAB_BUNDLE_ID` in Xcode to a unique lowercase reverse-DNS identifier beginning with a letter. Select your development team for the signing targets. The watch and widget identifiers follow the app ID. Regenerating the project from `project.yml` replaces local Xcode changes. Keep signing details out of source control.

## Tests

Run these commands from `ios/`. Substitute an installed simulator name. For a quick German UI check on a dedicated simulator, change the last argument to `-only-testing:OpenSABUITests/SmokeTests`. The physical volume button test requires a separate device session.

```sh
# Boot an iPhone simulator first. Set SIMULATOR_UDID if more than one is booted.
KMP/verify.sh
swift test --package-path Core
xcodebuild -project OpenSAB.xcodeproj -scheme OpenSAB \
  -destination 'platform=iOS Simulator,name=iPhone 17' \
  -parallel-testing-enabled NO test -only-testing:OpenSABTests
```

## Optional media setup

- **Spotify** uses the redirect URI shown under **Musik → Spotify**. Register that exact URI with Spotify again if you change the app ID. Enter only the client ID. Keep the client secret out of the app.
- **Other players** use three shortcuts. In Shortcuts, create `OpenSAB Play` (toggle playback), `OpenSAB Next` (next track) and `OpenSAB Back` (previous song). Each needs just one action. Playback support depends on the active player.
- To bundle importable templates instead, review `Scripts/media_shortcuts.py`. Running `python3 Scripts/media_shortcuts.py --sign` on macOS submits the three fixed workflows to Apple for signing in “anyone” mode and verifies the returned files. Then rerun `xcodegen generate`. Signed files stay local.

## Source layout

`App/` contains the SwiftUI screens, CoreBluetooth transport and platform integrations. `Core/` is the Swift package for protocol handling and the fallback session. `KMP/` connects the shared Kotlin code to Swift. `Shared/` contains types used by the companion targets in `WatchApp/` and `TourWidget/`. Dependency license texts are in `LICENSES/`. Keep personal logs, routes and backups out of contributions.

M-Unimaster – Beta tester and iOS version contributor
