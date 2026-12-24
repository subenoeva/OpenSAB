#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
./gradlew "$@" iosSimulatorArm64Test assembleSABReceiptReleaseXCFramework

framework="$PWD/build/XCFrameworks/release/SABReceipt.xcframework"
mkdir -p build/bridge
compile_bridge() {
  local sdk=$1 suffix=$2
  xcrun --sdk "$sdk" swiftc -swift-version 6 -sdk "$(xcrun --sdk "$sdk" --show-sdk-path)" \
    -target "arm64-apple-ios26.0$suffix" -F "$framework/ios-arm64$suffix" \
    -framework SABReceipt -lc++ -module-cache-path "$PWD/.build/modules" \
    ../Core/Sources/SABProtocol/Codec.swift swift/*.swift -o "build/bridge/$sdk"
}
compile_bridge iphoneos ""
compile_bridge iphonesimulator "-simulator"
xcrun simctl spawn "${SIMULATOR_UDID:-booted}" "$PWD/build/bridge/iphonesimulator" \
  "$PWD/../Core/Tests/SABTests/SABVectors.json"

# Compare against the unmodified Swift Session and SimulatedBTU on the simulator only.
sim=(xcrun --sdk iphonesimulator swiftc -swift-version 6 -parse-as-library
  -sdk "$(xcrun --sdk iphonesimulator --show-sdk-path)" -target arm64-apple-ios26.0-simulator
  -module-cache-path "$PWD/.build/modules")
"${sim[@]}" -module-name SABProtocol -emit-module -emit-module-path build/bridge/SABProtocol.swiftmodule \
  -emit-object ../Core/Sources/SABProtocol/Codec.swift -o build/bridge/SABProtocol.o
"${sim[@]}" -I build/bridge -F "$framework/ios-arm64-simulator" -framework SABReceipt -lc++ \
  build/bridge/SABProtocol.o ../Core/Sources/SABSession/*.swift simulation/*.swift \
  -o build/bridge/compare
xcrun simctl spawn "${SIMULATOR_UDID:-booted}" "$PWD/build/bridge/compare"
