import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.ReturnValueCheckerMode

plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
    // A test often calls something only to see that it does not throw.
    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    returnValueCheckerModeForTests = ReturnValueCheckerMode.Disabled
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    add("testImplementation", libs.findLibrary("junit").get())
}

tasks.withType<Test>().configureEach {
    useJUnit()
}
