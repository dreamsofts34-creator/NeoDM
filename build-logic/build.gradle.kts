plugins {
    `kotlin-dsl`
}

dependencies {
    // Plugin-marker artifacts on the compile classpath so the convention
    // plugins can reference AGP and KGP classes (LibraryExtension,
    // ApplicationExtension, KotlinAndroidProjectExtension, JvmTarget).
    // Versions come from the catalog — no literals here (contract C-3).
    // NOTE: these must be LIBRARY entries pointing at the marker
    // artifacts. A plugin alias (libs.plugins.*) must never be used as a
    // dependency: it resolves to a marker coordinate such as
    // com.android.library:9.5.3, which Gradle cannot convert to a
    // Dependency and fails configuration (CI run 45745761780).
    implementation(libs.agp.library.plugin)
    implementation(libs.kotlin.compose.plugin)
    implementation(libs.kotlin.gradle.plugin)
}
