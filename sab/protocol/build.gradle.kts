@file:OptIn(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeCacheApi::class)

import org.jetbrains.kotlin.gradle.plugin.mpp.DisableCacheInKotlinVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    alias(libs.plugins.kover)
}

kotlin {
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")
    jvmToolchain(17)
    jvm()
    iosArm64()
    iosSimulatorArm64 {
        binaries.withType<TestExecutable>().configureEach {
            disableNativeCache(
                version = DisableCacheInKotlinVersion.`2_5_0`,
                reason = "Xcode 27.3 cannot resolve debug objects in the cached Kotlin standard library"
            )
        }
    }

    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmMain.dependencies { implementation(project(":logging")) }
        jvmTest.dependencies { implementation(libs.junit) }
    }
}

// Keep the existing root unitTests task and CI invocation JVM-only.
tasks.register("test") {
    group = "verification"
    description = "Runs shared and JVM protocol tests on the JVM."
    dependsOn("jvmTest")
}
