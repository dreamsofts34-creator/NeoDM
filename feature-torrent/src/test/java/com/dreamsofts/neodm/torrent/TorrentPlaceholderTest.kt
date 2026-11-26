package com.dreamsofts.neodm.torrent

import java.io.File
import java.net.URL
import java.util.Collections
import java.util.jar.JarFile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves :feature-torrent ships empty (Phase 0.3 placeholder; the real
 * torrent engine arrives in Phase 9).
 *
 * Approach: scan the test runtime classpath for the
 * `com/dreamsofts/neodm/torrent` package — every location that provides it
 * (the module's main-classes directory and the test-classes directory) —
 * and assert no `.class` file other than this test class itself exists
 * there. Directory locations are listed directly; jar locations are opened
 * and their entries inspected. A scan is used (rather than a BuildConfig
 * check) because the module deliberately declares no BuildConfig and no
 * production source at all.
 */
class TorrentPlaceholderTest {

    @Test
    fun moduleShipsEmpty() {
        val packagePath = "com/dreamsofts/neodm/torrent"
        val classLoader = TorrentPlaceholderTest::class.java.classLoader
            ?: ClassLoader.getSystemClassLoader()
        val productionClasses = Collections.list(classLoader.getResources(packagePath))
            .flatMap { url -> listClasses(url, packagePath) }
            .filter { it != "TorrentPlaceholderTest.class" && !it.startsWith("TorrentPlaceholderTest$") }
        assertTrue(
            "Expected :feature-torrent to ship no production classes, found: $productionClasses",
            productionClasses.isEmpty(),
        )
    }

    private fun listClasses(url: URL, packagePath: String): List<String> {
        return when (url.protocol) {
            "file" -> {
                val dir = File(url.toURI())
                if (!dir.isDirectory) return emptyList()
                dir.listFiles { f -> f.isFile && f.name.endsWith(".class") }
                    .orEmpty().map { it.name }
            }
            "jar" -> {
                // jar:file:/path/to.jar!/com/dreamsofts/neodm/torrent
                val spec = url.file.substringBefore("!")
                val jarFile = JarFile(File(java.net.URI(spec).path))
                jarFile.use {
                    Collections.list(it.entries())
                        .filter { e -> !e.isDirectory && e.name.startsWith("$packagePath/") && e.name.endsWith(".class") }
                        .map { e -> e.name.substringAfterLast("/") }
                }
            }
            else -> emptyList()
        }
    }
}
