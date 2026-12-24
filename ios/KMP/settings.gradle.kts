pluginManagement {
    repositories { mavenCentral() }
}
dependencyResolutionManagement {
    versionCatalogs {
        create("libs") { from(files("../../gradle/libs.versions.toml")) }
    }
    repositories { mavenCentral() }
}
rootProject.name = "opensab-receipt"
