package com.dreamsofts.neodm.benchmark

import androidx.test.platform.app.InstrumentationRegistry

/**
 * Shared config for the Macrobenchmark scenarios (Phase 2.13, T105).
 *
 * The download URL is NOT hardcoded: it comes from the `downloadUrl`
 * instrumentation argument, passed by the combined-gate run for the
 * reference device's network. The fault-injection harness serves the
 * file (`--file-size 1GiB`); a phone cannot reach `localhost`, so the
 * gate passes the harness host's LAN address.
 */
object BenchmarkConfig {
    const val PACKAGE_NAME: String = "com.dreamsofts.neodm"

    /** The 1 GiB download URL, from the `downloadUrl` instrumentation argument. */
    fun downloadUrl(): String = requireNotNull(
        InstrumentationRegistry.getArguments().getString("downloadUrl"),
    ) {
        "DownloadBenchmark needs the `downloadUrl` instrumentation argument " +
            "(the fault-injection harness URL for the 1 GiB file, e.g. " +
            "http://<harness-host>:18080/range-ok with --file-size 1GiB)"
    }

    /** How many parallel files the 4-file scenario enqueues. */
    const val PARALLEL_FILES: Int = 4
}
