package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Sim run 5 (S01/S02/S03): the Pause tap landed ("Pause requested
 * id=1" in logcat) and then nothing — `EngineImpl.pause()` blocked
 * forever on an unbounded `handle.job?.join()` while a segment worker
 * sat in blocking `call.execute()` waiting for response headers
 * (readTimeout = 0, and the call handle was only assigned after
 * `open()` returned, so nothing could cancel the stall).
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set (same assertions —
 * the segment open never touches the network in either mode, only the
 * probe does, and the probe is real in both). The stuck-open is faked
 * at the `Call.Factory` seam (`EngineTestKit.downloadClientOverride`,
 * the same seam `RetryHarnessTest` uses for scripted calls): the
 * fake's `execute()` blocks exactly like a header stall, and the
 * shared [FakeCall] gives it real OkHttp cancel semantics.
 */
class PauseJoinHangTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    /**
     * A download client whose every `execute()` blocks until the call
     * is cancelled, then throws exactly like a cancelled OkHttp call.
     * This is the sim run 5 stall: a segment worker inside `open()`,
     * waiting for response headers that never come.
     */
    private class StuckOpenCallFactory : Call.Factory {
        /** Fires when the first segment worker enters `execute()`. */
        val entered = CountDownLatch(1)
        /** Calls whose `execute()` was unblocked by a cancel. */
        val cancelledCalls = AtomicInteger(0)
        val calls = Collections.synchronizedList(mutableListOf<FakeCall>())

        override fun newCall(request: Request): Call {
            lateinit var call: FakeCall
            call = FakeCall(request) {
                entered.countDown()
                // Block like a header stall: only Call.cancel() can
                // wake this thread (coroutine cancellation cannot).
                while (!call.isCanceled()) {
                    Thread.sleep(50)
                }
                cancelledCalls.incrementAndGet()
                throw IOException("Canceled")
            }
            calls += call
            return call
        }
    }

    /**
     * A download client whose `execute()` ignores cancellation and
     * blocks for [blockMs] before failing. The transport offers no
     * usable pre-open handle here, so this leg proves the bounded
     * join alone: `pause()` must still return and the row must still
     * flip to PAUSED, instead of hanging until the open ends.
     */
    private class UncancellableOpenCallFactory(
        private val blockMs: Long = 20_000,
    ) : Call.Factory {
        val entered = CountDownLatch(1)

        override fun newCall(request: Request): Call {
            return FakeCall(request) {
                entered.countDown()
                val deadline = System.currentTimeMillis() + blockMs
                while (true) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    try {
                        Thread.sleep(minOf(remaining, 100))
                    } catch (_: InterruptedException) {
                        // Deliberately un-cancellable: an interrupt
                        // must not end the stall early, or this leg
                        // would prove nothing about the join bound.
                    }
                }
                throw IOException("test: un-cancellable open ended")
            }
        }
    }

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 8L * 1024 * 1024,
        downloadClientOverride: Call.Factory? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(
            s,
            downloadClientOverride = downloadClientOverride,
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * Starts a parallel download whose segment workers stall in
     * `open()`, waits until one is inside `execute()`, and returns
     * the row id. The row is RUNNING with live workers at this point
     * — the exact state S01 was in when the pause tap landed.
     */
    private suspend fun startStuckDownload(factory: Call.Factory): Long {
        start(downloadClientOverride = factory)
        val url = srv().url("range-ok")
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        return id
    }

    @Test
    fun `pause returns promptly and the row pauses when a segment worker is stuck in open - sim run 5 S01`() =
        runBlocking {
            val stuck = StuckOpenCallFactory()
            val id = startStuckDownload(stuck)
            assertTrue(
                "no segment worker entered execute() within 60 s",
                stuck.entered.await(60, TimeUnit.SECONDS),
            )
            assertEquals(DownloadStatus.RUNNING, k().repository.get(id)?.status)

            val startedMs = System.currentTimeMillis()
            withTimeout(30_000) { k().engine.pause(id) }
            val pauseMs = System.currentTimeMillis() - startedMs
            // The pre-open handle must unblock the worker at once:
            // well under the 10 s join bound (which is the backstop,
            // not the mechanism — the next leg proves the backstop).
            assertTrue("pause took ${pauseMs}ms, expected < 9_000ms", pauseMs < 9_000)
            assertTrue(
                "no stuck call was cancelled — the pre-open handle was never used",
                stuck.cancelledCalls.get() >= 1,
            )
            awaitStatus(id, DownloadStatus.PAUSED, timeoutMs = 10_000)
            assertEquals(DownloadStatus.PAUSED, k().repository.get(id)?.status)
        }

    @Test
    fun `pause still returns and the row still pauses when the open ignores cancellation - join bound`() =
        runBlocking {
            val uncancellable = UncancellableOpenCallFactory(blockMs = 20_000)
            val id = startStuckDownload(uncancellable)
            assertTrue(
                "no segment worker entered execute() within 60 s",
                uncancellable.entered.await(60, TimeUnit.SECONDS),
            )
            assertEquals(DownloadStatus.RUNNING, k().repository.get(id)?.status)

            val startedMs = System.currentTimeMillis()
            withTimeout(30_000) { k().engine.pause(id) }
            val pauseMs = System.currentTimeMillis() - startedMs
            // The open ignores the cancel, so nothing unblocks the
            // worker: pause() must return on the 10 s join bound
            // (force-finalize), never on the 20 s open, and never hang.
            assertTrue("pause took ${pauseMs}ms, expected 5_000..15_000ms", pauseMs in 5_000..15_000)
            awaitStatus(id, DownloadStatus.PAUSED, timeoutMs = 10_000)
            assertEquals(DownloadStatus.PAUSED, k().repository.get(id)?.status)
            // And the row stays paused once the zombie worker finally
            // unwinds at 20 s: its late finalize is a no-op (the
            // status check inside finalizePause), never a resume.
            delay(12_000)
            assertEquals(DownloadStatus.PAUSED, k().repository.get(id)?.status)
        }
}
