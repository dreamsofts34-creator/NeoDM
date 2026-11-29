package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadMirrorDao
import com.dreamsofts.neodm.data.DownloadMirrorEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SiteRuleEntity
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import com.dreamsofts.neodm.runtime.ThermalStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 3.14 power-features tests (spec 009 T094/T096/T098/T101).
 *
 * T094 — priority jumps the queue at once (the promotion query orders
 * by `priority DESC, createdAt ASC`); a queue capped at 2 never runs
 * 3; SKIP + an existing file fails with FILE_EXISTS and leaves the
 * file untouched (the pure decision; the engine path is proven by the
 * harness publish legs).
 *
 * T096 — Referer on the probe + every segment request (harness
 * request-log proof); a wrong site credential fails fast with the auth
 * reason after exactly one probe; `cookies.txt` import reports the
 * bad line (line 2) and still imports the good ones.
 *
 * T098 — a 404 primary completes from its mirror with a matching
 * hash (the switch); the validator rule itself is proven pure
 * (mismatch skipped).
 *
 * T101 — a NEVER site never auto-captures; charging-required parks
 * CHARGING_REQUIRED and resumes on plug-in; VPN-only + VPN off parks
 * VPN_REQUIRED.
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set. Written now; executed
 * in the combined Phase 3+4 gate (compile-check only in this chunk).
 */
class PowerFeaturesTest {

    private val MiB = 1024L * 1024L

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        // Pure legs need no server; harness legs start their own.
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

    private fun k(): EngineTestKit = kit!!

    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 180_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private fun row(id: Long, priority: Int, createdAt: Long = id * 1_000L): DownloadEntity =
        DownloadEntity(
            id = id,
            url = "https://example.com/f$id.bin",
            fileName = "f$id.bin",
            partPath = "",
            priority = priority,
            createdAt = createdAt,
            updatedAt = createdAt,
        )

    // ---- T094: priority + cap + conflict ----

    @Test
    fun `priority jump - a raised priority is promoted first`() {
        val queued = listOf(row(1, 0), row(2, 0), row(3, 0))
        assertEquals(
            listOf(1L, 2L),
            QueuePromotion.nextToStart(queued, runningCount = 0, effectiveCap = 2, nowMs = 10_000),
        )
        val raised = listOf(row(1, 0), row(2, 5), row(3, 0))
            .sortedWith(compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt })
        assertEquals(
            listOf(2L, 1L),
            QueuePromotion.nextToStart(raised, runningCount = 0, effectiveCap = 2, nowMs = 10_000),
        )
    }

    @Test
    fun `queue capped at 2 never runs 3`() {
        val queued = (1L..5L).map { row(it, 0) }
        val started = QueuePromotion.nextToStart(queued, runningCount = 0, effectiveCap = 2, nowMs = 0)
        assertEquals(2, started.size)
        val withOneRunning = QueuePromotion.nextToStart(queued, runningCount = 1, effectiveCap = 2, nowMs = 0)
        assertEquals(1, withOneRunning.size)
        val full = QueuePromotion.nextToStart(queued, runningCount = 2, effectiveCap = 2, nowMs = 0)
        assertTrue(full.isEmpty())
    }

    @Test
    fun `conflict skip - existing file fails FILE_EXISTS and stays untouched`() {
        val skip = ConflictResolver.decide("SKIP", "report.pdf", "report (1).pdf")
        assertTrue(skip is ConflictResolver.Decision.Skip)
        assertEquals("FILE_EXISTS", (skip as ConflictResolver.Decision.Skip).reason)
        val rename = ConflictResolver.decide("RENAME", "report.pdf", "report (1).pdf")
        assertEquals("report (1).pdf", (rename as ConflictResolver.Decision.PublishAs).fileName)
        val overwrite = ConflictResolver.decide("OVERWRITE", "report.pdf", "report (1).pdf")
        assertEquals("report.pdf", (overwrite as ConflictResolver.Decision.Overwrite).fileName)
        val noCollision = ConflictResolver.decide("SKIP", "report.pdf", "report.pdf")
        assertEquals("report.pdf", (noCollision as ConflictResolver.Decision.PublishAs).fileName)
    }

    // ---- T096: headers + cookies ----

    @Test
    fun `headers - row referer and UA win, cookie and site auth resolve`() = runBlocking {
        val store = InMemoryCredentialStore()
        store.put(CredentialRef("cookie-alias"), "session=abc123".toCharArray())
        store.put(CredentialRef("site-alias"), "user:pass".toCharArray())
        val row = DownloadEntity(
            url = "https://example.com/f.bin",
            fileName = "f.bin",
            partPath = "",
            referrer = "https://example.com/page",
            userAgent = "NeoDM-test/1.0",
            cookieRef = "cookie-alias",
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val rule = SiteRuleEntity(
            host = "example.com",
            uaProfile = "SiteUA/2.0",
            credentialRef = "site-alias",
        )
        val headers = HeaderProfiles.headersFor(row, rule, store)
        assertEquals("https://example.com/page", headers["Referer"])
        assertEquals("NeoDM-test/1.0", headers["User-Agent"])
        assertEquals("session=abc123", headers["Cookie"])
        assertTrue(headers["Authorization"]?.startsWith("Basic ") == true)
        // The site UA only applies when the row has none.
        val rowNoUa = row.copy(userAgent = null)
        assertEquals("SiteUA/2.0", HeaderProfiles.headersFor(rowNoUa, rule, store)["User-Agent"])
        // No store: credential headers are skipped, never faked.
        val noStore = HeaderProfiles.headersFor(row, rule, null)
        assertNull(noStore["Cookie"])
        assertNull(noStore["Authorization"])
        assertEquals("https://example.com/page", noStore["Referer"])
    }

    @Test
    fun `cookies-txt - one bad line reports line 3 and imports 2`() {
        val text = ".example.com\tTRUE\t/\tFALSE\t1893456000\tsession\tabc123\n" +
            ".example.com\tTRUE\t/\tFALSE\t1893456000\tbroken-line\n" +
            "#HttpOnly_.example.com\tTRUE\t/\tFALSE\t1893456000\ttoken\txyz\n"
        val result = CookiesTxtParser.parse(text)
        assertEquals(2, result.cookies.size)
        assertEquals("session", result.cookies[0].name)
        assertEquals("token", result.cookies[1].name)
        assertEquals(1, result.badLines.size)
        assertEquals(2, result.badLines[0].lineNumber)
        assertEquals("session=abc123; token=xyz", CookiesTxtParser.toHeaderValue(result.cookies))
    }

    @Test
    fun `referer on probe and every segment request - harness log proof`() = runBlocking {
        val s = newServer(1 * MiB)
        s.reset()
        server = s
        kit = EngineTestKit(s)
        val referrer = "https://example.com/page"
        // Gate fix 2026-11-28 (round 3): the real harness log is
        // append-only for the whole run (RealHarness.reset() is a
        // no-op), so an un-sliced read sees other tests' /range-ok/
        // downloads — which carry no Referer — and fails on their
        // entries (same contamination the RetryHarnessTest re-fetch
        // legs hit). Slice to this test's own entries.
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(
                srv().url("range-ok"),
                expectedHash = srv().expectedHash(1),
                referrer = referrer,
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(1), row.actualHash)
        val entries = srv().log().drop(logBefore).filter { it.path.startsWith("/range-ok/") }
        assertTrue("expected the probe + segment requests, got ${entries.size}", entries.size >= 2)
        for (entry in entries) {
            assertEquals("every request must carry the Referer: ${entry.path}", referrer, entry.referer)
        }
    }

    @Test
    fun `wrong site credential fails fast with the auth reason after one probe`() = runBlocking {
        val s = newServer(1 * MiB)
        s.reset()
        server = s
        val store = InMemoryCredentialStore()
        store.put(CredentialRef("site-alias"), "wrong:creds".toCharArray())
        val unauthorized = ProbeResult(
            finalUrl = "https://example.com/f.bin",
            redirectTrail = emptyList(),
            totalBytes = null,
            rangeSupported = false,
            etag = null,
            etagWeak = null,
            lastModified = null,
            fileName = "f.bin",
            mimeType = null,
            isTrap = false,
            failureReason = "UNAUTHORIZED",
        )
        val probe = CountingProbeClient(unauthorized)
        kit = EngineTestKit(
            s,
            probeClientOverride = probe,
            credentialStore = store,
            siteRuleProvider = HeaderProfiles.SiteRuleProvider { host ->
                if (host == "example.com") {
                    SiteRuleEntity(host = host, credentialRef = "site-alias")
                } else {
                    null
                }
            },
        )
        val id = k().engine.enqueue(
            EnqueueRequest("https://example.com/f.bin"),
        )
        awaitStatus(id, DownloadStatus.FAILED)
        val row = k().repository.get(id)!!
        assertEquals("UNAUTHORIZED", row.errorReason)
        assertEquals("a wrong credential must cost exactly one probe", 1, probe.calls)
        assertTrue(
            "the probe must have carried the Basic header",
            probe.lastHeaders["Authorization"]?.startsWith("Basic ") == true,
        )
    }

    // ---- T098: mirrors ----

    @Test
    fun `mirror validators - mismatch skipped, match accepted`() {
        val provider = MirrorProviderImpl(
            mirrorDao = object : DownloadMirrorDao {
                override suspend fun forDownload(downloadId: Long) = emptyList<DownloadMirrorEntity>()
                override suspend fun insert(mirror: DownloadMirrorEntity) = 0L
                override suspend fun deleteForDownload(downloadId: Long) = Unit
            },
            probeClient = FakeProbeClient(
                ProbeResult(
                    finalUrl = "https://mirror.example.com/f.bin",
                    redirectTrail = emptyList(),
                    totalBytes = 1_048_576,
                    rangeSupported = true,
                    etag = "\"abc\"",
                    etagWeak = null,
                    lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                    fileName = "f.bin",
                    mimeType = null,
                    isTrap = false,
                    failureReason = null,
                ),
            ),
            healLog = HealLog(null),
        )
        val primary = DownloadEntity(
            url = "https://example.com/f.bin",
            fileName = "f.bin",
            partPath = "",
            totalBytes = 1_048_576,
            etag = "\"abc\"",
            lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val probe = ProbeResult(
            finalUrl = "https://mirror.example.com/f.bin",
            redirectTrail = emptyList(),
            totalBytes = 1_048_576,
            rangeSupported = true,
            etag = "\"abc\"",
            etagWeak = null,
            lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
            fileName = "f.bin",
            mimeType = null,
            isTrap = false,
            failureReason = null,
        )
        assertTrue(provider.validatorsMatch(primary, probe))
        assertFalse(provider.validatorsMatch(primary, probe.copy(etag = "\"different\"")))
        assertFalse(provider.validatorsMatch(primary, probe.copy(totalBytes = 2_097_152)))
        assertFalse(
            provider.validatorsMatch(primary, probe.copy(lastModified = "Thu, 02 Jan 2025 00:00:00 GMT")),
        )
    }

    @Test
    fun `404 primary completes from its mirror with a matching hash`() = runBlocking {
        val s = newServer(1 * MiB)
        s.reset()
        server = s
        val mirrorUrl = srv().url("range-ok")
        val mirrorDao = object : DownloadMirrorDao {
            private val mirrors = listOf(
                DownloadMirrorEntity(id = 1, downloadId = 1, url = mirrorUrl, priority = 0),
            )

            override suspend fun forDownload(downloadId: Long) = mirrors
            override suspend fun insert(mirror: DownloadMirrorEntity) = 0L
            override suspend fun deleteForDownload(downloadId: Long) = Unit
        }
        val provider = MirrorProviderImpl(
            mirrorDao = mirrorDao,
            probeClient = OkHttpProbeClient(OkHttpClient()),
            healLog = HealLog(null),
        )
        kit = EngineTestKit(s, mirrorProvider = provider)
        val primaryUrl = srv().url("no-such-scenario")
        val id = k().engine.enqueue(
            EnqueueRequest(primaryUrl, expectedHash = srv().expectedHash(1)),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertEquals("the row must have switched to the mirror", mirrorUrl, row.finalUrl)
        assertNull("no error may be shown for a mirror recovery", row.errorReason)
    }

    // ---- T101: site rules + power policy ----

    @Test
    fun `never site never auto-captures`() {
        val rules = listOf(
            SiteRuleEntity(host = "example.com", captureMode = "NEVER"),
        )
        assertFalse(SiteRuleEvaluator.shouldAutoCapture("https://example.com/f.bin", rules))
        assertFalse(SiteRuleEvaluator.shouldAutoCapture("https://cdn.example.com/f.bin", rules))
        val auto = listOf(
            SiteRuleEntity(host = "example.com", captureMode = "AUTO"),
        )
        assertTrue(SiteRuleEvaluator.shouldAutoCapture("https://example.com/f.bin", auto))
        assertFalse(SiteRuleEvaluator.shouldAutoCapture("https://other.com/f.bin", auto))
        assertFalse(SiteRuleEvaluator.shouldAutoCapture("https://example.com/f.bin", emptyList()))
    }

    @Test
    fun `charging required parks and resumes on plug-in`() {
        val row = DownloadEntity(
            url = "https://example.com/f.bin",
            fileName = "f.bin",
            partPath = "",
            requiresCharging = true,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val onBattery = ConnectivitySnapshot(
            isConnected = true, isWifi = true, isMetered = false, isCaptivePortal = false,
            isCharging = false,
        )
        assertEquals(
            NetworkDecision.Wait(NetworkWaitReason.CHARGING_REQUIRED),
            evaluateNetworkPolicy(row, false, true, onBattery),
        )
        val plugged = onBattery.copy(isCharging = true)
        assertEquals(NetworkDecision.Allowed, evaluateNetworkPolicy(row, false, true, plugged))
        // A row that does not require charging is unaffected.
        val noRequirement = row.copy(requiresCharging = false)
        assertEquals(NetworkDecision.Allowed, evaluateNetworkPolicy(noRequirement, false, true, onBattery))
    }

    @Test
    fun `vpn only plus vpn off parks VPN_REQUIRED`() {
        val row = DownloadEntity(
            url = "https://example.com/f.bin",
            fileName = "f.bin",
            partPath = "",
            requiresVpn = true,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val noVpn = ConnectivitySnapshot(
            isConnected = true, isWifi = true, isMetered = false, isCaptivePortal = false,
            isVpn = false,
        )
        assertEquals(
            NetworkDecision.Wait(NetworkWaitReason.VPN_REQUIRED),
            evaluateNetworkPolicy(row, false, true, noVpn),
        )
        assertEquals(
            NetworkDecision.Allowed,
            evaluateNetworkPolicy(row, false, true, noVpn.copy(isVpn = true)),
        )
    }

    @Test
    fun `battery low and thermal limit park with their reasons`() {
        val batteryRow = DownloadEntity(
            url = "https://example.com/f.bin",
            fileName = "f.bin",
            partPath = "",
            minBatteryPct = 20,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val low = ConnectivitySnapshot(
            isConnected = true, isWifi = true, isMetered = false, isCaptivePortal = false,
            batteryPct = 15,
        )
        assertEquals(
            NetworkDecision.Wait(NetworkWaitReason.BATTERY_LOW),
            evaluateNetworkPolicy(batteryRow, false, true, low),
        )
        assertEquals(
            NetworkDecision.Allowed,
            evaluateNetworkPolicy(batteryRow, false, true, low.copy(batteryPct = 25)),
        )
        val plain = DownloadEntity(
            url = "https://example.com/f.bin", fileName = "f.bin", partPath = "",
            createdAt = 1_000L, updatedAt = 1_000L,
        )
        val hot = ConnectivitySnapshot(
            isConnected = true, isWifi = true, isMetered = false, isCaptivePortal = false,
            thermalStatus = ThermalStatus.SEVERE,
        )
        assertEquals(
            NetworkDecision.Wait(NetworkWaitReason.THERMAL_LIMIT),
            evaluateNetworkPolicy(plain, false, true, hot),
        )
        assertEquals(
            NetworkDecision.Allowed,
            evaluateNetworkPolicy(plain, false, true, hot.copy(thermalStatus = ThermalStatus.MODERATE)),
        )
    }

    @Test
    fun `resume stagger - same attempt, different rows, different delays`() {
        // Gate fix 2026-11-28: the old form asserted an `(id % 5) * 1000`
        // stagger on top of the backoff — an invented timing number the
        // spec forbids (FR-1102 / research line 54: the 2.4 numbers are
        // reused unchanged, "no new numbers are invented for it"). The
        // stagger comes from the ±25% jitter alone: a fixed random draws
        // the same delay for every row, different randoms draw different
        // delays — and the delay is exactly the 2.4 backoff, never more.
        val low = resumeDelayMs(0) { 0.0 }
        val high = resumeDelayMs(0) { 1.0 }
        assertEquals(
            "attempt 0 with random 0.0 is the bottom of the 2.4 window",
            1_500L, low,
        )
        assertEquals(
            "attempt 0 with random 1.0 is the top of the 2.4 window",
            2_500L, high,
        )
        assertTrue("the jitter staggers rows — never a thundering herd", low != high)
        assertEquals(
            "no invented term on top of the backoff",
            com.dreamsofts.neodm.engine.ErrorClassifier.backoffMs(0) { 0.0 },
            low,
        )
    }
}

/** Probe client that counts calls and records headers (T096 fail-fast leg). */
private class CountingProbeClient(
    private val result: ProbeResult,
) : com.dreamsofts.neodm.network.ProbeClient {
    var calls: Int = 0
        private set
    var lastHeaders: Map<String, String> = emptyMap()
        private set

    override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
        calls++
        lastHeaders = headers
        return result
    }
}
