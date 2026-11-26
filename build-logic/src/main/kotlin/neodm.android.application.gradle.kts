import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

// Convention plugin for :app. It carries the same shared Android config as
// neodm.android.library (compileSdk, minSdk, compileOptions, testOptions,
// lint, Kotlin toolchain) plus the application-only settings.
//
// NOTE (T011): the shared block is repeated here instead of applying the
// library plugin, because applying `neodm.android.library` to an
// application module fails — no LibraryExtension is registered there, only
// ApplicationExtension. Keep both blocks in sync when the shared config
// changes.
plugins {
    // Bare id, no alias(): the `libs` catalog accessor does not exist in the
    // plugins block of a precompiled script plugin (compilePluginsBlocks
    // compiles it in isolation — alias(libs.plugins...) fails the build
    // with "Unresolved reference 'libs'"). The version resolves from the
    // [plugins] section of gradle/libs.versions.toml.
    id("com.android.application")
}

extensions.configure<ApplicationExtension> {
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        applicationId = "com.dreamsofts.neodm"
        versionCode = 1
        // Placeholder; versioning is owned by the release train, not this feature.
        versionName = "0.1.0-alpha"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    buildFeatures {
        // Explicitly on: T052's applicationId test reads BuildConfig.
        buildConfig = true
    }
}

extensions.configure<KotlinAndroidProjectExtension> {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
