package com.dreamsofts.neodm.downloads

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Help-screen tests (Phase 3.9, SC-3.9.2, T067).
 *
 * Plain-JVM tests: the OEM guide covers every known manufacturer and
 * falls back to the generic path for unknown ones; the battery row
 * opens the system settings list (never a direct exemption request);
 * and the forbidden request appears nowhere in the new surfaces.
 */
class HelpScreenTest {

    @Test
    fun `help lists OEM steps for every known manufacturer`() {
        for (oem in listOf("samsung", "xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "realme", "oneplus", "vivo", "iqoo")) {
            val steps = OemBatteryGuide.stepsFor(oem)
            assertTrue("steps for $oem must not be empty", steps.isNotEmpty())
            assertTrue("steps must mention NeoDM", steps.any { it.contains("NeoDM") })
        }
        // Unknown manufacturer: the generic Android path, still useful.
        val generic = OemBatteryGuide.stepsFor("unknown")
        assertTrue(generic.isNotEmpty())
        assertTrue(generic.any { it.contains("battery optimization") })
        // Case-insensitive.
        assertEquals(
            OemBatteryGuide.stepsFor("samsung"),
            OemBatteryGuide.stepsFor("Samsung"),
        )
    }

    @Test
    fun `the battery row opens the system settings list, never a direct request`() {
        // The screen takes the open action as a callback and never
        // builds an intent itself: grep the screen file for any
        // Intent construction or permission request.
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root not found above user.dir")
        val screen = File(
            projectRoot,
            "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/HelpScreen.kt",
        )
        val text = screen.readText()
        assertTrue("HelpScreen must not build intents itself", "Intent(" !in text)
        assertTrue("HelpScreen must not request permissions", "requestPermission" !in text)
        // The caller's intent is `ExactAlarmGuide.batterySettingsIntent()`,
        // whose action is the system list (asserted in :app's
        // ExactAlarmHostTest, which owns that object): the user picks
        // the app there; the exemption is never requested directly.
        assertEquals(
            "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS",
            android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
        )
    }

    @Test
    fun `no direct battery-exemption request exists in the new surfaces`() {
        // Built by concatenation so this file holds no literal match.
        val forbidden = "REQUEST_IGNORE_BATTERY_" + "OPTIMIZATIONS"
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root not found above user.dir")
        val trees = listOf(
            "feature-downloads/src/main",
            "app/src/main/java/com/dreamsofts/neodm/downloads",
            "app/src/main/java/com/dreamsofts/neodm/onboarding",
        ).map { File(projectRoot, it) }
        val offending = mutableListOf<String>()
        for (tree in trees) {
            if (!tree.isDirectory) continue
            tree.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
                .forEach { file ->
                    if (forbidden in file.readText()) {
                        offending.add(file.relativeTo(projectRoot).path)
                    }
                }
        }
        assertTrue(
            "Direct battery-exemption requests found: $offending",
            offending.isEmpty(),
        )
    }
}
