package com.dreamsofts.neodm.execution

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.8 (T076, US-8.3, FR-807/FR-808, SC-8.3): grep-backed test —
 * the two forbidden requests appear nowhere in the build's source
 * trees (`app/src`, `core-engine/src`, `core-runtime/src`, same trees
 * as quickstart §3). The forbidden names are built by concatenation
 * so this file itself contains no literal match.
 *
 * - The exact-alarm permission for alarm/clock apps only is never
 *   requested; 2.8 uses the user-granted scheduled-exact-alarm path.
 * - The battery-optimization exemption is never requested directly;
 *   the user is guided to the system settings screen instead
 *   ([ExactAlarmGuide]).
 *
 * Written now; executed in the combined Phase 2 gate.
 */
class ForbiddenPermissionsTest {

    // Built by concatenation so this file holds no literal match.
    private val forbiddenNames = listOf(
        "USE_" + "EXACT_ALARM",
        "REQUEST_IGNORE_BATTERY_" + "OPTIMIZATIONS",
    )

    @Test
    fun `forbidden permission requests appear nowhere in the source trees`() {
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root (settings.gradle.kts) not found above user.dir")
        val trees = listOf("app/src", "core-engine/src", "core-runtime/src")
            .map { File(projectRoot, it) }
        val offending = mutableListOf<String>()
        for (tree in trees) {
            require(tree.isDirectory) { "Missing source tree: $tree" }
            tree.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "kts" || it.extension == "xml") }
                .forEach { file ->
                    val text = file.readText()
                    for (name in forbiddenNames) {
                        if (name in text) offending.add("${file.relativeTo(projectRoot)} contains '$name'")
                    }
                }
        }
        assertTrue(
            "Forbidden requests found:\n" + offending.joinToString("\n"),
            offending.isEmpty(),
        )
    }
}
