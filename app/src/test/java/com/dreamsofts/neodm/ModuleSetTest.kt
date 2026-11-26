package com.dreamsofts.neodm

import java.io.File
import java.util.Collections
import java.util.jar.JarFile
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * FR-017: the module set is exactly the ten modules from FR-002 (nine
 * besides `:app`) — no extras, none missing. Any new module not in the
 * plan fails this test until the spec is updated (and this test with it).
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
        "core-engine" to "com.dreamsofts.neodm.engine.Engine",
        "feature-downloads" to "com.dreamsofts.neodm.downloads.DownloadsFeature",
        "feature-browser" to "com.dreamsofts.neodm.browser.BrowserFeature",
        "feature-extractor" to "com.dreamsofts.neodm.extractor.ExtractorFeature",
        "automation" to "com.dreamsofts.neodm.automation.AutomationModule",
    )

    private val expectedPackages = setOf(
        "com.dreamsofts.neodm",
        "com.dreamsofts.neodm.runtime",
        "com.dreamsofts.neodm.data",
        "com.dreamsofts.neodm.network",
        "com.dreamsofts.neodm.engine",
        "com.dreamsofts.neodm.downloads",
        "com.dreamsofts.neodm.browser",
        "com.dreamsofts.neodm.extractor",
        "com.dreamsofts.neodm.torrent",
        "com.dreamsofts.neodm.automation",
        "com.dreamsofts.neodm.ui.theme",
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
