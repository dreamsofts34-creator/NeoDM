package com.dreamsofts.neodm.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * Phase 2.13 US-13.4 (T106, FR-1306, contracts §9.6): Baseline Profile
 * generation for the reference profile.
 *
 * Collects the Baseline + Startup Profile by driving the app's startup
 * path and its real add flow once, so the code those paths touch lands
 * in the profile. Phase 3 (T011): re-pointed from the debug Download
 * screen (gone from the release nav in T005) to Downloads tab →
 * "Add download" FAB → "File URL" field; the probe runs and the Start
 * button enables, which exercises the add-sheet code path. No download
 * is started — profile collection covers code paths, not transfers.
 * The collected profile replaces the initial hand-written
 * `app/src/main/baseline-prof.txt` + `startup-prof.txt` (which exist
 * only so the app ships a profile before the first collection run).
 * The rule writes the profile to the test output; the combined-gate
 * run copies it into `app/src/main/`.
 *
 * Run on the reference device in the combined Phase 3+4 gate
 * (`:macrobenchmark:connectedCheck`) — never in this chunk: profile
 * collection needs a connected device.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generate() {
        baselineProfileRule.collect(
            packageName = BenchmarkConfig.PACKAGE_NAME,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            // Drive the real add flow once so its code — the list, the
            // add sheet, the probe card, the engine entry points —
            // lands in the profile too.
            device.findObject(By.desc("Downloads")).click()
            device.findObject(By.desc("Add download")).click()
            device.wait(Until.hasObject(By.text("File URL")), 5_000)
        }
    }
}
