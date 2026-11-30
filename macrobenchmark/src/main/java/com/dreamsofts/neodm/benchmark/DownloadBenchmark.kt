package com.dreamsofts.neodm.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * Phase 2.13 US-13.4 (T105, FR-1306, SC-13.4): download benchmarks
 * for the reference profile — the 1 GB download and 4 parallel files.
 *
 * Phase 3 (T011): re-pointed from the debug Download screen to the
 * real add flow — Downloads tab → "Add download" FAB → "File URL"
 * field → Start. The debug screens left the release nav in T005, so
 * the benchmark must drive what the user drives. Anchors (kept
 * stable by the UI contract, never by debug text):
 * - the FAB's contentDescription is "Add download";
 * - the link field's label is "File URL" (the same string the debug
 *   screen used);
 * - the Start button's text is "Start", enabled only after the probe
 *   succeeds — the benchmark polls `isEnabled`, never taps a disabled
 *   Start (the sheet auto-probes on URL entry, T016);
 * - a finished row reads "Done" (FR-3.2-04, "Done in green").
 *
 * Frame timing is measured while the downloads run — the jank budget
 * (`perf-budgets.md`) is read from these runs.
 *
 * The numbers are open rows until the reference device (≈2 GB RAM,
 * A53-class) runs them. Never run in this chunk: Macrobenchmark needs
 * a connected device and a reachable harness; execution waits for the
 * combined Phase 3+4 gate.
 */
@RunWith(AndroidJUnit4::class)
class DownloadBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun oneGigabyteDownload() = benchmarkRule.measureRepeated(
        packageName = BenchmarkConfig.PACKAGE_NAME,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        startupMode = StartupMode.COLD,
        iterations = 3,
    ) {
        startDownloads(device, count = 1)
        waitForCompleted(device, count = 1)
    }

    @Test
    fun fourParallelDownloads() = benchmarkRule.measureRepeated(
        packageName = BenchmarkConfig.PACKAGE_NAME,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        startupMode = StartupMode.COLD,
        iterations = 3,
    ) {
        startDownloads(device, count = BenchmarkConfig.PARALLEL_FILES)
        waitForCompleted(device, count = BenchmarkConfig.PARALLEL_FILES)
    }

    /**
     * Enqueues [count] downloads of the harness file through the real
     * add sheet: Downloads tab → "Add download" FAB → "File URL"
     * field → Start, once per file. Each Start closes the sheet and
     * returns to the list; the next iteration opens a fresh sheet.
     */
    private fun MacrobenchmarkScope.startDownloads(device: UiDevice, count: Int) {
        pressHome()
        startActivityAndWait()
        // The app opens on the Downloads tab; the tap is a no-op when
        // already there and recovers the tab after a previous run.
        device.findObject(By.desc("Downloads")).click()
        repeat(count) {
            device.findObject(By.desc("Add download")).click()
            val urlField = device.findObject(By.text("File URL"))
            urlField.click()
            urlField.text = BenchmarkConfig.downloadUrl()
            // The sheet auto-probes on URL entry; Start enables only
            // after the probe succeeds. Polling `isEnabled` (never a
            // fixed sleep) is what keeps this from tapping too early
            // on a slow probe or too late on a fast one.
            val start = device.findObject(By.text("Start"))
            val deadline = System.currentTimeMillis() + 30_000L
            while (System.currentTimeMillis() < deadline && !start.isEnabled) {
                Thread.sleep(200)
            }
            check(start.isEnabled) { "Start never enabled after the probe" }
            start.click()
            // The sheet closes back to the list; the next FAB tap must
            // see the list again, not a stale sheet.
            device.wait(Until.hasObject(By.desc("Add download")), 5_000)
        }
    }

    /**
     * Waits until [count] rows read "Done" (FR-3.2-04). The threshold
     * is `count + 1`, not `count`: the "Done" filter tab carries the
     * same label, so one "Done" on screen is always the tab itself.
     * A 1 GiB download on a low-end reference device is slow by
     * design — the 10-minute bound is the test's own timeout, not a
     * budget.
     */
    private fun waitForCompleted(device: UiDevice, count: Int) {
        val deadline = System.currentTimeMillis() + 10 * 60 * 1000L
        while (System.currentTimeMillis() < deadline) {
            val done = device.findObjects(By.text("Done")).size
            if (done >= count + 1) return
            Thread.sleep(1_000)
        }
        val done = device.findObjects(By.text("Done")).size
        error("only ${done - 1} of $count downloads completed in 10 min")
    }
}
