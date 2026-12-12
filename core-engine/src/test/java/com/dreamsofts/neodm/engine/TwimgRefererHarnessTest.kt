package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.runtime.BrowserUserAgentProvider
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Build-13 phone verdict (2026-12-11): the twimg 403 — VS resolve
 * returned a DIRECT MP4 on video.twimg.com, but the engine probe got
 * 403 FORBIDDEN and the row stranded in a 5-minute REFRESHING_LINK
 * with a visible-tab pile-up. Root cause, reproduced by curl on the
 * logged URL: twimg rejects a foreign Referer as anti-hotlink (no
 * headers → 200, UA only → 200, UA + Referer:play.niazitv.pk → 403
 * even with a full browser header set, UA + Referer:twitter.com →
 * 200/206; the douyin-tiktok-downloader README documents the same
 * CDN class: "the CDN rejects cross-origin Referer as anti-hotlink").
 * The engine now retries a Referer-carrying probe 403 once without
 * the Referer (+ Cookie) and sends the same stripped set for the
 * transfer; a 403 that still stands fails honestly (FORBIDDEN) and
 * never enters REFRESHING_LINK.
 */
class TwimgRefererHarnessTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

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
        size: Long = 1L * 1024 * 1024,
        linkRefresher: LinkRefresher? = null,
        probeClientOverride: ProbeClient? = null,
        downloadClientOverride: Call.Factory? = null,
        browserUserAgentProvider: BrowserUserAgentProvider? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(
            s,
            linkRefresher = linkRefresher,
            probeClientOverride = probeClientOverride,
            downloadClientOverride = downloadClientOverride,
            browserUserAgentProvider = browserUserAgentProvider,
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 180_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(), row.actualHash)
    }

    /** The VS page the download came from (the row's referrer). */
    private val pageUrl = "https://play.niazitv.pk/watch/123"

    @Test
    fun `probe sends the VS page Referer`() = runBlocking {
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), referrer = pageUrl),
        )
        awaitCompleted(id)
        // The probe is the first request for the file (Range 0-0) and
        // must carry the page Referer — the transfer's hosts that
        // REQUIRE it (hotlink-protected) get it from the same header.
        val probe = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .firstOrNull { it.range == "bytes=0-0" }
        assertTrue("the probe request must be logged", probe != null)
        assertEquals(pageUrl, probe!!.referer)
    }

    @Test
    fun `a referer-rejecting host downloads once the probe retries without the Referer`() = runBlocking {
        // Fake-harness-only scenario: the real harness has no
        // `forbidden-with-referer` route.
        assumeTrue(!isRealHarness())
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() })
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("forbidden-with-referer"), referrer = pageUrl),
        )
        awaitCompleted(id)
        assertEquals("a 403 with a fixed header set must never refresh", 0, refreshCalls.get())
        // The proof in the log: a Referer-carrying request 403s, and
        // every request after it carries no Referer and succeeds.
        val requests = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/forbidden-with-referer/file.bin") }
            .filter { !it.path.startsWith("/__harness/") }
        assertTrue("requests must be logged", requests.isNotEmpty())
        val first403 = requests.firstOrNull { it.status == 403 }
        assertTrue("a Referer-carrying probe must 403 first", first403 != null)
        assertEquals(pageUrl, first403!!.referer)
        val after403 = requests.dropWhile { it != first403 }.drop(1)
        assertTrue("requests must follow the 403", after403.isNotEmpty())
        assertTrue(
            "every request after the 403 must carry no Referer: $after403",
            after403.all { it.referer == null },
        )
        assertTrue(
            "every request after the 403 must succeed: $after403",
            after403.all { it.status in 200..299 },
        )
    }

    @Test
    fun `a transfer 403 on a Referer is strip-retried once and the single-stream download completes (B4 CP-403)`() = runBlocking {
        // Fake-harness-only scenario: the real harness has no
        // `transfer-forbidden-with-referer` route.
        assumeTrue(!isRealHarness())
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() })
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("transfer-forbidden-with-referer"), referrer = pageUrl),
        )
        awaitCompleted(id)
        assertEquals("a transfer 403 with a fixed header set must never refresh", 0, refreshCalls.get())
        // The proof in the log: the probe (Range 0-0) passes with the
        // Referer; the transfer 403s once on it, and the strip retry
        // without it succeeds — exactly one 403 in the log, and no
        // 5-minute refresh await.
        val requests = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/transfer-forbidden-with-referer/file.bin") }
            .filter { !it.path.startsWith("/__harness/") }
        assertTrue("requests must be logged", requests.isNotEmpty())
        val failures = requests.filter { it.status == 403 }
        assertEquals("exactly one 403 in the log", 1, failures.size)
        assertEquals(pageUrl, failures[0].referer)
        val after403 = requests.dropWhile { it != failures[0] }.drop(1)
        assertTrue("requests must follow the 403", after403.isNotEmpty())
        assertTrue(
            "every request after the 403 must carry no Referer: $after403",
            after403.all { it.referer == null },
        )
        assertTrue(
            "every request after the 403 must succeed: $after403",
            after403.all { it.status in 200..299 },
        )
    }

    @Test
    fun `a transfer 403 on a Referer is strip-retried on every parallel segment and the download completes (B4 CP-403)`() = runBlocking {
        assumeTrue(!isRealHarness())
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(
            size = 8L * 1024 * 1024,
            linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() },
        )
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("transfer-forbidden-with-referer"), referrer = pageUrl),
        )
        awaitCompleted(id)
        assertEquals("a transfer 403 with a fixed header set must never refresh", 0, refreshCalls.get())
        val requests = srv().log().drop(logBefore)
            .filter { it.path.endsWith("/transfer-forbidden-with-referer/file.bin") }
            .filter { !it.path.startsWith("/__harness/") }
        assertTrue("requests must be logged", requests.isNotEmpty())
        val failures = requests.filter { it.status == 403 }
        assertTrue("at least one segment must 403 first, got $requests", failures.isNotEmpty())
        assertTrue(
            "every 403 must carry the Referer (a stripped request never 403s here): $failures",
            failures.all { it.referer == pageUrl },
        )
        assertTrue(
            "at least one stripped request must succeed: $requests",
            requests.any { it.referer == null && it.status in 200..299 },
        )
    }

    @Test
    fun `a transfer 403 that stands after the strip retry still reaches the refresh flow (B4 CP-403)`() = runBlocking {
        assumeTrue(!isRealHarness())
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() })
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("transfer-forbidden-always"), referrer = pageUrl),
        )
        // The refresher blocks: had the row failed honestly it would
        // reach FAILED; reaching REFRESHING_LINK proves the genuinely
        // expired link still enters the refresh flow, as today.
        awaitStatus(id, DownloadStatus.REFRESHING_LINK)
        assertEquals("a genuinely expired link must call the refresher once", 1, refreshCalls.get())
        val row = k().repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
    }

    @Test
    fun `a parallel transfer 403 that stands after the strip retry still reaches the refresh flow (B4 CP-403)`() = runBlocking {
        assumeTrue(!isRealHarness())
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(
            size = 8L * 1024 * 1024,
            linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() },
        )
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("transfer-forbidden-always"), referrer = pageUrl),
        )
        awaitStatus(id, DownloadStatus.REFRESHING_LINK)
        assertTrue(
            "a genuinely expired link must call the refresher, got ${refreshCalls.get()}",
            refreshCalls.get() >= 1,
        )
    }

    @Test
    fun `a 403 on a VS download fails honestly and never enters REFRESHING_LINK`() = runBlocking {
        // The refresher blocks: had the row entered REFRESHING_LINK it
        // would park there (the gate never resolves) and never reach
        // FAILED. Awaiting FAILED therefore proves it never entered
        // the refresh flow — the 403 is a failed download, not an
        // expired link.
        val refreshCalls = AtomicInteger(0)
        val gate = CompletableDeferred<RefreshedLink?>()
        start(linkRefresher = LinkRefresher { refreshCalls.incrementAndGet(); gate.await() })
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("forbidden-first-request"), referrer = pageUrl),
        )
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("FORBIDDEN", row.errorReason)
        assertEquals("a probe 403 must never call the refresher", 0, refreshCalls.get())
        assertNull("the row must not carry a refresh marker", row.nextRetryAt)
    }
}
