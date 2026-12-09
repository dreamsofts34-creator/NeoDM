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
// Spec 019 (Fulguris fork): the forked browser core lives in its own
// module so the fork boundary stays visible and the license headers
// travel with the code.
// Spec 025 (VS Engine, 2026-12-08): the Video Sniffer Engine lives in its
// own module so the fetcher can be developed, tested and hardened standalone
// before it is wired into the browser. It never touches app/feature code.
include(":vs-engine")
include(":fulguris-core")
// Phase 2.13 (T106): the Macrobenchmark harness — a `com.android.test`
// module, not a shipped module: it is the test APK that measures :app
// on the reference device. It does not change the FR-002 shipped
// ten-module set (see ModuleSetTest: it never appears on :app's
// classpath).
include(":macrobenchmark")
