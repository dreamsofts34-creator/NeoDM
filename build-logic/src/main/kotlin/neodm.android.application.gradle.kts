import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.gradle.api.tasks.testing.Test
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

// Gate fix 2026-11-28 (combined Phase 3+4 gate): the unit-test JVM needs
// the same egress proxy the Gradle daemon uses, or Robolectric cannot
// fetch android-all (MavenArtifactFetcher fails with SSLException — the
// cell blocks direct egress, so all ten Robolectric classes fail with
// zero tests executed). The values come from gradle.properties
// systemProps, which run-build.sh refreshes from the live proxy env
// before every sandbox build; on CI / dev machines without those props
// this is a no-op (tests run direct, as before). localhost stays direct
// (the harness lives there) via http(s).nonProxyHosts.
tasks.withType<Test>().configureEach {
    listOf("http", "https").forEach { scheme ->
        System.getProperty("$scheme.proxyHost")?.let { host ->
            systemProperty("$scheme.proxyHost", host)
            System.getProperty("$scheme.proxyPort")?.let { systemProperty("$scheme.proxyPort", it) }
            System.getProperty("$scheme.proxyUser")?.let { systemProperty("$scheme.proxyUser", it) }
            System.getProperty("$scheme.proxyPassword")?.let { systemProperty("$scheme.proxyPassword", it) }
        }
    }
    System.getProperty("http.nonProxyHosts")?.let { systemProperty("http.nonProxyHosts", it) }
    System.getProperty("https.nonProxyHosts")?.let { systemProperty("https.nonProxyHosts", it) }
}
