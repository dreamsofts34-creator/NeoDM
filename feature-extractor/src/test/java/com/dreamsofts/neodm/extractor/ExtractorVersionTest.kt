package com.dreamsofts.neodm.extractor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Extractor version tracking (Phase 5.7, FR-548, T144): the extractor
 * version is tracked separately from the app version, in the version
 * file `feature-extractor/extractor-version.properties` — one
 * top-level version plus one version per site extractor.
 *
 * The file is the single source of truth (no runtime loader was
 * added — FR-548 asks for tracking, not for a runtime display). This
 * test pins the file's existence and shape from the source tree (the
 * proven `user.dir` walk-up pattern from `ForbiddenPermissionsTest`).
 */
class ExtractorVersionTest {

    private val semver = Regex("""^\d+\.\d+\.\d+$""")

    private fun versionProperties(): Map<String, String> {
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException(
                "Project root (settings.gradle.kts) not found above user.dir",
            )
        val file = File(projectRoot, "feature-extractor/extractor-version.properties")
        require(file.isFile) { "Missing version file: $file" }
        return file.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=').trim()
                require(key.isNotEmpty() && value.isNotEmpty()) { "Bad line: $line" }
                key to value
            }
    }

    @Test
    fun `extractor version file exists and is semver`() {
        val props = versionProperties()
        val version = requireNotNull(props["version"]) { "No top-level version" }
        assertTrue("version must be semver, got '$version'", semver.matches(version))
    }

    @Test
    fun `every shipped site extractor has its own semver version`() {
        val props = versionProperties()
        for (site in listOf("archiveOrg", "wikimediaCommons", "framatube")) {
            val siteVersion = requireNotNull(props[site]) { "No version for $site" }
            assertTrue(
                "$site version must be semver, got '$siteVersion'",
                semver.matches(siteVersion),
            )
        }
        assertEquals("exactly the shipped sites are tracked", 4, props.size)
    }
}
