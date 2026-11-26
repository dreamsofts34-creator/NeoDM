plugins {
    `kotlin-dsl`
}

dependencies {
    // Plugin-marker artifacts on the compile classpath so the convention
    // plugins can reference AGP and KGP classes (LibraryExtension,
    // ApplicationExtension, KotlinAndroidExtension, JvmTarget).
    // Versions come from the catalog — no literals here (contract C-3).
    implementation(libs.plugins.android.library)
    implementation(libs.plugins.kotlin.compose)
    implementation(libs.kotlin.gradle.plugin)
}
