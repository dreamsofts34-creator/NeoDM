package com.dreamsofts.neodm.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * Phase 2.13 US-13.4 (T105, FR-1306, SC-13.4): cold-start benchmark
 * for the reference profile.
 *
 * Measures `timeToInitialDisplay` for a cold start of the app, with a
 * partial Baseline Profile applied (the profile this module generates).
 * The numbers are open rows until the reference device (≈2 GB RAM,
 * A53-class) runs them — see `perf-budgets.md`. Never run in this
 * chunk: Macrobenchmark needs a connected device; execution waits for
 * the combined Phase 2 gate.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun coldStartup() = benchmarkRule.measureRepeated(
        packageName = BenchmarkConfig.PACKAGE_NAME,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        startupMode = StartupMode.COLD,
        iterations = 5,
    ) {
        pressHome()
        startActivityAndWait()
    }
}
