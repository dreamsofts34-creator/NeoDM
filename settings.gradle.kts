pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "neodm"
includeBuild("build-logic")
include(":app")
include(":core-runtime")
include(":core-data")
include(":core-network")
include(":core-engine")
include(":feature-downloads")
include(":feature-browser")
include(":feature-extractor")
include(":feature-torrent")
include(":automation")
include(":harness")
