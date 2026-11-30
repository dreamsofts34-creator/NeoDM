package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Browser release gate — runner + committed pass/fail table shape
 * (Phase 4.11, T145; FR-479–FR-482, contracts §7).
 *
 * The gate RUNS on-device (Phase 8.2): the web-compat suite
 * (FR-454, `logs/web-compat-checklist.md`), perf (tab-switch,
 * scroll, memory — the 2.13 budgets), and chaos (renderer-gone ×N,
 * browser-process kill) as one gate (FR-480). This task is the
 * runner + the table shape only, compile-checked here. The probes
 * are injected: on-device they run the real checks; here the tests
 * below drive the runner with fakes and pin the decision rule.
 *
 * Decision rule (FR-481, recorded in `logs/browser-release-gate.md`):
 * any gate failure keeps `browser_enabled` OFF and names the
 * failing item in the gate log; the flag flips only on a full pass.
 * The flip itself is a deliberate, recorded decision (FR-482).
 * A leg with zero items is INCOMPLETE, never a pass — the gate
 * must run, not skip.
 */
internal data class GateItem(
    val name: String,
    val passed: Boolean,
    /** Evidence for the row: measurement, log line, or screenshot ref. */
    val evidence: String,
)

internal data class GateLeg(
    val name: String,
    val items: List<GateItem>,
) {
    val passed: Boolean get() = items.isNotEmpty() && items.all { it.passed }
    val failingItems: List<String> get() = items.filter { !it.passed }.map { it.name }
}

internal data class ReleaseGateReport(
    val webCompat: GateLeg,
    val perf: GateLeg,
    val chaos: GateLeg,
) {
    val legs: List<GateLeg> get() = listOf(webCompat, perf, chaos)
    val passed: Boolean get() = legs.all { it.passed }
    val failingItems: List<String> get() = legs.flatMap { it.failingItems }
    /** FR-481: the flag flips only on a full pass. */
    val flagFlipAllowed: Boolean get() = passed
}

/** Runs the three legs and assembles the committed report. */
internal class ReleaseGateRunner(
    private val webCompat: () -> List<GateItem>,
    private val perf: () -> List<GateItem>,
    private val chaos: () -> List<GateItem>,
) {
    fun run(): ReleaseGateReport = ReleaseGateReport(
        webCompat = GateLeg("web-compat", webCompat()),
        perf = GateLeg("perf", perf()),
        chaos = GateLeg("chaos", chaos()),
    )
}

class ReleaseGateTest {

    private fun pass(name: String) = GateItem(name, passed = true, evidence = "ok")
    private fun fail(name: String) = GateItem(name, passed = false, evidence = "failed: see gate log")

    @Test
    fun allPassAllowsTheFlip() {
        val report = ReleaseGateRunner(
            webCompat = { listOf(pass("top-50"), pass("oauth")) },
            perf = { listOf(pass("tab-switch"), pass("memory")) },
            chaos = { listOf(pass("renderer-gone"), pass("process-kill")) },
        ).run()
        assertTrue(report.passed)
        assertTrue(report.flagFlipAllowed)
        assertTrue(report.failingItems.isEmpty())
        assertEquals(3, report.legs.size)
    }

    @Test
    fun oneWebCompatFailureKeepsTheFlagOffAndNamesTheItem() {
        val report = ReleaseGateRunner(
            webCompat = { listOf(pass("top-50"), fail("payment-redirect:example")) },
            perf = { listOf(pass("tab-switch")) },
            chaos = { listOf(pass("renderer-gone")) },
        ).run()
        assertFalse(report.passed)
        assertFalse(report.flagFlipAllowed)
        assertEquals(listOf("payment-redirect:example"), report.failingItems)
    }

    @Test
    fun onePerfFailureKeepsTheFlagOffAndNamesTheItem() {
        val report = ReleaseGateRunner(
            webCompat = { listOf(pass("top-50")) },
            perf = { listOf(fail("memory:30-tabs")) },
            chaos = { listOf(pass("process-kill")) },
        ).run()
        assertFalse(report.flagFlipAllowed)
        assertEquals(listOf("memory:30-tabs"), report.failingItems)
    }

    @Test
    fun oneChaosFailureKeepsTheFlagOffAndNamesTheItem() {
        val report = ReleaseGateRunner(
            webCompat = { listOf(pass("top-50")) },
            perf = { listOf(pass("tab-switch")) },
            chaos = { listOf(fail("renderer-gone-x5")) },
        ).run()
        assertFalse(report.flagFlipAllowed)
        assertEquals(listOf("renderer-gone-x5"), report.failingItems)
    }

    @Test
    fun anEmptyLegIsIncompleteNeverAPass() {
        val report = ReleaseGateRunner(
            webCompat = { listOf(pass("top-50")) },
            perf = { listOf(pass("tab-switch")) },
            chaos = { emptyList() },
        ).run()
        assertFalse("a leg with zero items must not pass", report.passed)
        assertFalse(report.flagFlipAllowed)
    }

    @Test
    fun reportCarriesAllThreeLegsEvenOnFailure() {
        val report = ReleaseGateRunner(
            webCompat = { listOf(fail("pdf")) },
            perf = { emptyList() },
            chaos = { listOf(pass("process-kill")) },
        ).run()
        assertEquals(listOf("web-compat", "perf", "chaos"), report.legs.map { it.name })
        assertEquals(listOf("pdf"), report.failingItems)
    }
}
