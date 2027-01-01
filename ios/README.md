# OpenSAB for iOS (experimental)

The root Gradle build produces a static OpenSABKit framework for arm64. SessionPreview
is a main-thread simulation. It submits a start to the shared session owner, waits at
the synthetic link boundary and handles simulated display ownership. It cannot reach
Bluetooth, authentication, storage or a real display. Stop waits asynchronously for
the owner to finish before publishing STOPPED. Detach with observe(null) on teardown.

From the repository root with the usual Android prerequisites, JDK 17 and, for
Apple targets, an Apple silicon Mac with Xcode and an installed simulator runtime:

    ./gradlew :ios:jvmTest
    ./gradlew :ios:iosSimulatorArm64Test :ios:linkDebugFrameworkIosSimulatorArm64 :ios:linkReleaseFrameworkIosArm64

The generated headers under ios/build/bin/*/*Framework/OpenSABKit.framework/Headers
expose the preview, ChannelCatalog for service and characteristic UUIDs, and
AppleLinkPort / AppleLinkListener for native operations and callbacks. The latter
are transport interfaces, never UI state. Session and protocol remain implementation
dependencies. Neither a simulator run nor device compilation
validates radio or hardware behavior.

## SwiftUI client

The project source is ios/project.yml. Install Xcode with an iOS 27 SDK and
runtime, plus XcodeGen 2.49.0. Select an available iPhone simulator from
the output below and substitute its UDID:

    xcrun simctl list devices available
    ios/verify.sh <simulator-udid>

This links both Kotlin frameworks, generates the project, runs Swift unit and
UI tests, compiles an unsigned generic iPhone Release, and inspects both app
manifests for unwanted capabilities. Add OFFLINE=1 for cached Gradle dependencies.
For interactive testing, open ios/OpenSAB.xcodeproj after verification, select
the OpenSAB scheme and an iOS 27 iPhone simulator, then Run. Repeat verification
after changing Kotlin or project.yml. The target uses simulator Debug and device
Release framework paths by configuration. No developer team or physical device
is required for this workflow.

English is the source language. Keep the German translation beside it in
App/Localizable.xcstrings. State changes use typed Kotlin events, independent of
labels. The UI tests repeat start, grant, return, re-entry and stop in both
languages, requesting larger text in German. Run catalog and manifest checks
from the repository root with:

    python3 -B -m unittest discover -s ios/ci -v

## Offline menu preview

Choose **Start simulation**, then **Show OpenSAB**. Use the up and down arrows
to browse seven demo entries. Ride follows Volume. Open Ride to see a sample
distance and duration without starting a recording or accessing location.
Open Navigation, return to Honda and show OpenSAB
again to restore the same card. Stopping resets the next session to Weather.
The empty inbox has no composer. All other cards are read-only samples.
See [menu behaviour and tests](MENU-NEXT.md) for the shared preview contract.

## Apple discovery boundary

AppleSABTransport is dormant in the default project. There is no Bluetooth
usage declaration or scan entry there. The separate pilot requires an explicit scan and
one scan-local token. The channel allowlist comes from the protocol catalog.
Discovery reports properties and platform write budgets only. It cannot
establish verification or grant a display. A missing firmware service is
reportable during inspection and prevents a profile-specific full test.
Each new attempt needs a new adapter, central and selection, including after
timeout. InspectionTests and SABDiscoveryTests use synthetic data.

## Selected link contract

AppleLinkPort adapts one already selected, discovered peripheral. AppleGattTransport
serializes requests, distinguishes write budgets, confirms subscriptions, and
retires the link on ambiguous cancellation. The port carries only allowlisted
channel names, transient request numbers and operation bytes. Do not retain or
log payloads. Kotlin tests use a synthetic port and a virtual clock.

The Swift implementation binds each callback to its link, characteristic and
pending operation. Discovery defaults to inspection, which rejects all
characteristic operations. Full mode requires a complete profile and confirmed
subscriptions before assignment. CoreBluetooth write completion is not a
protocol receipt. Expiry closes the link instead of reusing its callbacks.
Synthetic Swift tests exercise identity, cancellation, capacity and late events.

## Already-paired verification only

The native verifier uses the existing paired verification routines from #56.
Keychain lookup is local, noninteractive and read-only. Missing, locked, denied
and malformed results stop verification. A separate app identity has no access
to credentials from another app. No provisioning, replacement,
migration or first pairing is implemented. Only the typed outcome reaches
the shared session. PairedVerificationTests inject synthetic status codes and
fixtures. They do not inspect the Keychain or demonstrate lock-state behavior.

## Stationary display participant

StationaryPages is an internal session participant with two test pages. A draw
requires a confirmed screen hold. Loss invalidates pending draws and a new hold
starts on page A. The Kotlin suite exercises synthetic receipts, ownership
changes and input. Only a physical TFT can confirm the rendered result.

## Shared owner

A full test may consume one selected, complete link once. Native verification
runs on that same link. A typed failure terminates setup before assignment.
StationarySession wires the shared pipeline and controller with no automatic
retry, assumed display grant or background restoration. Stop cancels the
attempt, retires the transport and drops the observer. The simulator-only
SimulatedMotorcycle drives the same owner without any real credential or
Bluetooth call. Its outcomes are test inputs, never a production fallback.

## Recovery

SessionRecovery hands opaque loss tickets to the shared foreground policy.
Only fresh evidence for the same selection may reopen a retired session once.
Failed setup, cold launch and manual stop do not imply that a peer is present.
The UI does not schedule another retry timer. SessionRecoveryTests use an
injected monotonic clock and synthetic callbacks. Actual system restoration
and operation with a locked iPhone remain untested.

Choose Simulate Bluetooth inspection while stopped to explore complete,
incomplete and denied profiles. InspectionUITests cover both languages.
This flow creates a SimulatedInspection only and has no characteristic operations.

In Debug on the simulator, choose Simulate shared session for a synthetic
end-to-end run. Start, grant the display, change pages, return to Honda and
grant again. Dropping the simulated connection offers one evidence-driven
return. SessionLabUITests exercise this sequence in both languages.

StationaryPilot separates explicit scan, inspection and full-test intent.
Its tests inject a synthetic link. Opaque choices are scoped to one scan and
the application rejects duplicate names. A name is a local selection aid,
never proof of verification. No path imports credentials from another build.

## Optional foreground-only stationary project

The default project remains offline. To compile the separate opt-in project
without installation, run the following from the root:

    ios/verify-stationary.sh

Only the separate stationary project on a physical iPhone has the native
entry point. Its bundle ID is com.opensab.ios.stationary. A fresh installation
has no paired credential and cannot complete verification. It cannot inherit
another app's credentials. There is no import, enrollment, update or reset path.
A compatible, already provisioned identity would be needed to test the full
display flow on hardware. Never substitute a simulated verification outcome.

The user must first start a scan and choose a named motorcycle. A scan-local
name is shown for selection only. Inspection reads service metadata. It must
not issue characteristic operations. The user must separately confirm a
full test on the same connection. No first-pairing write is allowed. Only
successful native verification and the shared reference profile check permit
assignment. The reference profile is CB650R series 0536, firmware 10.01,
display 07 and switch type 0. Only a confirmed grant permits a display write.
An acknowledgement alone cannot prove what was shown.

Backgrounding ends the stationary test. This target does not request background
modes, automatically reconnect or claim locked-screen support. On a stationary
motorcycle, separately verify permission denial, explicit selection, no writes
during inspection, missing credential failure, stop and radio loss. Only with
legitimate existing credentials check the A/B sequence and return to Honda.
The simulator uses synthetic links and cannot verify any of those physical paths.

## Continuous integration

The iOS job in [ios.yml](../.github/workflows/ios.yml) uses one hosted arm64 Xcode 27
runner and JDK 17. Gradle setup restores cached Gradle state. Only pushes to main
can save it. A cache miss must still allow the job to complete. XcodeGen 2.49.0
is downloaded and checked against its pinned SHA-256 for each job.

The workflow discovers all Kotlin simulator tests and iPhone compile tasks, then
runs both lists together with `--continue`. It requires both targets for logging,
protocol, session and the iOS framework. The count summary runs even after Gradle
fails. Both Swift bundles must run and pass. The offline client runs in the
simulator. Both ordinary and stationary iPhone builds are unsigned, and CI never
launches the stationary target. Android and the public guard remain separate.

To replay the gates locally in Bash, start in a clean checkout with Xcode 27,
a compatible simulator and XcodeGen 2.49.0. Select a dedicated test simulator
instead of the automatic choice if you share a development machine.

    set -eo pipefail
    python3 -B -m unittest discover -s ios/ci -v
    targets="$(./gradlew --quiet tasks --all | python3 ios/ci/check_tests.py targets)"
    read -ra tests <<< "$(sed -n 's/^tests=//p' <<< "$targets")"
    read -ra device <<< "$(sed -n 's/^device=//p' <<< "$targets")"
    ./gradlew --continue "${tests[@]}" "${device[@]}"
    python3 .github/scripts/count_ios_tests.py "${tests[@]}"
    python3 ios/ci/check_tests.py kotlin
    sim="$(xcrun simctl list devices available -j | python3 ios/ci/select_simulator.py)"
    export DERIVED_DATA="$(mktemp -d)"
    ios/verify.sh "$sim"
    xcrun xcresulttool get test-results tests --path "$DERIVED_DATA"/Logs/Test/*.xcresult | python3 ios/ci/check_tests.py swift
    ios/verify-stationary.sh

Use fresh Derived Data per attempt. Missing targets, an empty required suite,
ambiguous test results or missing Apple prerequisites fail the job. Cancellation
supplies no evidence of a passing run.
