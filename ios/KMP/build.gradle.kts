@file:OptIn(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeCacheApi::class)

import org.jetbrains.kotlin.gradle.plugin.mpp.DisableCacheInKotlinVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    kotlin("multiplatform") version libs.versions.kotlin.get()
}

// Compile the original protocol sources into the Swift framework. This keeps
// the self-build independent of Android SDK configuration and JVM dependencies.
val protocol = file("../../sab/protocol/src")
require(protocol.resolve("commonMain/kotlin").isDirectory) { "Keep ios alongside sab/protocol in this checkout" }

kotlin {
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")
    val simulator = iosSimulatorArm64()
    simulator.binaries.withType<TestExecutable>().configureEach {
        disableNativeCache(
            version = DisableCacheInKotlinVersion.`2_5_0`,
            reason = "Xcode 27.3 cannot resolve debug objects inside the cached Kotlin stdlib archives"
        )
    }
    val apple = XCFramework("SABReceipt")
    listOf(simulator, iosArm64()).forEach {
        it.binaries.framework {
            baseName = "SABReceipt"
            isStatic = true
            apple.add(this)
        }
    }

    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        commonMain { kotlin.srcDir(protocol.resolve("commonMain/kotlin")) }
        commonTest { kotlin.srcDir(protocol.resolve("commonTest/kotlin")) }
        iosMain { kotlin.srcDir(protocol.resolve("iosMain/kotlin")) }
    }
}
