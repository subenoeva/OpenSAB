# SAB protocol

The JVM target is consumed by the Android app, session and cluster. The Apple targets are arm64 iPhone and arm64 iOS simulator. There is no Android or Apple UI dependency in the wire code.

- `commonMain` holds assignments, button and mode notifications, request IDs, projection encoding and receipts, vehicle parsing and Current Time Service byte layout. Input timestamps use separate wall and monotonic clocks. Monotonic values are meaningful only within one process.
- `jvmMain` keeps the original crypto, UUID objects, logging and the public `java.time` adapter. JVM projection extensions still accept `ByteArrayOutputStream`.
- `iosMain` supplies clocks, the frame buffer and a silent diagnostic hook. The Apple host owns crypto, BLE and local calendar resolution. No raw vehicle values are logged on Apple.
- `commonTest` exercises both targets. The JVM suite also covers platform adapters, UUIDs and crypto.

From the repository root, run `./gradlew unitTests` for the full Android/JVM suite or `./gradlew :sab:protocol:test` for the JVM protocol tests. The latter delegates to `jvmTest`. On an Apple silicon Mac with Xcode and an installed iOS simulator runtime, also run

```sh
./gradlew :sab:protocol:iosSimulatorArm64Test :sab:protocol:compileKotlinIosArm64
```

Only the simulator debug test binary disables the Kotlin 2.5.0 native cache to work around an Xcode linker issue. Recheck that workaround on the next toolchain update.
