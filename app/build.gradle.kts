plugins {
    id("neodm.android.application")
    id("neodm.compose")
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.dreamsofts.neodm"
    // Phase 7 (Netty LAN engine): the Netty jars ship the same
    // META-INF files many times over (jar index, version
    // properties, module-info, license texts, Maven metadata,
    // GraalVM native-image configs) and AGP fails the java-res
    // merge on the duplicates. All of them are build-time metadata
    // never read at runtime on Android, so exclude exactly those
    // paths (measured: every duplicate META-INF file across the
    // 24 Netty 4.2.17 jars) — nothing else.
    // Phase 8.4 (T024): Netty QUIC also ships desktop native
    // libraries (macOS .jnilib + Windows .dll) under META-INF/native
    // — for the JVM/desktop, never read at runtime on Android, and
    // ~18 MB in the debug APK (measured 2026-11-30: 6.8 + 6.5 + 4.5 MB).
    // Exclude the whole directory; Android natives live in lib/<abi>/,
    // never here.
    packaging {
        resources {
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
            excludes += "META-INF/versions/11/module-info.class"
            excludes += "META-INF/license/*"
            excludes += "META-INF/NOTICE.txt"
            excludes += "META-INF/LICENSE.txt"
            excludes += "META-INF/maven/**"
            excludes += "META-INF/native-image/**"
            excludes += "META-INF/native/**"
        }
    }
}

dependencies {
    implementation(libs.hilt.android)
    implementation(libs.navigation.compose)
    // Phase 3 (T010): hiltViewModel() in the NavHost (1.3.0).
    implementation(libs.hilt.navigation.compose)
    // Phase 3 (T005): the token bottom nav icons (Browser / Downloads /
    // Settings) — material-icons-core, BOM-managed, no new version pin.
    implementation(libs.compose.material.icons.core)
    // Download + Language live in the extended set, not core.
    implementation(libs.compose.material.icons.extended)
    // Phase 2.13 (T106, FR-1306): installs the Baseline Profile on
    // devices below Android 13 (the system installs it natively above).
    // Minimum recommended version per the Baseline Profiles docs.
    implementation(libs.profileinstaller)
    // Phase 3.12 (T084): the Glance home screen widget (event-driven,
    // coalesced updates, no periodic job).
    implementation(libs.glance.appwidget)
    // Phase 3.13 (T092): the opt-in biometric app lock.
    implementation(libs.biometric)
    // Phase 2.8 (T075): WorkManager background chunks (`work-runtime`
    // only — the `-ktx` artifact is empty since 2.9.0; T012 check).
    implementation(libs.work.runtime)
    // OkHttp on :app's own classpath (T105): AppModule.provideDns
    // returns okhttp3.Dns, and `implementation` deps are not transitive
    // for compilation — without this, KSP cannot resolve the type.
    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)
    // Room runtime on :app's own classpath (Phase 6.3, T030):
    // AppModule.provideDuplicateCheck takes NeoDMDatabase, whose
    // supertype is RoomDatabase, and core-data declares room-runtime
    // as implementation — not inherited. Same T105 pattern as OkHttp
    // above (the :core-engine precedent at core-engine/build.gradle.kts:20).
    implementation(libs.room.runtime)
    ksp(libs.hilt.compiler)

    testImplementation(libs.archunit.junit4)
    testImplementation(libs.junit)
    // Phase 3.3 (T028/T031): Robolectric for the JVM notification tests
    // (ShadowNotificationManager) — lane A T002 pinned it for
    // feature-downloads; :app's notification tests need the same dep.
    testImplementation(libs.robolectric)
    testImplementation(libs.coroutines.test)
    // Room runtime + androidx.test:core (ApplicationProvider) for
    // tests that build a real database (ArchitectureTest).
    testImplementation(libs.room.runtime)
    testImplementation(libs.test.core)
    // compose-ui-test-junit4 for createComposeRule in unit tests
    // (ThemeTest) — androidTest has its own copy below. No
    // ui-test-manifest dependency: Robolectric 4.18 + AGP 9.5.3 load no
    // usable manifest for unit tests here, so the manifest artifact's
    // ComponentActivity never reaches the PackageManager; the tests
    // register it directly instead (ComponentActivityRule, gate fix
    // 2026-11-28 round 5).
    testImplementation(libs.compose.ui.test.junit4)
    // The Compose BOM platform is added to `implementation` by the
    // neodm.compose plugin, but that constraint does not reach the
    // androidTest configuration — without it here, ui-test-junit4
    // resolves with an empty version and `lintDebug` fails at
    // configuration time (`Could not find ...:ui-test-junit4:.`).
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)

    // All modules are wired here so a typo in a module name or a missing
    // dependency fails the build instead of failing silently at runtime.
    implementation(project(":core-runtime"))
    implementation(project(":core-data"))
    implementation(project(":core-network"))
    implementation(project(":core-engine"))
    implementation(project(":feature-downloads"))
    implementation(project(":feature-browser"))
    implementation(project(":fulguris-core"))
    implementation(project(":feature-extractor"))
    // Lane F (VS Engine wiring, 2026-12-09): the browser feeds page
    // requests to the standalone video-sniffer module and opens its
    // detected videos through the normal download flow.
    implementation(project(":vs-engine"))
    implementation(project(":feature-torrent"))
    implementation(project(":automation"))
    // Phase 6.3 (T030, Lane 6): AppModule.provideDuplicateCheck takes
    // a NeoDMDatabase — Room's supertype must be on :app's classpath.
    // :core-data declares room-runtime as `implementation`, so it is
    // not visible transitively; declare it here (same artifact; the
    // testImplementation below stays as-is).
    implementation(libs.room.runtime)
    // Phase 7.5 (T065): ZXing core for the pairing QR code.
    implementation(libs.zxing.core)
    // Spec 013 (proper browser): CameraX + ML Kit Barcode Scanning for
    // the real in-app QR scanner (omnibox scan button). On-device only,
    // no network. CameraX 1.7.0, ML Kit 17.3.0 (both verified 2026-11-30).
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.mlkit.barcode.scanning)
    // Spec 013 (proper browser): DataStore Preferences for the shortcut
    // store (custom browser shortcuts, persisted). Same artifact
    // core-data uses; declared here so :app compiles against it
    // directly (implementation deps are not transitive).
    implementation(libs.datastore.preferences)
    // Spec 013 (Bug 4): Android 12 SplashScreen API for the splash
    // screen (installed in MainActivity before setContent).
    implementation(libs.core.splashscreen)
    // Spec 015 (native WebView engine): androidx.webkit for the
    // multi-profile incognito (ProfileStore) and page darkening
    // (WebSettingsCompat) — the host (NeoBrowserHost / NeoBrowserPage)
    // creates and binds the WebView directly, so :app needs the dep on
    // its own classpath. GeckoView is gone.
    implementation(libs.webkit)
    // Spec 015: androidx.core:core-ktx for ShortcutManagerCompat
    // ("Add to Home screen" — pinned shortcuts).
    implementation(libs.core.ktx)
    // Spec 015: kotlinx-coroutines-android — the host (NeoBrowserHost)
    // launches the BrowserPrefsStore reads/writes on its own scope.
    implementation(libs.coroutines.android)
}
