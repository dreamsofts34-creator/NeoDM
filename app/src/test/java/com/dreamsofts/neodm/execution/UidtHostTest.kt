package com.dreamsofts.neodm.execution

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2.8 (T071, US-8.1, FR-801–FR-804): `UidtHost` unit tests.
 *
 * - Exactly one UIDT job is submitted for the whole engine — a second
 *   `start()` is a no-op, never a second job (contract §4.2).
 * - `setEstimatedNetworkBytes` is called after the probe: the first
 *   schedule carries no estimate (the probe has not run yet); once the
 *   totals source reports a remaining-bytes figure, the job is
 *   re-scheduled (same id — the system replaces it) with the estimate.
 * - A UIDT Stop ends the engine with a checkpoint and never reads
 *   `onStopJob`: the stop path cancels the job and finishes the
 *   JobService via the holder; `onStopJob` itself is a no-op returning
 *   false. The checkpoint is the engine's durable checkpoint (2.3 —
 *   a killed process resumes from its Room offset), not a callback:
 *   a user Stop in Task Manager kills the process outright, so no
 *   callback could run at all.
 *
 * The JobScheduler is a seam ([UidtScheduler]) — the real one is only
 * constructed on API 34+ (the host is selected by [HostSelector]).
 * Written now; executed in the combined Phase 2 gate.
 */
class UidtHostTest {

    private class FakeUidtScheduler(var refuse: Boolean = false) : UidtScheduler {
        val scheduleCalls = mutableListOf<Pair<Int, Long?>>()
        val cancelCalls = mutableListOf<Int>()

        override fun schedule(jobId: Int, estimatedNetworkBytes: Long?): Boolean {
            scheduleCalls.add(jobId to estimatedNetworkBytes)
            return !refuse
        }

        override fun cancel(jobId: Int) {
            cancelCalls.add(jobId)
        }
    }

    private class FakeDownloadTotalsSource(
        initial: Long = 0L,
    ) : DownloadTotalsSource {
        val remaining = MutableStateFlow(initial)
        override fun observeRemainingBytes() = remaining
    }

    private class FakeUidtProgressNotifier : UidtProgressNotifier {
        var posted = 0
        var cancelled = 0
        override fun post() {
            posted++
        }

        override fun cancel() {
            cancelled++
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun host(
        scheduler: FakeUidtScheduler = FakeUidtScheduler(),
        totals: FakeDownloadTotalsSource = FakeDownloadTotalsSource(),
        jobState: UidtJobState = UidtJobState(),
        notifier: FakeUidtProgressNotifier = FakeUidtProgressNotifier(),
        sdkInt: Int = 34,
    ): UidtHost = UidtHost(scheduler, totals, jobState, notifier, sdkInt, scope)

    private suspend fun awaitTrue(timeoutMs: Long = 5_000, check: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!check()) delay(20)
        }
    }

    @Test
    fun `second start is a no-op — exactly one UIDT job for the whole engine`() {
        val scheduler = FakeUidtScheduler()
        val host = host(scheduler = scheduler)
        host.start()
        host.start()
        assertEquals(listOf(UidtHost.UIDT_JOB_ID to null), scheduler.scheduleCalls)
        assertTrue(host.isSubmitted)
    }

    @Test
    fun `setEstimatedNetworkBytes is called after the probe`() = runBlocking {
        val scheduler = FakeUidtScheduler()
        val totals = FakeDownloadTotalsSource()
        val host = host(scheduler = scheduler, totals = totals)
        host.start()
        // Before the probe the estimate is unknown: the first schedule
        // carries no estimate.
        assertEquals(listOf(UidtHost.UIDT_JOB_ID to null), scheduler.scheduleCalls)
        // The probe lands: the totals source reports the remaining
        // bytes, and the host re-schedules the same job with the
        // estimate (same id — the system replaces the job).
        totals.remaining.value = 64L * 1024 * 1024
        awaitTrue { scheduler.scheduleCalls.size == 2 }
        assertEquals(UidtHost.UIDT_JOB_ID to (64L * 1024 * 1024), scheduler.scheduleCalls[1])
        host.stop()
    }

    @Test
    fun `UIDT Stop cancels the job and never reads onStopJob`() {
        val scheduler = FakeUidtScheduler()
        val jobState = UidtJobState()
        val notifier = FakeUidtProgressNotifier()
        val host = host(scheduler = scheduler, jobState = jobState, notifier = notifier)
        host.start()
        host.stop()
        assertEquals(listOf(UidtHost.UIDT_JOB_ID), scheduler.cancelCalls)
        assertFalse(jobState.isRunning)
        assertEquals(1, notifier.cancelled)
        // The stop path went through cancel + the holder, never through
        // the JobService callback: onStopJob is a no-op by design and
        // returns false (never reschedule).
        assertFalse(UidtJobCallbacks.onStopJob())
        // A second stop is a no-op — the job is cancelled exactly once.
        host.stop()
        assertEquals(listOf(UidtHost.UIDT_JOB_ID), scheduler.cancelCalls)
    }

    @Test
    fun `job-state finish invokes the registered callback exactly once`() {
        val jobState = UidtJobState()
        var finishes = 0
        jobState.register { finishes++ }
        assertTrue(jobState.isRunning)
        jobState.finish()
        jobState.finish()
        assertEquals(1, finishes)
        assertFalse(jobState.isRunning)
    }

    @Test
    fun `start below API 34 submits nothing`() {
        val scheduler = FakeUidtScheduler()
        val host = host(scheduler = scheduler, sdkInt = 33)
        host.start()
        assertTrue(scheduler.scheduleCalls.isEmpty())
        assertFalse(host.isSubmitted)
    }

    @Test
    fun `a refused schedule is not submitted and retries on the next start`() {
        val scheduler = FakeUidtScheduler(refuse = true)
        val host = host(scheduler = scheduler)
        host.start()
        assertFalse(host.isSubmitted)
        host.start()
        assertEquals(2, scheduler.scheduleCalls.size)
        assertFalse(host.isSubmitted)
    }
}
