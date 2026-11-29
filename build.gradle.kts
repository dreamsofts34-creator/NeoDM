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

// Navigation-Compose 2.10.2 (plan pin) pulls androidx.lifecycle 2.11.0
// transitively via navigation-common, and lifecycle 2.11.0 requires
// compileSdk 37 — but Google has not published platforms;android-37
// (verified 2026-11-26), so the project stays on compileSdk 36. Force
// the lifecycle family back to the catalog-pinned 2.10.0 (the version
// Phase 0 already built green). Navigation 2.10.2 only uses stable
// lifecycle APIs (LifecycleOwner / ViewModel / SavedStateHandle) that
// exist in 2.10.0; revisit when compileSdk 37 exists.
allprojects {
    configurations.all {
        resolutionStrategy.eachDependency {
            if (requested.group == "androidx.lifecycle") {
                useVersion(libs.versions.lifecycle.get())
            }
        }
    }
}
