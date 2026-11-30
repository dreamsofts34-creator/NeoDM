plugins {
    id("neodm.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.dreamsofts.neodm.network"
}

dependencies {
    implementation(project(":core-runtime"))
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)
    implementation(libs.coroutines.core)
    implementation(libs.hilt.android)
    // Phase 2.9 (FR-905, T048): Apache Commons Net 3.12.0 (Apache-2.0,
    // license-checked at implement time) — FTPClient/FTPSClient only.
    implementation(libs.commons.net)

    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
