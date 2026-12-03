package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Doctor tests (Phase 2.12, T086/T087, contracts §8.4–§8.5,
 * FR-1203–FR-1206, SC-12.2).
 *
 * The Doctor is an orchestrator: every step is a fake lambda, so the
 * order, the fail-safe paths, and the time budget are provable without
 * a database. Written now; executed in the combined Phase 2 gate.
 */
class DoctorTest {

    private fun doctor(
        health: DoctorHealth = DoctorHealth.HEALTHY,
        reconcile: suspend () -> DoctorReconcileOutcome = {
            DoctorReconcileOutcome(downloadsChecked = 1, downloadsRepaired = 0, republishIds = emptyList())
        },
        rebuild: suspend () -> DoctorRebuildOutcome = { DoctorRebuildOutcome.NothingToRebuild },
        healLog: HealLog = HealLog(null),
        backgroundScope: CoroutineScope? = null,
        timeBudgetMs: Long = Doctor.DOCTOR_TIME_BUDGET_MS,
    ): Doctor = Doctor(
        healthCheck = { health },
        reconcile = reconcile,
        rebuildFromSnapshot = rebuild,
        healLog = healLog,
        backgroundScope = backgroundScope,
        timeBudgetMs = timeBudgetMs,
    )

    @Test
    fun `healthy database runs the reconcile in order`() = runTest {
        val steps = mutableListOf<String>()
        val doc = doctor(
            health = DoctorHealth.HEALTHY,
            reconcile = {
                steps.add("reconcile")
                DoctorReconcileOutcome(3, 1, listOf(7L))
            },
        )
        val report = doc.runAtStartup()
        assertEquals(DoctorHealth.HEALTHY, report.health)
        assertNull(report.rebuilt)
        assertEquals(3, report.reconcile?.downloadsChecked)
        assertEquals(1, report.reconcile?.downloadsRepaired)
        assertEquals(listOf(7L), report.reconcile?.republishIds)
        assertFalse(report.backgroundRepair)
        assertEquals(listOf("reconcile"), steps)
    }

    @Test
    fun `corrupt database rebuilds then reconciles`() = runTest {
        val steps = mutableListOf<String>()
        val doc = doctor(
            health = DoctorHealth.CORRUPT,
            rebuild = {
                steps.add("rebuild")
                DoctorRebuildOutcome.Rebuilt(downloadsRestored = 2)
            },
            reconcile = {
                steps.add("reconcile")
                DoctorReconcileOutcome(2, 2, emptyList())
            },
        )
        val report = doc.runAtStartup()
        assertEquals(DoctorHealth.CORRUPT, report.health)
        assertEquals(DoctorRebuildOutcome.Rebuilt(2), report.rebuilt)
        assertEquals(2, report.reconcile?.downloadsChecked)
        assertFalse(report.backgroundRepair)
        assertEquals(listOf("rebuild", "reconcile"), steps)
    }

    @Test
    fun `failed rebuild fails safe without reconciling`() = runTest {
        var reconciled = false
        val doc = doctor(
            health = DoctorHealth.CORRUPT,
            rebuild = { DoctorRebuildOutcome.FailedSafe("snapshot corrupt") },
            reconcile = {
                reconciled = true
                DoctorReconcileOutcome(0, 0, emptyList())
            },
        )
        val report = doc.runAtStartup()
        assertEquals(DoctorHealth.CORRUPT, report.health)
        assertEquals(DoctorRebuildOutcome.FailedSafe("snapshot corrupt"), report.rebuilt)
        assertNull(report.reconcile)
        assertFalse(reconciled)
    }

    @Test
    fun `nothing to rebuild fails safe without reconciling`() = runTest {
        var reconciled = false
        val doc = doctor(
            health = DoctorHealth.CORRUPT,
            rebuild = { DoctorRebuildOutcome.NothingToRebuild },
            reconcile = {
                reconciled = true
                DoctorReconcileOutcome(0, 0, emptyList())
            },
        )
        val report = doc.runAtStartup()
        assertEquals(DoctorRebuildOutcome.NothingToRebuild, report.rebuilt)
        assertNull(report.reconcile)
        assertFalse(reconciled)
    }

    @Test
    fun `a throwing rebuild fails safe instead of crashing startup`() = runTest {
        var reconciled = false
        val doc = doctor(
            health = DoctorHealth.CORRUPT,
            rebuild = { throw IllegalStateException("injected: rebuild exploded") },
            reconcile = {
                reconciled = true
                DoctorReconcileOutcome(0, 0, emptyList())
            },
        )
        val report = doc.runAtStartup()
        assertTrue(report.rebuilt is DoctorRebuildOutcome.FailedSafe)
        assertNull(report.reconcile)
        assertFalse(reconciled)
    }

    @Test
    fun `timed out health check never reconciles or rebuilds`() = runTest {
        var rebuilt = false
        var reconciled = false
        val doc = doctor(
            health = DoctorHealth.CHECK_TIMED_OUT,
            rebuild = {
                rebuilt = true
                DoctorRebuildOutcome.NothingToRebuild
            },
            reconcile = {
                reconciled = true
                DoctorReconcileOutcome(0, 0, emptyList())
            },
        )
        val report = doc.runAtStartup()
        assertEquals(DoctorHealth.CHECK_TIMED_OUT, report.health)
        assertNull(report.rebuilt)
        assertNull(report.reconcile)
        assertFalse(rebuilt)
        assertFalse(reconciled)
    }

    @Test
    fun `a throwing health check is treated as timed out`() = runTest {
        val doc = Doctor(
            healthCheck = { throw IllegalStateException("injected: quick_check exploded") },
            reconcile = { DoctorReconcileOutcome(0, 0, emptyList()) },
            rebuildFromSnapshot = { DoctorRebuildOutcome.NothingToRebuild },
            healLog = HealLog(null),
        )
        val report = doc.runAtStartup()
        assertEquals(DoctorHealth.CHECK_TIMED_OUT, report.health)
        assertNull(report.reconcile)
    }

    @Test
    fun `reconcile over budget hands off to the background and flags it`() = runTest {
        // Gate fix 2026-12-03 (CI-fix-28): a TestCoroutineScheduler is
        // NOT a CoroutineDispatcher (kotlinx-coroutines-test 1.11.0 has
        // no dispatch() on it), so CoroutineScope(testScheduler) has no
        // ContinuationInterceptor and launch falls back to
        // Dispatchers.Default — a real thread the test scheduler never
        // sees. advanceUntilIdle() then returns at once and the assert
        // reads reconcileCalls before the background thread has run
        // (CI run 47112077521: expected 2 but was 1). A
        // StandardTestDispatcher over the same scheduler drives the
        // handoff on the test scheduler, so advanceUntilIdle() runs it
        // deterministically.
        val background = CoroutineScope(StandardTestDispatcher(testScheduler))
        var reconcileCalls = 0
        val doc = doctor(
            health = DoctorHealth.HEALTHY,
            reconcile = {
                reconcileCalls++
                if (reconcileCalls == 1) {
                    delay(60_000) // over the 30 s budget
                }
                DoctorReconcileOutcome(5, 5, emptyList())
            },
            backgroundScope = background,
            timeBudgetMs = 30_000,
        )
        val report = doc.runAtStartup()
        assertTrue(report.backgroundRepair)
        assertNull(report.reconcile)
        // The background handoff re-runs the reconcile (call 2) — the
        // repair is never dropped silently.
        testScheduler.advanceUntilIdle()
        assertEquals(2, reconcileCalls)
    }

    @Test
    fun `reconcile inside the budget does not use the background`() = runTest {
        val background = CoroutineScope(testScheduler)
        val doc = doctor(
            health = DoctorHealth.HEALTHY,
            reconcile = { DoctorReconcileOutcome(2, 0, emptyList()) },
            backgroundScope = background,
            timeBudgetMs = 30_000,
        )
        val report = doc.runAtStartup()
        assertFalse(report.backgroundRepair)
        assertEquals(2, report.reconcile?.downloadsChecked)
    }

    @Test
    fun `no background scope means a slow reconcile just takes its time`() = runTest {
        val doc = doctor(
            health = DoctorHealth.HEALTHY,
            reconcile = {
                delay(1_000)
                DoctorReconcileOutcome(1, 0, emptyList())
            },
            backgroundScope = null,
        )
        val report = doc.runAtStartup()
        assertFalse(report.backgroundRepair)
        assertEquals(1, report.reconcile?.downloadsChecked)
    }
}
