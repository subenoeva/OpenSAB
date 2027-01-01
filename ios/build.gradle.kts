@file:OptIn(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeCacheApi::class)

import org.jetbrains.kotlin.gradle.plugin.mpp.DisableCacheInKotlinVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    alias(libs.plugins.kover)
}

kotlin {
    jvmToolchain(17)
    jvm()
    val phone = iosArm64()
    val simulator = iosSimulatorArm64 {
        binaries.withType<TestExecutable>().configureEach {
            disableNativeCache(
                version = DisableCacheInKotlinVersion.`2_5_0`,
                reason = "Xcode 27.3 cannot resolve debug objects in the cached Kotlin standard library"
            )
        }
    }

    listOf(phone, simulator).forEach { target ->
        target.binaries.framework {
            baseName = "OpenSABKit"
            isStatic = true
            binaryOption("bundleId", "com.opensab.ios.kit")
        }
    }

    sourceSets {
        commonMain.dependencies { implementation(project(":sab:session")) }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(project(":domain"))
            implementation(libs.junit)
        }
    }
}
