plugins {
    id("neodm.android.library")
    id("neodm.compose")
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.dreamsofts.neodm.browser"

    // Lane-4B diagnostic fix 2026-11-28 ~04:30 PKT: the AIDL service
    // (IBrowserService.aidl, lane 4A T031) never generated — no
    // `compileDebugAidl` task existed in the graph, so BrowserProcess.kt
    // failed with `Unresolved reference 'IBrowserService'`. AIDL is
    // pinned by contracts §1.3 (never switch transports); this enables
    // it explicitly rather than relying on the default.
    buildFeatures {
        aidl = true
    }
}

ksp {
    // browser.db schema v1 JSON is committed under feature-browser/schemas/ (data-model.md §2).
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-data"))
    implementation(project(":core-network"))
    implementation(project(":core-runtime"))
    // Spec 025 Batch E (§4): the service-worker bridge
    // (ServiceWorkerDownloadBridge) for the plain download
    // hand-off. No cycle: :fulguris-core does not depend on
    // :feature-browser.
    implementation(project(":fulguris-core"))
    implementation(libs.room.runtime)
    // Spec 015 (native WebView engine): androidx.webkit for the
    // multi-profile incognito (ProfileStore) and page darkening
    // (WebSettingsCompat). GeckoView is gone.
    implementation(libs.webkit)

    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.archunit.junit4)
    // T064: raw bundled SQLite for the 50k-row history query-plan proof (JVM).
    testImplementation(libs.sqlite.bundled)
}
