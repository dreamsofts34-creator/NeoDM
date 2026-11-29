plugins {
    id("neodm.android.library")
    id("neodm.compose")
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    // Phase 3.14 (T106): BackupRestore is kotlinx.serialization JSON.
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.dreamsofts.neodm.downloads"
}

dependencies {
    implementation(project(":core-engine"))
    implementation(project(":core-data"))
    implementation(project(":core-runtime"))
    // Phase 3.1 (T016): the add sheet sanitizes the renamed file with
    // the same rule the engine uses (FileNameSanitizer).
    implementation(project(":core-network"))
    // Phase 3 (T010): the UI's single write path — no UI file may
    // import the engine or Room write paths directly (contracts §8.2).
    implementation(project(":automation"))
    implementation(libs.hilt.android)
    // Phase 3 (T010): the ListPreferences DataStore.
    implementation(libs.datastore.preferences)
    // Phase 3 (T010): hiltViewModel() / viewModel() in the NavHost.
    implementation(libs.lifecycle.viewmodel.compose)
    // Phase 3.3.3 (T032): rememberLauncherForActivityResult for the
    // in-context POST_NOTIFICATIONS request in the list screen.
    implementation(libs.activity.compose)
    // Phase 3 (T004): DownloadsNav uses NavController / NavGraphBuilder.
    implementation(libs.navigation.compose)
    // Material icons (Icons.Filled.*) used by the list / categories
    // screens — BOM-managed; the core artifact carries the vectors.
    implementation(libs.compose.material.icons.core)
    // SQLite framework (SupportSQLiteQuery) for the History FTS search.
    implementation(libs.sqlite.main)
    // Phase 3.11 (T076/T078): AES-ZIP (zip4j) + 7z (Commons Compress)
    // extraction, Media3 preview. All Apache-2.0, pinned in the catalog.
    implementation(libs.zip4j)
    implementation(libs.commons.compress)
    implementation(libs.media3.exoplayer)
    // Phase 3.14 (T106): BackupRestore JSON.
    implementation(libs.kotlinx.serialization.json)
    // Phase 3.13 (T090): WindowSizeClass adaptive layouts.
    // Lane-4B fix 2026-11-28 ~01:15 PKT: `libs.material3.window.size.class`
    // is invalid Kotlin (`.class` cannot follow a dot) and broke parsing
    // of this whole dependencies block — all 10 script errors in the
    // 01:11 PKT build cascaded from this one line. The catalog alias was
    // renamed to `material3-window-size` (see libs.versions.toml comment).
    implementation(libs.material3.window.size)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Phase 3 (T002): Robolectric 4.18.1 for JVM screen tests (no
    // emulator in the sandbox); compose-ui-test-junit4 for
    // createComposeRule on the JVM. No ui-test-manifest dependency:
    // Robolectric loads no usable manifest for unit tests here, so the
    // artifact's ComponentActivity never reaches the PackageManager;
    // the tests register it directly instead (ComponentActivityRule,
    // gate fix 2026-11-28 round 5).
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    // Room runtime for tests that build a real in-memory database
    // (BulkActionsTest, DiagnosticsTest, DownloadsListTest).
    testImplementation(libs.room.runtime)
    // OkHttp for PowerProfilesTest (it builds a real client).
    testImplementation(platform(libs.okhttp.bom))
    testImplementation(libs.okhttp)
}
