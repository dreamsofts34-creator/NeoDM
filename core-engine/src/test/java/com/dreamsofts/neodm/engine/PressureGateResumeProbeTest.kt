package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.FakeDeviceSignals
import com.dreamsofts.neodm.runtime.HealLogSink
import com.dreamsofts.neodm.runtime.ThermalStatus
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Timeout
import kotlin.reflect.KClass
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * CI-fix-36 probe: `PressureGateResumeTest.deferred paused row resumes
 * when thermal drops below moderate` times out on
 * `awaitStatus(RUNNING, COMPLETED)` after `setThermal(NONE)` — in
 * both parent local runs (cifix34 + cifix35), while the charging leg
 * passes with the identical deferred machinery. The static chain
 * setThermal(NONE) → thermal collector → canStartNewDownloads() →
 * resumePressureDeferred() → startWorker(id) → runWorker → RUNNING
 * reads sound at every link (see proof doc §I), so this probe pins
 * the dropping step empirically instead of guessing a fix.
 *
 * It replicates the failing leg exactly, then observes (never
 * asserts mid-flight) for 60 s after setThermal(NONE):
 * - isPressureDeferred(id): still true ⇒ resumePressureDeferred()
 *   never ran ⇒ the thermal collector never fired on NONE.
 * - hasLiveWorker(id): never true ⇒ startWorker() no-op'd (stale
 *   handle / unhealthy DB) after the deferred resume ran.
 * - StateChanged(RUNNING) in the event stream: never seen ⇒ the
 *   worker registered but died before the transition (gate
 *   re-refusal / INVALID_TRANSITION / re-probe terminal — the
 *   HealLog tail + final errorReason name which).
 * - final status + errorReason: where the row ended up.
 * Then it does a MANUAL resume(id) as the discriminator: if the
 * manual resume completes, the worker path is proven sound post-NONE
 * and only the automatic deferred path is broken; if it also fails,
 * the break is in the worker path itself.
 *
 * The probe never times out itself: it records the timeline and
 * fails at the end with the full timeline in the message, so one
 * parent run names the dropping step whatever it is.
 *
 * CI-fix-37: the 60 s window is the awaitStatus default the sibling
 * deferred leg uses for this exact RUNNING/COMPLETED transition —
 * the old 20 s bound had no basis in any chain interval (no
 * retry-after, poll, or collector interval is 20 s), and the
 * probe's job is to say whether the chain ran, not how fast.
 */
class PressureGateResumeProbeTest {

    private lateinit var server: ScenarioServer
    private lateinit var signals: FakeDeviceSignals
    private lateinit var policy: FakeNetworkPolicy
    private lateinit var settings: FakeEngineSettings
    private val healEntries = Collections.synchronizedList(mutableListOf<String>())
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        signals = FakeDeviceSignals(thermal = ThermalStatus.NONE)
        policy = FakeNetworkPolicy()
        settings = FakeEngineSettings()
        healEntries.clear()
    }

    @After
    fun tearDown() {
        kit?.close()
        server.close()
        kit = null
    }

    private fun buildKit(downloadClientOverride: Call.Factory? = null): EngineTestKit {
        val sink = HealLogSink { module, event, action, outcome ->
            healEntries.add("$module|$event|$action|$outcome")
        }
        return EngineTestKit(
            server,
            deviceSignals = signals,
            networkPolicy = policy,
            engineSettings = settings,
            healLogSink = sink,
            downloadClientOverride = downloadClientOverride,
        ).also { kit = it }
    }

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val row = kit!!.repository.get(id)
            if (row != null && row.status in statuses) return true
            delay(50)
        }
        return false
    }

    private suspend fun awaitHealEntry(entry: String, timeoutMs: Long = 10_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (healEntries.contains(entry)) return true
            delay(50)
        }
        return false
    }

    /**
     * CI-fix-37: the setup's old `delay(500)` after RUNNING assumed the
     * first bytes land within 500 ms of the RUNNING transition — but
     * RUNNING is written before the connect, and first-byte latency
     * (worker scheduling + OkHttp connect + the fake's first 8 KiB
     * chunk) is unbounded under CI load, while the pause checkpoint
     * commits exactly the bytes that arrived before the pause. A
     * fixed sleep is therefore a load lottery for the durable-offset
     * assert below. Observe the precondition instead: the `.part`
     * file grows the moment the first chunk is written through
     * (SegmentWriter.write is an unbuffered positional FileChannel
     * write), and the read loop increments its in-memory `downloaded`
     * count right after that write, so a non-empty `.part` proves the
     * pause checkpoint below will commit > 0. Bound 60 s — the same
     * bound this file already uses for the download's status
     * transitions (awaitStatus default); the nominal flight is 4 s
     * (1 MiB at 256 KiB/s), so the bound covers CI scheduling delay,
     * not behaviour. The offset assert itself is unchanged.
     */
    private suspend fun awaitPartBytes(id: Long, timeoutMs: Long = 60_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val path = kit!!.repository.get(id)?.partPath.orEmpty()
            if (path.isNotEmpty() && File(path).length() > 0) return true
            delay(50)
        }
        return false
    }

    @Test
    fun `probe thermal deferred resume chain after setThermal NONE`() = runBlocking {
        val timeline = StringBuilder()
        fun log(line: String) {
            timeline.append("${System.currentTimeMillis() % 100_000} $line\n")
        }

        // Exact replica of the failing leg's setup.
        val k = buildKit()
        val id = k.engine.enqueue(EnqueueRequest(server.url("slow")))
        assertTrue("setup: must reach RUNNING", awaitStatus(id, DownloadStatus.RUNNING))
        assertTrue("setup: transfer must have landed bytes before pause", awaitPartBytes(id))
        signals.setThermal(ThermalStatus.MODERATE)
        delay(300)
        k.engine.pause(id)
        assertTrue("setup: must reach PAUSED", awaitStatus(id, DownloadStatus.PAUSED))
        val paused = k.repository.get(id)!!
        assertTrue("setup: pause must save a durable offset", paused.downloadedBytes > 0)

        val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            k.engine.observe(id).collect { events.add(it) }
        }
        try {
            k.engine.resume(id)
            assertTrue(
                "setup: the manual resume must be refused by the gate",
                awaitHealEntry("core-engine|PRESSURE_DEFERRED|DEFERRED|THERMAL_LIMIT"),
            )
            assertTrue(
                "setup: row must stay PAUSED after refusal",
                k.repository.get(id)?.status == DownloadStatus.PAUSED,
            )
            log("t=0 refused, deferred=${k.engine.isPressureDeferred(id)} liveWorker=${k.engine.hasLiveWorker(id)}")

            // The transition under test.
            signals.setThermal(ThermalStatus.NONE)
            val deadline = System.currentTimeMillis() + 60_000
            var sawRunning = false
            var sawLiveWorker = false
            var sawDeferredCleared = false
            while (System.currentTimeMillis() < deadline) {
                val row = k.repository.get(id)
                val deferred = k.engine.isPressureDeferred(id)
                val live = k.engine.hasLiveWorker(id)
                if (!deferred) sawDeferredCleared = true
                if (live) sawLiveWorker = true
                if (events.any { it is DownloadEvent.StateChanged && it.status == DownloadStatus.RUNNING }) {
                    sawRunning = true
                }
                // CI-fix-37: the row reaching RUNNING/COMPLETED IS the
                // observation that the deferred resume ran — it must
                // count as sawRunning on its own. transition() writes
                // the status (repository.setStatus) BEFORE emitting
                // StateChanged, and the event reaches this collector
                // only on a later event-loop turn; breaking here on
                // the row without a final yield let the loop exit
                // with sawRunning false although the chain had
                // worked — the event is a redundant delivery channel,
                // not the signal. The event check above stays as a
                // second channel; the row is the source of truth,
                // the same signal the sibling deferred leg awaits.
                if (row?.status == DownloadStatus.RUNNING || row?.status == DownloadStatus.COMPLETED) {
                    sawRunning = true
                    break
                }
                delay(100)
                if (System.currentTimeMillis() % 1000 < 100) {
                    log("status=${row?.status} err=${row?.errorReason} deferred=$deferred live=$live")
                }
            }
            val rowAfter = k.repository.get(id)
            log("after60s status=${rowAfter?.status} err=${rowAfter?.errorReason} deferred=${k.engine.isPressureDeferred(id)} live=${k.engine.hasLiveWorker(id)} sawDeferredCleared=$sawDeferredCleared sawLiveWorker=$sawLiveWorker sawRunning=$sawRunning")
            log("healTail=${healEntries.takeLast(6)}")
            log("events=${events.map { it::class.simpleName }}")

            // Discriminator: a manual resume in the same post-NONE state.
            // If this completes, the worker path is sound and only the
            // automatic deferred path is broken; if it also strands,
            // the break is in the worker path itself.
            var manualCompleted = false
            if (rowAfter?.status != DownloadStatus.COMPLETED) {
                k.engine.resume(id)
                manualCompleted = awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
                val rowManual = k.repository.get(id)
                log("manualResume completed=$manualCompleted status=${rowManual?.status} err=${rowManual?.errorReason}")
            } else {
                manualCompleted = true
            }

            if (rowAfter?.status == DownloadStatus.COMPLETED || manualCompleted) {
                // The chain works (possibly only via the manual tap):
                // the probe's job is to say which link needed the tap.
                assertTrue(
                    "probe: deferred resume must reach RUNNING/COMPLETED without a manual tap — " +
                        "sawDeferredCleared=$sawDeferredCleared sawLiveWorker=$sawLiveWorker sawRunning=$sawRunning manualCompleted=$manualCompleted\n$timeline",
                    sawRunning,
                )
            } else {
                fail(
                    "probe: thermal deferred resume dropped — " +
                        "sawDeferredCleared=$sawDeferredCleared sawLiveWorker=$sawLiveWorker sawRunning=$sawRunning manualCompleted=$manualCompleted\n$timeline",
                )
            }
        } finally {
            collectJob.cancel()
        }
    }

    /**
     * CI-fix-38 (Fix 2 zombie variant): a pause that times out leaves
     * a zombie worker registered; a manual resume while the phone is
     * still hot must refuse at the gate AND defer the id (not strand
     * it), so that setThermal(NONE) then resumes it with NO second
     * manual tap. The first transfer open is latched (its cancel is
     * a no-op, like FakeCall), so pause() cannot join the worker and
     * force-finalizes after the 10 s bound.
     * CI-fix-38 round 2 (failure 2): the file is the throttled
     * "slow" scenario (1 MiB @ 256 KiB/s ≈ 4 s), NOT "range-ok".
     * The deferred worker's lifetime must exceed the 100 ms
     * `hasLiveWorker` poll below: "range-ok" serves 1 MiB
     * unthrottled, so the worker registered, transferred, published
     * and unregistered inside one poll interval and `sawLiveWorker`
     * stayed false although the download COMPLETED with no manual
     * tap — a sampling miss, not a dropped resume (the gate run
     * failed exactly that assert with status=COMPLETED,
     * sawDeferredCleared=true, sawRunning=true). With "slow" the
     * worker lives ~40 poll intervals, so the observation is robust
     * instead of timing luck. `sawLiveWorker` is kept: it
     * discriminates "a worker was registered during the deferred
     * resume" from a row that reached COMPLETED by any other path.
     * The hash assert is unaffected — "slow" serves the same 1 MiB
     * generation-1 bytes as "range-ok".
     */
    @Test
    fun `deferred resume after a pause-timeout zombie reaches RUNNING when thermal drops`() = runBlocking {
        val latch = CountDownLatch(1)
        val k = buildKit(downloadClientOverride = LatchedTransferFactory(latch))
        try {
            // Round 2 (failure 2): "slow", not "range-ok" — see the
            // KDoc: the deferred worker must outlive the 100 ms poll.
            val id = k.engine.enqueue(EnqueueRequest(server.url("slow")))
            assertTrue("setup: must reach RUNNING", awaitStatus(id, DownloadStatus.RUNNING))
            // The worker is latched inside its first transfer open.
            k.engine.pause(id)
            assertTrue("setup: pause must force-finalize to PAUSED", awaitStatus(id, DownloadStatus.PAUSED))
            assertTrue("setup: the zombie handle must still be registered", k.engine.hasLiveWorker(id))

            signals.setThermal(ThermalStatus.MODERATE)
            delay(300)
            // Manual resume while hot: the stale-handle wait must
            // force-remove the zombie, start a worker, and the gate
            // must refuse + defer it (not strand it).
            k.engine.resume(id)
            assertTrue(
                "setup: the manual resume must be refused by the gate",
                awaitHealEntry("core-engine|PRESSURE_DEFERRED|DEFERRED|THERMAL_LIMIT"),
            )
            assertTrue(
                "setup: row must stay PAUSED after refusal",
                k.repository.get(id)?.status == DownloadStatus.PAUSED,
            )
            assertTrue("setup: the refused resume must defer the id", k.engine.isPressureDeferred(id))

            // The transition under test: cooling must auto-resume with
            // no second manual tap.
            signals.setThermal(ThermalStatus.NONE)
            val deadline = System.currentTimeMillis() + 60_000
            var sawRunning = false
            var sawLiveWorker = false
            var sawDeferredCleared = false
            while (System.currentTimeMillis() < deadline) {
                val row = k.repository.get(id)
                if (!k.engine.isPressureDeferred(id)) sawDeferredCleared = true
                if (k.engine.hasLiveWorker(id)) sawLiveWorker = true
                if (row?.status == DownloadStatus.RUNNING || row?.status == DownloadStatus.COMPLETED) {
                    sawRunning = true
                    break
                }
                delay(100)
            }
            val rowAfter = k.repository.get(id)
            assertTrue(
                "deferred resume after a pause zombie must reach RUNNING/COMPLETED without a manual tap — " +
                    "status=${rowAfter?.status} err=${rowAfter?.errorReason} deferred=${k.engine.isPressureDeferred(id)} " +
                    "sawDeferredCleared=$sawDeferredCleared sawLiveWorker=$sawLiveWorker sawRunning=$sawRunning",
                sawRunning && sawDeferredCleared && sawLiveWorker,
            )
            // The deferred resume's worker must complete the download.
            assertTrue(
                "the deferred resume must complete the download",
                awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000),
            )
            assertTrue("the completed download must match the harness hash", k.repository.get(id)?.actualHash == server.expectedHash(1))
        } finally {
            // Release the zombie: its open then runs the real request,
            // its read loop sees pauseRequested and unwinds cleanly.
            latch.countDown()
        }
    }
}

/**
 * CI-fix-38 (Fix 2 test double): a transfer factory whose FIRST
 * execute() blocks on [latch] and whose cancel() is a no-op — the
 * latched open never observes a pause/cancel, exactly like
 * FakeCall, so pause() times out and leaves a zombie worker.
 * Later calls delegate to a real OkHttp client against the harness.
 */
private class LatchedTransferFactory(
    private val latch: CountDownLatch,
) : Call.Factory {
    private val real = OkHttpClient.Builder().followRedirects(false).build()
    private val latched = AtomicBoolean(false)

    override fun newCall(request: Request): Call {
        val realCall = real.newCall(request)
        return object : Call {
            private val cancelled = AtomicBoolean(false)

            override fun request(): Request = request

            override fun execute(): Response {
                if (latched.compareAndSet(false, true)) {
                    latch.await(60, TimeUnit.SECONDS)
                }
                if (cancelled.get()) throw IOException("Canceled")
                return realCall.execute()
            }

            override fun enqueue(responseCallback: Callback) = realCall.enqueue(responseCallback)

            override fun cancel() {
                cancelled.set(true)
            }

            override fun isExecuted(): Boolean = realCall.isExecuted()

            override fun isCanceled(): Boolean = cancelled.get()

            override fun timeout(): Timeout = realCall.timeout()

            override fun clone(): Call = newCall(request)

            // OkHttp 5.x Call members (delegated to the real call).
            override fun addEventListener(eventListener: EventListener) =
                realCall.addEventListener(eventListener)

            override fun <T : Any> tag(type: KClass<T>): T? = realCall.tag(type)

            override fun <T> tag(type: Class<out T>): T? = realCall.tag(type)

            override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T =
                realCall.tag(type, computeIfAbsent)

            override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T =
                realCall.tag(type, computeIfAbsent)
        }
    }
}
