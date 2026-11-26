// Included build for the NeoDM convention plugins.
// No extra plugins are applied here; this file only makes the root version
// catalog ("libs") visible to the precompiled script plugins so they can
// reference versions without literals (contract C-3).
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
