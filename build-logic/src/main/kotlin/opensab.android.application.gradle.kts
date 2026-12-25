import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.application")
}

android {
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        targetSdk = 37
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// A test often calls something only to see that it does not throw. The option of the Kotlin plugin for this,
// returnValueCheckerModeForTests, does not reach the test tasks that the Android plugin creates.
tasks.withType<KotlinCompile>().configureEach {
    if (name.endsWith("TestKotlin")) {
        compilerOptions.freeCompilerArgs.add("-Xreturn-value-checker=disable")
    }
}
