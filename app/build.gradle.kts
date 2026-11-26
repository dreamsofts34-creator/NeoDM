plugins {
    id("neodm.android.application")
    id("neodm.compose")
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.dreamsofts.neodm"
}

dependencies {
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.archunit.junit4)
    testImplementation(libs.junit)
    androidTestImplementation(libs.compose.ui.test.junit4)

    // All modules are wired here so a typo in a module name or a missing
    // dependency fails the build instead of failing silently at runtime.
    implementation(project(":core-runtime"))
    implementation(project(":core-data"))
    implementation(project(":core-network"))
    implementation(project(":core-engine"))
    implementation(project(":feature-downloads"))
    implementation(project(":feature-browser"))
    implementation(project(":feature-extractor"))
    implementation(project(":feature-torrent"))
    implementation(project(":automation"))
}
