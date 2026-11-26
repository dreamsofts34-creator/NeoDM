import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.JavaVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

// Convention plugin for library modules. Written against the AGP 9 new DSL
// (com.android.build.api.dsl.*): no legacy `android.kotlinOptions`, no
// deprecated variant API. The namespace is supplied per module in the
// module's own build.gradle.kts (`android { namespace = ... }`).
plugins {
    // Bare id, no alias(): the `libs` catalog accessor does not exist in the
    // plugins block of a precompiled script plugin (compilePluginsBlocks
    // compiles it in isolation — alias(libs.plugins...) fails the build
    // with "Unresolved reference 'libs'"). The version resolves from the
    // [plugins] section of gradle/libs.versions.toml.
    id("com.android.library")
}

extensions.configure<LibraryExtension> {
    compileSdk = 36

    defaultConfig {
        minSdk = 29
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
}

extensions.configure<KotlinAndroidProjectExtension> {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
