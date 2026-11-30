plugins {
    id("neodm.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.dreamsofts.neodm.data"
}

ksp {
    // Room schema v1 JSON is committed under core-data/schemas/ (data-model.md).
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core-runtime"))
    implementation(libs.room.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.coroutines.core)
    implementation(libs.hilt.android)
    // Phase 3.6 (FR-3.6-05, T051): Keystore+Tink credential store.
    implementation(libs.tink.android)

    ksp(libs.room.compiler)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Test-only: real in-memory Room on the JVM for T006a (SC-005a).
    testImplementation(libs.sqlite.bundled)
    // Robolectric + androidx.test:core (ApplicationProvider) for JVM
    // tests that need an Application (FtsSearchTest, QueueTest).
    testImplementation(libs.robolectric)
    testImplementation(libs.test.core)
}
