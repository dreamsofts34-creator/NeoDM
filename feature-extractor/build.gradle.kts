plugins {
    id("neodm.android.library")
    // Phase 5.3 (T117): the quality picker + extractor screen are
    // Compose; the plugin adds the BOM platform, the `compose` bundle,
    // activity-compose and lifecycle-runtime-compose.
    id("neodm.compose")
}

android {
    namespace = "com.dreamsofts.neodm.extractor"
}

dependencies {
    implementation(project(":core-data"))
    implementation(project(":core-engine"))
    implementation(project(":core-network"))
    implementation(project(":core-runtime"))
    implementation(project(":automation"))
    implementation(libs.coroutines.core)
    // Phase 5.6 (T139): the site extractors parse public JSON APIs
    // with kotlinx.serialization (runtime only — `parseToJsonElement`,
    // no codegen, no plugin). jsoup was verified (1.24.1, MIT) but NOT
    // added: no site extractor parses HTML (see
    // specs/010-phase-4-5/logs/dependency-check.md).
    implementation(libs.kotlinx.serialization.json)
    // Phase 5.3 (T117): OkHttpManifestFetcher builds its requests on
    // OkHttp directly. core-network declares okhttp as implementation,
    // so it is not inherited — this module declares it directly.
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)
    // Phase 5.3 (T117): ExtractorViewModel (plain ViewModel, built by
    // MainActivity through a factory with Hilt-injected deps — the
    // module itself takes no Hilt plugin).
    implementation(libs.lifecycle.viewmodel.compose)

    testImplementation(libs.junit)
    testImplementation(libs.archunit.junit4)
    testImplementation(libs.coroutines.test)
}
