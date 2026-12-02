package com.dreamsofts.neodm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.automation.DefaultDownloadCommands
import com.dreamsofts.neodm.data.DataModule
import com.dreamsofts.neodm.data.NeoDMDatabase
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * ArchUnit tests enforcing the layered module graph (spec FR-010,
 * architecture.md §Module Layout, Constitution P2).
 *
 * - `:app` may depend on everything; it contains no business logic.
 * - `feature-*` may depend on `core-*` only — never on another `feature-*`.
 * - `:automation` is not a feature: it is the shared command layer
 *   (Phase 3, contracts §8.2) — the single write path for UI. Features
 *   depend on it (downloads → automation is the mandated direction),
 *   it depends on `core-*` only, and the engine never depends on it
 *   (FR-046, `engineNeverDependsOn...Automation` below).
 * - `core-*` may not depend on any `feature-*`, on `:automation`, or on `:app`.
 * - `core-*` may not depend on each other except as the module table
 *   allows (`core-engine` on `core-data`/`core-network`/`core-runtime`).
 * - The engine never imports UI, never calls the browser/extractor, and
 *   never depends on torrent/MCP/automation (FR-015, FR-046).
 *
 * Phase 1 scope exclusions (FR-044–FR-046) are asserted by absence
 * ([noForbiddenPhase1Code]): no multi-connection/parallel-worker code,
 * no NIA adaptive-intelligence code (no BBR pacing, no per-host
 * predictive profiles, no content-aware priority, no thermal/battery
 * shaping), and no engine dependency on browser/extractor/torrent/MCP/
 * automation packages.
 *
 * The scan imports every production class under `com.dreamsofts.neodm`
 * (all modules are on :app's test classpath) and excludes test classes.
 * A violation fails the build — fix the dependency, never weaken a rule.
 *
 * The Phase 3.8 legs (T062) run under Robolectric: the unknown-id leg
 * needs a real Room repository (in-memory) behind `DefaultDownloadCommands`.
 */
@RunWith(RobolectricTestRunner::class)
class ArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.dreamsofts.neodm")

    private val featurePackages = arrayOf(
        "..downloads..",
        "..browser..",
        "..extractor..",
        "..torrent..",
        // NOTE (Phase 3, T010/Q10): `..automation..` is deliberately NOT
        // here. It is the shared command layer (contracts §8.2), not a
        // feature — features depend on it as their single write path
        // (downloads → automation), and the reverse is forbidden by
        // `automationMayNotDependOnFeatures` below. The engine →
        // automation ban stays in its own rule (FR-046).
    )

    @Test
    fun featuresMayNotDependOnOtherFeatures() {
        for (feature in featurePackages) {
            val others = featurePackages.filter { it != feature }.toTypedArray()
            noClasses()
                .that().resideInAPackage(feature)
                .should().dependOnClassesThat().resideInAnyPackage(*others)
                .because("feature modules must not depend on each other")
                .check(classes)
        }
    }

    /**
     * Phase 3 (T010/Q10): the command layer's direction is one-way.
     * Features depend on `:automation` (their single write path,
     * contracts §8.2); `:automation` itself depends on `core-*` only —
     * never on a feature module or `:app`.
     */
    @Test
    fun automationMayNotDependOnFeatures() {
        noClasses()
            .that().resideInAPackage("..automation..")
            .should().dependOnClassesThat().resideInAnyPackage(
                *featurePackages,
                "com.dreamsofts.neodm",
            )
            .because("the command layer depends on core only, never on features or :app")
            .check(classes)
    }

    @Test
    fun coreMayNotDependOnFeaturesOrApp() {
        // `..automation..` is not in featurePackages (see above), but
        // core → automation stays forbidden here (FR-046).
        val forbidden = featurePackages + "..automation.." + "com.dreamsofts.neodm"
        for (core in arrayOf("..runtime..", "..data..", "..network..", "..engine..")) {
            noClasses()
                .that().resideInAPackage(core)
                .should().dependOnClassesThat().resideInAnyPackage(*forbidden)
                .because("core modules must not depend on feature modules, automation, or :app")
                .check(classes)
        }
    }

    @Test
    fun coreDataMayNotDependOnNetworkOrEngine() {
        noClasses()
            .that().resideInAPackage("..data..")
            .should().dependOnClassesThat().resideInAnyPackage("..network..", "..engine..")
            .because("core-data must not depend on core-network or core-engine")
            .check(classes)
    }

    @Test
    fun coreNetworkMayNotDependOnDataOrEngine() {
        noClasses()
            .that().resideInAPackage("..network..")
            .should().dependOnClassesThat().resideInAnyPackage("..data..", "..engine..")
            .because("core-network must not depend on core-data or core-engine")
            .check(classes)
    }

    @Test
    fun coreRuntimeMayNotDependOnOtherCoreModules() {
        noClasses()
            .that().resideInAPackage("..runtime..")
            .should().dependOnClassesThat().resideInAnyPackage("..data..", "..network..", "..engine..")
            .because("core-runtime must not depend on other core modules")
            .check(classes)
    }

    @Test
    fun engineNeverImportsUi() {
        noClasses()
            .that().resideInAPackage("..engine..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "androidx.compose..",
                "com.dreamsofts.neodm.ui..",
                "android.view..",
                "android.widget..",
            )
            .because("the engine never imports UI (FR-015)")
            .check(classes)
    }

    @Test
    fun engineNeverDependsOnBrowserExtractorTorrentMcpOrAutomation() {
        noClasses()
            .that().resideInAPackage("..engine..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "..browser..",
                "..extractor..",
                "..torrent..",
                "..mcp..",
                "..automation..",
            )
            .because("the engine must not call the browser/extractor/torrent/MCP/automation (FR-046)")
            .check(classes)
    }

    @Test
    fun coreNetworkNeverWritesTheDatabase() {
        noClasses()
            .that().resideInAPackage("..network..")
            .should().dependOnClassesThat().resideInAnyPackage("..data..")
            .because("core-network never writes the DB (FR-014: Room is the single source of truth)")
            .check(classes)
    }

    // Gate fix 2026-11-28: `java.net.URI` is pure string parsing
    // (constructor / getHost / getScheme do no I/O) — it is NOT
    // networking, and `DownloadValidation.isValidUrl` uses only that.
    // The rule therefore bans okhttp3 + java.net *except* java.net.URI;
    // moving the validator out of core-data would put a data-layer
    // contract in the wrong module.
    @Test
    fun coreDataNeverDoesNetwork() {
        val networkExceptUri =
            object : DescribedPredicate<JavaClass>("okhttp3 or java.net except java.net.URI") {
                override fun test(input: JavaClass): Boolean {
                    val name = input.name
                    return (name.startsWith("okhttp3.") || name.startsWith("java.net.")) &&
                        !name.startsWith("java.net.URI")
                }
            }
        noClasses()
            .that().resideInAPackage("..data..")
            .should().dependOnClassesThat(networkExceptUri)
            .because("core-data never does network")
            .check(classes)
    }

    /**
     * Scope exclusions FR-044/FR-045/FR-046, asserted by absence: no
     * class in `:core-engine` may carry a name from a later phase's
     * vocabulary — work-stealing (Phase 2.2), NIA adaptive
     * intelligence (BBR pacing, per-host predictive profiles,
     * content-aware priority, thermal/battery shaping), or any
     * browser/extractor/torrent/MCP/automation concept.
     *
     * Phase 2.1 legitimizes multi-connection/parallel-worker
     * vocabulary (FR-010): "MultiConnection" and "ParallelWorker"
     * were removed from the forbidden list in T058 and are no
     * longer asserted here.
     */
    @Test
    fun noForbiddenPhase1Code() {
        val forbiddenNameParts = listOf(
            "WorkStealing",
            "Bbr",
            "Nia",
            "Predictive",
            "ContentAware",
            "Thermal",
            "BatteryShaping",
            "Mcp",
            "Torrent",
            "Browser",
            "Extractor",
            "Automation",
        )
        val engineClasses = classes.filter { it.packageName.contains(".engine.") }
        for (clazz in engineClasses) {
            for (part in forbiddenNameParts) {
                org.junit.Assert.assertFalse(
                    "Forbidden Phase 1 code: ${clazz.name} contains '$part' (FR-044/FR-045/FR-046)",
                    clazz.simpleName.contains(part),
                )
            }
        }
    }

    // ---- Phase 3.8 (T062, SC-3.8.3) ----
    //
    // Grep-backed legs (same pattern as ForbiddenPermissionsTest):
    // the forbidden names are built by concatenation so this file
    // itself contains no literal match, and only `src/main` trees are
    // scanned, never the test tree.
    //
    // The third SC-3.8.3 leg — an unknown id no-ops through
    // `DownloadCommands` — landed with T006 as
    // `automation/.../DownloadCommandsTest.kt` ("remove on an unknown
    // id is a no-op"); it is a behavioural test, not a grep leg, so it
    // lives there rather than here.

    private fun projectRoot(): java.io.File {
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        return generateSequence(java.io.File(userDir)) { it.parentFile }
            .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root (settings.gradle.kts) not found above user.dir")
    }

    /**
     * No UI file imports the engine or a Room write path directly
     * (contracts §8.2). The write paths are the engine classes and the
     * Room write surfaces (DAOs, repository, database). Reading DTOs
     * (`DownloadEntity`, `EnqueueRequest`) and writing settings
     * (`EngineSettings`) from UI is allowed and not matched here.
     */
    @Test
    fun uiFilesNeverImportEngineOrRoomWritePaths() {
        // Built by concatenation so this file holds no literal match.
        val forbiddenImports = listOf(
            "import com.dreamsofts.neodm.engine.Download" + "Engine",
            "import com.dreamsofts.neodm.engine.Engine" + "Impl",
            "import com.dreamsofts.neodm.data.Download" + "Dao",
            "import com.dreamsofts.neodm.data.Segment" + "Dao",
            "import com.dreamsofts.neodm.data.HealLog" + "Dao",
            "import com.dreamsofts.neodm.data.Queue" + "Dao",
            "import com.dreamsofts.neodm.data.Category" + "Dao",
            "import com.dreamsofts.neodm.data.QueueCap" + "Dao",
            "import com.dreamsofts.neodm.data.Download" + "Repository",
            "import com.dreamsofts.neodm.data.RoomDownload" + "Repository",
            "import com.dreamsofts.neodm.data.NeoDM" + "Database",
        )
        val root = projectRoot()
        val uiTrees = listOf(
            "app/src/main/java/com/dreamsofts/neodm/ui",
            "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui",
        ).map { java.io.File(root, it) }
        val offending = mutableListOf<String>()
        for (tree in uiTrees) {
            if (!tree.isDirectory) continue // lane A/B screens land later
            tree.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val text = file.readText()
                    for (name in forbiddenImports) {
                        if (name in text) {
                            offending.add("${file.relativeTo(root)} imports '$name'")
                        }
                    }
                }
        }
        org.junit.Assert.assertTrue(
            "UI files importing engine/Room write paths (use DownloadCommands):\n" +
                offending.joinToString("\n"),
            offending.isEmpty(),
        )
    }

    /**
     * No settings access exists in `:automation` (contracts §8.3):
     * no command reads or writes a setting. The command layer takes
     * its inputs as arguments, never from `EngineSettings`.
     */
    @Test
    fun automationHasNoSettingsAccess() {
        // Built by concatenation so this file holds no literal match.
        val forbidden = listOf(
            "Engine" + "Settings",
            "Data" + "Store",
            "preferencesData" + "StoreFile",
        )
        val root = projectRoot()
        val tree = java.io.File(root, "automation/src/main")
        val offending = mutableListOf<String>()
        if (tree.isDirectory) {
            tree.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val text = file.readText()
                    for (name in forbidden) {
                        if (name in text) {
                            offending.add("${file.relativeTo(root)} contains '$name'")
                        }
                    }
                }
        }
        org.junit.Assert.assertTrue(
            "Settings access in :automation (commands take arguments, never settings):\n" +
                offending.joinToString("\n"),
            offending.isEmpty(),
        )
    }

    /**
     * Unknown id no-ops (SC-3.8.3, T062): every command on an id with
     * no row returns normally and changes nothing. `remove` never
     * reaches the engine (the repository returns null first); `pause`
     * / `resume` delegate to the engine, whose own `repository.get(id)
     * ?: return` is the no-op (EngineImpl.pause/resume/cancel).
     */
    @Test
    fun unknownIdNoOps() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, NeoDMDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repository = DataModule.provideRepository(db)
            val engineCalls = mutableListOf<String>()
            val engine = object : DownloadEngine {
                override suspend fun enqueue(request: EnqueueRequest): Long = error("not used")
                override suspend fun probe(
                    url: String,
                    proxyOverride: ProxyOverride?,
                    ftpCredentialRef: CredentialRef?,
                ): ProbeResult = error("not used")
                override suspend fun pause(id: Long) { engineCalls += "pause:$id" }
                override suspend fun resume(id: Long) { engineCalls += "resume:$id" }
                override suspend fun cancel(id: Long) { engineCalls += "cancel:$id" }
                override suspend fun forceStart(id: Long) { engineCalls += "forceStart:$id" }
                override suspend fun removeLeftoverParts(): Int = 0
                override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) = Unit
                override suspend fun resumeIfSpaceAvailable() = Unit
                override suspend fun restartModule() = Unit
                override suspend fun awaitReady() = Unit
                override fun observe(id: Long): Flow<DownloadEvent> = emptyFlow()
                override fun observeAll(): Flow<List<DownloadSummary>> = emptyFlow()
            }
            val commands = DefaultDownloadCommands(engine, repository)
            commands.pause(999L)
            commands.resume(999L)
            commands.remove(999L)
            commands.remove(999L, deleteFiles = true)
            // pause/resume delegated (the engine no-ops on the missing
            // row); remove never reached the engine at all.
            org.junit.Assert.assertEquals(listOf("pause:999", "resume:999"), engineCalls)
            org.junit.Assert.assertNull(repository.get(999L))
        } finally {
            db.close()
        }
    }
}
