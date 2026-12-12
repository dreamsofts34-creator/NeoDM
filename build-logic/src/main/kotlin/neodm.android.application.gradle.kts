import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.JavaVersion
import org.gradle.api.tasks.Exec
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

// ---- Release train + signing (spec 012, US-8.10, T022–T024) ----

// Release train (Decision 8.4-1): versionCode = major × 1,000,000
// + minor × 10,000 + patch × 100 + build; versionName = the train
// name (Alpha builds are "1.0.0-alpha.N", N = build). The first real
// version is assigned at the Alpha gate — bump these four numbers
// there; the scheme never changes.
val releaseMajor = 1
val releaseMinor = 0
val releasePatch = 0
val releaseBuild = 18
val releaseVersionName = "1.0.0-beta.6"
val releaseVersionCode = releaseMajor * 1_000_000 + releaseMinor * 10_000 + releasePatch * 100 + releaseBuild

// Release signing (T022): the owner-held release key comes from the
// environment (CI secret / local env) — NEVER in the repo. All four
// variables must be set; a partial set counts as absent.
val ownerKeystorePath = System.getenv("NEODM_RELEASE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val ownerKeystorePassword = System.getenv("NEODM_RELEASE_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val ownerKeyAlias = System.getenv("NEODM_RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val ownerKeyPassword = System.getenv("NEODM_RELEASE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val useOwnerKey = ownerKeystorePath != null && ownerKeystorePassword != null &&
    ownerKeyAlias != null && ownerKeyPassword != null
val ownerKeystoreFile = ownerKeystorePath?.let { file(it) }

// Dev fallback (T022 decision, 2026-11-30): the release build must be
// producible today without the owner key, so without it the build is
// DEV-SIGNED with a local keystore under the build dir (never
// committed — build/ is git-ignored; never the debug key). The
// passwords below are fixed dev-only values, NOT secrets and NOT
// production — they are visible here on purpose. A dev-signed build
// must NEVER ship to Play as-is; the owner action is in
// logs/release-config.md.
// PKCS12 (keytool's default) forces the key password to equal the
// store password and ignores -keypass — so DEV_KEY_PASSWORD MUST
// equal DEV_KEYSTORE_PASSWORD. A different key password makes the
// release signing fail ("Get Key failed: Given final block not
// properly padded") even though the keystore opens fine (2026-11-30).
val DEV_KEYSTORE_PASSWORD = "neodm-dev-store"
val DEV_KEY_ALIAS = "neodm-dev"
val DEV_KEY_PASSWORD = DEV_KEYSTORE_PASSWORD
val devKeystoreFile = layout.buildDirectory.file("dev-release.keystore").get().asFile

// Loud warning, only when a release task is actually requested — a
// debug build must not print a release-signing warning.
val releaseRequested = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
if (!useOwnerKey && releaseRequested) {
    logger.lifecycle(
        """
        |==============================================================
        | NeoDM release signing: NO owner key in the environment.
        | This release build will be DEV-SIGNED with a local keystore
        | (app/build/dev-release.keystore, alias neodm-dev) — it is NOT
        | production-signed and must NEVER ship to Play as-is.
        | For a production-signed build, set:
        |   NEODM_RELEASE_KEYSTORE_FILE, NEODM_RELEASE_KEYSTORE_PASSWORD,
        |   NEODM_RELEASE_KEY_ALIAS, NEODM_RELEASE_KEY_PASSWORD
        | See specs/012-phase-8-9/logs/release-config.md.
        |==============================================================
        """.trimMargin()
    )
}

// Generates the dev fallback keystore, only when a release build runs
// without the owner key. Guarded by onlyIf — never regenerates.
tasks.register<Exec>("generateDevReleaseKeystore") {
    description = "Generates the local dev release keystore (dev-signed Alpha builds only — never production)."
    group = "neodm"
    onlyIf { !useOwnerKey && !devKeystoreFile.exists() }
    doFirst { devKeystoreFile.parentFile.mkdirs() }
    commandLine(
        "keytool", "-genkeypair",
        "-keystore", devKeystoreFile.absolutePath,
        "-alias", DEV_KEY_ALIAS,
        "-keyalg", "RSA", "-keysize", "2048",
        "-validity", "10000",
        "-storepass", DEV_KEYSTORE_PASSWORD,
        "-keypass", DEV_KEY_PASSWORD,
        "-dname", "CN=NeoDM Dev, O=Dreamsofts",
        "-noprompt",
    )
}

// The keystore must exist before AGP validates/signs the release.
// (matching + configureEach is lazy — safe regardless of when AGP
// creates these tasks.)
tasks.matching { it.name == "validateSigningRelease" || it.name == "packageRelease" }.configureEach {
    if (!useOwnerKey) dependsOn("generateDevReleaseKeystore")
}

extensions.configure<ApplicationExtension> {
    // Spec 015 (native WebView engine): compileSdk back to 36 — GeckoView
    // 161 (the only reason for 37.2) is gone. androidx.core:core-ktx is
    // pinned to 1.16.0 (the highest version that compiles against 36);
    // 1.19.1 needs compileSdk 37+ (`:app:checkDebugAarMetadata` fails on
    // it — verified 2026-11-30). ShortcutManagerCompat (the only
    // core-ktx API used — "Add to Home screen") exists since 1.0, so
    // 1.16.0 loses nothing. targetSdk stays 36 — compileSdk (what we
    // compile against) and targetSdk (runtime behaviour) are independent.
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        applicationId = "com.dreamsofts.neodm"
        // Release train (spec 012, Decision 8.4-1, T023):
        // versionCode = major × 1,000,000 + minor × 10,000 + patch × 100 + build.
        // The first real version is assigned at the Alpha gate — bump the
        // four numbers in releaseVersion* above; the scheme never changes.
        versionCode = releaseVersionCode
        versionName = releaseVersionName
    }

    // Release signing (spec 012, US-8.10, T022): the owner-held release
    // key comes from the environment (CI secret / local env) — NEVER in
    // the repo. All four variables must be set; a partial set counts as
    // absent. Without the owner key the release is DEV-SIGNED with the
    // local keystore below (loud warning at configuration time) — it is
    // never silently signed with the debug key, and it is never claimed
    // to be production-signed. See logs/release-config.md.
    signingConfigs {
        create("release") {
            if (useOwnerKey) {
                // useOwnerKey guarantees all four are non-null.
                storeFile = ownerKeystoreFile!!
                storePassword = ownerKeystorePassword!!
                keyAlias = ownerKeyAlias!!
                keyPassword = ownerKeyPassword!!
            } else {
                storeFile = devKeystoreFile
                storePassword = DEV_KEYSTORE_PASSWORD
                keyAlias = DEV_KEY_ALIAS
                keyPassword = DEV_KEY_PASSWORD
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            // R8 full mode (AGP 9 default) + resource shrinking (T024).
            // Keep-rules live in app/proguard-rules.pro (Hilt, Room,
            // kotlinx.serialization, OkHttp, WorkManager, Ktor/Netty,
            // MCP SDK). The mapping file is retained per release
            // (app/build/outputs/mapping/release/mapping.txt).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Release ABIs (spec 012, FR-921): arm64-v8a + armeabi-v7a.
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
        }
        getByName("debug") {
            // Debug adds x86_64 for the emulator (FR-921).
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }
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
