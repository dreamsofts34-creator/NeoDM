plugins {
    id("neodm.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // Phase 2.12 (T087): the journal snapshot is kotlinx.serialization JSON.
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.dreamsofts.neodm.runtime"
}

dependencies {
    implementation(libs.coroutines.core)
    implementation(libs.hilt.android)
    implementation(libs.kotlinx.serialization.json)

    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
