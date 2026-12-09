package com.dreamsofts.neodm

import java.io.File
import java.util.Collections
import java.util.jar.JarFile
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FR-017: the module set is exactly the ten modules besides `:app`
 * (nine with placeholders below, plus `:feature-torrent`) — no
 * extras, none missing. Any new module not in the plan fails this
 * test until the spec is updated (and this test with it).
 *
 * Two checks:
 * 1. Every module with a placeholder object is loadable from :app's test
 *    classpath (none missing).
 * 2. A scan of the test runtime classpath for packages under
 *    `com.dreamsofts.neodm` finds exactly the expected package set
 *    (no extras — a new module with its own package shows up here).
 *
 * :feature-torrent has no hand-written production class, so it is not in
 * the placeholder map — but its generated `R` class (namespace
 * `com.dreamsofts.neodm.torrent`) IS on the classpath, so the package
 * scan covers it. Its presence is additionally guaranteed by :app's
 * `implementation(project(":feature-torrent"))` dependency.
 */
class ModuleSetTest {

    private val placeholderClasses = mapOf(
        "core-runtime" to "com.dreamsofts.neodm.runtime.RuntimeModule",
        "core-data" to "com.dreamsofts.neodm.data.DataModule",
        "core-network" to "com.dreamsofts.neodm.network.NetworkModule",
        // Phase 1 replaced the Engine placeholder object with the Hilt
        // wiring in di/EngineModule (T034).
        "core-engine" to "com.dreamsofts.neodm.engine.di.EngineModule",
        "feature-downloads" to "com.dreamsofts.neodm.downloads.DownloadsFeature",
        "feature-browser" to "com.dreamsofts.neodm.browser.BrowserFeature",
        "feature-extractor" to "com.dreamsofts.neodm.extractor.ExtractorFeature",
        "automation" to "com.dreamsofts.neodm.automation.AutomationModule",
        // Lane F (2026-12-09): the standalone :vs-engine module
        // (detection + resolution only) — a real module, not a
        // stray; the set is bumped with it.
        "vs-engine" to "com.dreamsofts.neodm.vsengine.VsRegistry",
    )

    private val expectedPackages = setOf(
        "com.dreamsofts.neodm",
        "com.dreamsofts.neodm.runtime",
        "com.dreamsofts.neodm.data",
        "com.dreamsofts.neodm.network",
        "com.dreamsofts.neodm.engine",
        "com.dreamsofts.neodm.engine.di",
        "com.dreamsofts.neodm.downloads",
        "com.dreamsofts.neodm.downloads.navigation",
        "com.dreamsofts.neodm.downloads.ui",
        "com.dreamsofts.neodm.downloads.di",
        "com.dreamsofts.neodm.browser",
        // Spec 025 Batch C: the filter engine lives in :feature-browser
        // (AdBlock facade + compiler + Room lists) — a real package,
        // not a stray; the set is bumped with it.
        "com.dreamsofts.neodm.browser.adblock",
        "com.dreamsofts.neodm.extractor",
        "com.dreamsofts.neodm.extractor.sites",
        "com.dreamsofts.neodm.torrent",
        "com.dreamsofts.neodm.automation",
        // Lane F (2026-12-09): the standalone :vs-engine module
        // (detection + resolution only) — a real package, not a
        // stray; the set is bumped with it.
        "com.dreamsofts.neodm.vsengine",
        // Spec 025 strip: `com.dreamsofts.neodm.ui.settings` is gone —
        // its last two screens (MuseConnectScreen, AuditLogScreen)
        // were removed and the package is now empty.
        "com.dreamsofts.neodm.ui.theme",
        // Spec 008 chunks 2 and 8: :app hosts + presence provider.
        "com.dreamsofts.neodm.execution",
        "com.dreamsofts.neodm.presence",
        // Phase 3: :app notifications + onboarding (lane C).
        "com.dreamsofts.neodm.notifications",
        "com.dreamsofts.neodm.onboarding",
        // Phase 3 (lane C): privacy screen (3.8), quick-access + QS
        // tile (3.10), theme settings, Glance widget, tile service.
        "com.dreamsofts.neodm.privacy",
        "com.dreamsofts.neodm.quickaccess",
        "com.dreamsofts.neodm.theme",
        "com.dreamsofts.neodm.widget",
        "com.dreamsofts.neodm.tile",
        // NOTE: `com.dreamsofts.neodm.benchmark` is deliberately NOT
        // here — the :macrobenchmark module is a separate test module,
        // never on :app's runtime classpath.
        // Phase 1 debug screens + foreground service (T035/T036/T054).
        "com.dreamsofts.neodm.debug",
        "com.dreamsofts.neodm.service",
        // UI v2 (2026-11-30): the NeoDM shell's host layer
        // (NeoBrowserHost, BrowserPrefsStore, the stores) — a real
        // package, not a stray; the set is bumped with it.
        "com.dreamsofts.neodm.neo",
        // Spec 017 (§2): the debug-log infrastructure (NeoLog ring
        // buffer + rotating file + export) — a real package, not a
        // stray; the set is bumped with it.
        "com.dreamsofts.neodm.logging",
        // Spec 019 (Fulguris fork): the :fulguris-core module's
        // packages — a real module, not a stray; the set is bumped
        // with it.
        "com.dreamsofts.neodm.fulguris",
        "com.dreamsofts.neodm.fulguris.adblock",
        "com.dreamsofts.neodm.fulguris.browser",
        "com.dreamsofts.neodm.fulguris.browser.sessions",
        "com.dreamsofts.neodm.fulguris.constant",
        // Spec 025 Batch D: the 7-script document-start engine — a
        // real package, not a stray; the set is bumped with it.
        "com.dreamsofts.neodm.fulguris.documentstart",
        "com.dreamsofts.neodm.fulguris.download",
        "com.dreamsofts.neodm.fulguris.extensions",
        "com.dreamsofts.neodm.fulguris.favicon",
        "com.dreamsofts.neodm.fulguris.js",
        // Spec 025 Batch B: the 18-step request pipeline — a real
        // package, not a stray; the set is bumped with it.
        "com.dreamsofts.neodm.fulguris.pipeline",
        "com.dreamsofts.neodm.fulguris.ssl",
        // Spec 025 Batch E: the ServiceWorker download bridge — a
        // real package, not a stray; the set is bumped with it.
        "com.dreamsofts.neodm.fulguris.sw",
        "com.dreamsofts.neodm.fulguris.utils",
        "com.dreamsofts.neodm.fulguris.view",
        "com.dreamsofts.neodm.fulguris.view.webrtc",
    )

    @Test
    fun allPlannedModulesArePresent() {
        for ((module, className) in placeholderClasses) {
            try {
                Class.forName(className)
            } catch (e: ClassNotFoundException) {
                throw AssertionError("Module :$module is missing from :app's classpath ($className not found)", e)
            }
        }
    }

    @Test
    fun noExtraPackagesUnderNeodm() {
        val found = findPackagesUnder("com/dreamsofts/neodm")
        assertEquals(expectedPackages, found)
    }

    private fun findPackagesUnder(packagePath: String): Set<String> {
        val packages = mutableSetOf<String>()
        val classPath = System.getProperty("java.class.path", "")
        for (entry in classPath.split(File.pathSeparator)) {
            val file = File(entry)
            when {
                file.isDirectory -> scanDirectory(File(file, packagePath), packagePath, packages)
                file.isFile && file.name.endsWith(".jar") -> scanJar(file, packagePath, packages)
            }
        }
        return packages
    }

    private fun scanDirectory(dir: File, packagePath: String, out: MutableSet<String>) {
        if (!dir.isDirectory) return
        val hasClass = dir.listFiles { f -> f.isFile && f.name.endsWith(".class") }?.isNotEmpty() == true
        if (hasClass) out += packagePath.replace('/', '.')
        dir.listFiles { f -> f.isDirectory }?.forEach { sub ->
            scanDirectory(sub, "$packagePath/${sub.name}", out)
        }
    }

    private fun scanJar(jar: File, packagePath: String, out: MutableSet<String>) {
        JarFile(jar).use { jf ->
            Collections.list(jf.entries())
                .filter { e -> !e.isDirectory && e.name.startsWith("$packagePath/") && e.name.endsWith(".class") }
                .map { e -> e.name.substringBeforeLast('/').replace('/', '.') }
                .forEach { out += it }
        }
    }
}
