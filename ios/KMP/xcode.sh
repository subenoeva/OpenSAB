#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
case "$PLATFORM_NAME" in
  iphoneos) task=linkReleaseFrameworkIosArm64 ;;
  iphonesimulator) task=linkReleaseFrameworkIosSimulatorArm64 ;;
  *) echo "error: Unsupported OpenSAB platform $PLATFORM_NAME" >&2; exit 1 ;;
esac
# Let Gradle check inputs, including the portable Kotlin sources, on every Xcode build.
./gradlew "$task" --quiet
