// Root build file: plugin aliases (apply false) + the KGP buildscript pin.
//
// AGP 9 has built-in Kotlin: the `org.jetbrains.kotlin.android` plugin must
// NOT be applied anywhere. The Kotlin Gradle Plugin version is pinned here
// via a buildscript classpath entry (AGP 9.0 release notes). This is the
// single sanctioned exception to contract C-3 (no version literal outside
// the version catalog), alongside the Gradle wrapper version.

buildscript {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}
