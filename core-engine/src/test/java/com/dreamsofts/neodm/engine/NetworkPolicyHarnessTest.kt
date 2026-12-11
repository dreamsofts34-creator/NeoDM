package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.11 network-policy harness tests (spec 008 T062, T064, T066,
 * T068; contracts §7, FR-1101–FR-1108).
 *
 * The connectivity source is a [FakeNetworkPolicy] the test drives —
 * loss, Wi-Fi → mobile, metered/unmetered, captive portal — so the
 * engine's re-evaluation loop is proven without a phone. The file server
 * is the fake harness by default and the real harness when
 * `NEODM_HARNESS_BASE_URL` is set (same assertions, real server).
 *
 * Timing notes (same discipline as the 2.4 retry tests): the kit's
 * `delayMs` RECORDS waits, never waits them, so resume delays are
 * asserted from `kit.delays` (each resume's recorded delay must be the
 * 2.4 backoff number, 2 s ±25% jitter, and the delays must differ —
 * the jitter is the anti-herd stagger). Wall-time staggering is a
 * production property of the same `delayMs` path: in production the
 * waits are real. Mid-download flips use the `slow` scenario on the
 * fake (256 KiB/s per connection, ~0.5 s in flight for 1 MiB) and
 * `range-ok` with 10 ms polling on the real harness (64 MiB takes
 * seconds in flight there).
 *
 * Written now; executed in the combined Phase 2 gate (compile-check
 * only in this chunk).
 */
class NetworkPolicyHarnessTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null
    private var policy: FakeNetworkPolicy? = null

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
        policy = null
    }

    // ---- setup helpers ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 1L * 1024 * 1024,
        initial: ConnectivitySnapshot = ConnectivitySnapshot(
            isConnected = true,
            isWifi = true,
            isMetered = false,
            isCaptivePortal = false,
        ),
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        val fake = FakeNetworkPolicy(initial)
        policy = fake
        // A 100 ms checkpoint cadence (the kit default is MID 2 s): the
        // mid-download legs flip the network after the first durable
        // byte, and on the 1 MiB fake file the transfer finishes in
        // ~0.5 s — with the 2 s cadence no checkpoint would ever land
        // before completion and the flip could never catch the download
        // running. The cadence is a test-only tuning of when offsets
        // commit, not of the policy logic.
        kit = EngineTestKit(
            s,
            networkPolicy = fake,
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!
    private fun pol(): FakeNetworkPolicy = policy!!

    /** Mid-download legs need a transfer slow enough to flip inside. */
    private fun transferScenario(): String = if (isRealHarness()) "range-ok" else "slow"

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(10)
            }
        }
    }

    private suspend fun awaitRowAtLeast(id: Long, bytes: Long, timeoutMs: Long = 60_000) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.downloadedBytes >= bytes) return@withTimeout
                delay(10)
            }
        }
    }

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 180_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(), row.actualHash)
    }

    private suspend fun awaitPortalEvent(id: Long, timeoutMs: Long = 60_000) {
        withTimeout(timeoutMs) {
            k().engine.observe(id).first {
                it is DownloadEvent.StateChanged &&
                    it.status == DownloadStatus.WAITING_NETWORK &&
                    it.reason == "CAPTIVE_PORTAL"
            }
        }
    }

    private fun partFile(id: Long): File = File(k().partDir, "$id.part")

    // ---- US-11.1: losing the network parks downloads (T062) ----

    @Test
    fun `network loss parks running downloads and return resumes them from offsets`() = runBlocking {
        val ids = (1..3).map {
            k().engine.enqueue(EnqueueRequest(srv().url(transferScenario())))
        }
        for (id in ids) {
            awaitStatus(id, DownloadStatus.RUNNING)
            awaitRowAtLeast(id, 1)
        }
        val offsetsBefore = ids.map { k().repository.get(it)!!.downloadedBytes }
        assertTrue(offsetsBefore.all { it > 0 })
        val delaysBefore = k().delays.size

        // Loss: every running download parks, none fails.
        pol().setConnected(false)
        for (id in ids) awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        for (id in ids) {
            val row = k().repository.get(id)!!
            // Plain loss carries a null reason (contracts §7.4 / data-model
            // §1.6) — it is not an error and not a rule wait.
            assertEquals(null, row.errorReason)
            assertTrue(row.downloadedBytes > 0)
        }
        // Offsets intact: nothing is lost in the park — the durable
        // offset never decreases (the park checkpoints the in-flight
        // bytes first, so it may legitimately advance), and nothing
        // moves while parked (the 300 ms stability check below).
        val parkedOffsets = ids.map { k().repository.get(it)!!.downloadedBytes }
        for ((before, parked) in offsetsBefore.zip(parkedOffsets)) {
            assertTrue("park must not lose bytes: $before -> $parked", parked >= before)
        }
        delay(300)
        val parkedLater = ids.map { k().repository.get(it)!!.downloadedBytes }
        assertEquals(parkedOffsets, parkedLater)

        // Return: staggered backoff resume (recorded delays, 2.4 numbers),
        // then completion from the durable offsets with matching hashes.
        pol().setConnected(true)
        for (id in ids) awaitCompleted(id)
        val resumeDelays = k().delays.drop(delaysBefore)
        assertEquals(
            "one resume delay per parked download, recorded before its restart",
            ids.size, resumeDelays.size,
        )
        for (d in resumeDelays) {
            assertTrue("resume delay $d ms is 2 s ±25% jitter", d in 1_500..2_500)
        }
        assertNotEquals(
            "the jitter staggers the resumes — never a thundering herd",
            resumeDelays.min(),
            resumeDelays.max(),
        )
    }

    @Test
    fun `user pause during the network wait moves the download to PAUSED and it stays paused`() = runBlocking {
        val id = k().engine.enqueue(EnqueueRequest(srv().url(transferScenario())))
        awaitStatus(id, DownloadStatus.RUNNING)
        awaitRowAtLeast(id, 1)
        pol().setConnected(false)
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)

        // The user decision wins over the network wait (FR-1107).
        k().engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)

        // The network returning must NOT auto-resume a user-paused row.
        pol().setConnected(true)
        delay(500)
        assertEquals(DownloadStatus.PAUSED, k().repository.get(id)!!.status)
    }

    // ---- US-11.2: Wi-Fi-only means Wi-Fi only (T064) ----

    @Test
    fun `wifi-only download waits on mobile data and never starts`() = runBlocking {
        // Mobile data only, before enqueue.
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        // Follow-up fix 2026-11-27: the real harness has no reset
        // endpoint (FakeHarness.reset is a no-op there) — its
        // RequestLog accumulates across tests in the JVM, so the
        // whole-log assertion below saw earlier tests' requests
        // (disk-full, signed-url-expiry). Slice to this test's own
        // entries, the established pattern.
        val logBefore = srv().log().size
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), wifiOnly = true),
        )
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        val row = k().repository.get(id)!!
        assertEquals("WIFI_ONLY", row.errorReason)
        assertEquals(0, row.downloadedBytes)
        // Never started: the only request is the probe (Range 0-0); no
        // transfer range was ever fetched on mobile data. The slice
        // also holds this test's own `GET /__harness/log` fetch (the
        // log call logs itself) — filter the harness's own endpoints
        // out (gate fix 2026-11-28, follow-up #3).
        val requests = srv().log().drop(logBefore)
            .filter { !it.path.startsWith("/__harness/") }
        assertTrue(requests.isNotEmpty())
        assertTrue(
            "only the probe ran, no transfer range: $requests",
            requests.all { it.range == "bytes=0-0" },
        )

        // Wi-Fi returns: auto-resumes from the offset, no user action.
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = true,
                isMetered = false,
                isCaptivePortal = false,
            ),
        )
        awaitCompleted(id)
    }

    @Test
    fun `wifi to mobile switch mid-download stops at once and resumes on wifi return`() = runBlocking {
        // Follow-up fix 2026-11-27: the enqueue was missing
        // wifiOnly = true — a plain download is allowed on mobile
        // data, so the flip never parked it (proven by the
        // diagnostic run: no park-request fired and 7 segments
        // completed after the flip). The test's own WIFI_ONLY
        // assertion names the intended rule.
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url(transferScenario()), wifiOnly = true),
        )
        awaitStatus(id, DownloadStatus.RUNNING)
        awaitRowAtLeast(id, 1)

        // Wi-Fi → mobile mid-download: stops within one progress tick.
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        awaitStatus(id, DownloadStatus.WAITING_NETWORK, timeoutMs = 10_000)
        val row = k().repository.get(id)!!
        assertEquals("WIFI_ONLY", row.errorReason)
        assertTrue("stopped with bytes on disk: ${row.downloadedBytes}", row.downloadedBytes > 0)
        // No further bytes on mobile: the durable offset is frozen while
        // parked (the in-flight connection is cancelled at the switch).
        // The request log cannot prove this — both harnesses log an entry
        // when its response ENDS, so the cancelled connection's entry
        // lands after the flip; the frozen durable offset is the proof.
        val parkedBytes = row.downloadedBytes
        delay(500)
        assertEquals(parkedBytes, k().repository.get(id)!!.downloadedBytes)

        // Wi-Fi returns: resumes from the offset, hash matches.
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = true,
                isMetered = false,
                isCaptivePortal = false,
            ),
        )
        awaitCompleted(id)
    }

    // ---- US-11.3: a captive portal is recognised (T066) ----

    @Test
    fun `portal html at the probe parks with CAPTIVE_PORTAL and nothing is written`() = runBlocking {
        // The snapshot says "portal" so clearing it later is a real
        // change (a no-op set emits nothing and would never resume).
        pol().setCaptivePortal(true)
        val id = k().engine.enqueue(EnqueueRequest(srv().url("captive-portal")))
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        val row = k().repository.get(id)!!
        assertEquals("CAPTIVE_PORTAL", row.errorReason)
        assertEquals(0, row.downloadedBytes)
        // The portal page is never written to the .part file.
        val part = partFile(id)
        assertTrue("no .part bytes from the portal page", !part.exists() || part.length() == 0L)
        // The user is notified: the wait carries the portal reason.
        awaitPortalEvent(id)

        // Portal clears: resume from the offset, hash matches.
        val delaysBefore = k().delays.size
        pol().setCaptivePortal(false)
        awaitCompleted(id)
        val resumeDelays = k().delays.drop(delaysBefore)
        assertEquals(1, resumeDelays.size)
        assertTrue(resumeDelays[0] in 1_500..2_500)
    }

    @Test
    fun `portal html on the transfer request parks and the html is never written`() = runBlocking {
        pol().setCaptivePortal(true)
        // `mode=transfer`: the probe answers real file headers, the first
        // transfer request answers the portal page — the download-path
        // detector (not the probe) must catch it.
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("captive-portal") + "?mode=transfer"),
        )
        awaitStatus(id, DownloadStatus.WAITING_NETWORK, timeoutMs = 60_000)
        val row = k().repository.get(id)!!
        assertEquals("CAPTIVE_PORTAL", row.errorReason)
        awaitPortalEvent(id)
        // The .part holds only real file bytes (siblings may have streamed
        // before the flag landed): the portal page text is nowhere in it.
        val part = partFile(id)
        if (part.exists() && part.length() > 0) {
            val text = part.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("portal page text in .part", text.contains("Wi-Fi sign-in"))
        }

        // Portal clears: resume from the offset, hash matches — proving
        // no portal byte polluted the file (one would break the hash).
        pol().setCaptivePortal(false)
        awaitCompleted(id)
    }

    @Test
    fun `genuine html download is not misread as a portal`() = runBlocking {
        // `mode=genuine-html`: the server answers a real HTML document
        // named page.html — the exemption (extension from the probe)
        // must let it through as an ordinary file.
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("captive-portal") + "?mode=genuine-html"),
        )
        // NOT awaitCompleted: that asserts the 64 MiB fixture hash, but
        // this download's content IS the portal HTML page (gate fix
        // 2026-11-28, follow-up #1 — the product was correct, the
        // assertion was wrong). Await completion, then hash the
        // published bytes themselves.
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().repository.get(id)!!
        assertEquals("text/html", row.mimeType)
        assertEquals("page.html", row.fileName)
        // The published file IS the HTML document.
        val published = File(k().publishedDir, "page.html")
        assertTrue(published.exists())
        assertTrue(published.readText().contains("Wi-Fi sign-in required"))
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(published.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(digest, row.actualHash)
    }

    // ---- Beta: engine-level roaming policy (Settings-lane follow-up) ----

    @Test
    fun `roaming parks a running download with ROAMING and clearing resumes it`() = runBlocking {
        // The engine-level roaming policy (not the app-layer start gate
        // + watcher): a RUNNING download parks the instant the network
        // turns roaming (stopOnRoaming ON, the FakeEngineSettings
        // default) and resumes from its offset when roaming clears.
        // The row must carry the real ROAMING reason, never a blank
        // wait — the same error-handling bar as Bug 5 (E3).
        val id = k().engine.enqueue(EnqueueRequest(srv().url(transferScenario())))
        awaitStatus(id, DownloadStatus.RUNNING)
        awaitRowAtLeast(id, 128 * 1024)
        pol().setRoaming(true)
        awaitStatus(id, DownloadStatus.WAITING_NETWORK, timeoutMs = 60_000)
        val parked = k().repository.get(id)!!
        assertEquals("ROAMING", parked.errorReason)
        assertTrue("roaming must park before completion", parked.downloadedBytes < srv().fileSize())
        // Roaming clears: resume from the offset, hash matches.
        pol().setRoaming(false)
        awaitCompleted(id)
    }

    @Test
    fun `roaming does not park when stop-on-roaming is OFF`() = runBlocking {
        // With the setting OFF, a roaming network is just a network —
        // the download keeps transferring (the user chose to allow it).
        (k().engineSettings as FakeEngineSettings).setStopOnRoaming(false)
        val id = k().engine.enqueue(EnqueueRequest(srv().url(transferScenario())))
        awaitStatus(id, DownloadStatus.RUNNING)
        awaitRowAtLeast(id, 128 * 1024)
        pol().setRoaming(true)
        // The download must NOT park: it completes on the roaming network.
        awaitCompleted(id)
        val row = k().repository.get(id)!!
        assertEquals("ROAMING must never appear with the setting OFF", null, row.errorReason)
    }

    // ---- US-11.4: metered rules are honoured per download (T068) ----

    @Test
    fun `metered-disallowed download waits on metered and runs on unmetered`() = runBlocking {
        (k().engineSettings as FakeEngineSettings).setAllowMeteredGlobal(false)
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        // allowMetered null = inherit the global rule (FR-1104).
        val id = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        assertEquals("METERED_NOT_ALLOWED", k().repository.get(id)!!.errorReason)
        assertEquals(0, k().repository.get(id)!!.downloadedBytes)

        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = true,
                isMetered = false,
                isCaptivePortal = false,
            ),
        )
        awaitCompleted(id)
    }

    @Test
    fun `per-download metered flag overrides the global rule only where set`() = runBlocking {
        (k().engineSettings as FakeEngineSettings).setAllowMeteredGlobal(false)
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        // Row allows metered: runs on the metered network despite the
        // global disallow.
        val allowedId = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), allowMetered = true),
        )
        awaitCompleted(allowedId)
        // Row disallows metered: waits even though the global rule would
        // allow it (set the global back to allow first).
        (k().engineSettings as FakeEngineSettings).setAllowMeteredGlobal(true)
        val waitingId = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), allowMetered = false),
        )
        awaitStatus(waitingId, DownloadStatus.WAITING_NETWORK)
        assertEquals("METERED_NOT_ALLOWED", k().repository.get(waitingId)!!.errorReason)
    }

    @Test
    fun `every network change re-evaluates every download`() = runBlocking {
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        // One Wi-Fi-only download (waits) and one plain download (runs)
        // on the same mobile network.
        val wifiOnlyId = k().engine.enqueue(
            EnqueueRequest(srv().url(transferScenario()), wifiOnly = true),
        )
        val plainId = k().engine.enqueue(
            EnqueueRequest(srv().url(transferScenario())),
        )
        awaitStatus(wifiOnlyId, DownloadStatus.WAITING_NETWORK)
        awaitCompleted(plainId)

        // Wi-Fi returns: the waiting download becomes eligible at once.
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = true,
                isMetered = false,
                isCaptivePortal = false,
            ),
        )
        awaitStatus(wifiOnlyId, DownloadStatus.RUNNING)
        awaitRowAtLeast(wifiOnlyId, 1)

        // Wi-Fi → mobile again: it parks again — no download is ever
        // left running on a network its rule forbids (FR-1105).
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        awaitStatus(wifiOnlyId, DownloadStatus.WAITING_NETWORK)
        assertEquals("WIFI_ONLY", k().repository.get(wifiOnlyId)!!.errorReason)
    }

    @Test
    fun `disabling the global wifi-only rule mid-wait makes the download eligible at once`() = runBlocking {
        (k().engineSettings as FakeEngineSettings).setWifiOnlyGlobal(true)
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        val id = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        assertEquals("WIFI_ONLY", k().repository.get(id)!!.errorReason)

        // Disabling the rule (no re-enqueue, no resume call): the
        // settings change re-evaluates and the download starts (FR-1107).
        (k().engineSettings as FakeEngineSettings).setWifiOnlyGlobal(false)
        awaitCompleted(id)
    }

    @Test
    fun `sticky per-download wifi-only flag does not strand the row when the global rule is turned off`() = runBlocking {
        // Build-13 phone verdict (2026-12-11): the owner added a video
        // while Wi-Fi-only was ON, then turned the setting OFF — the row
        // sat in "waiting for wifi only" until he removed and re-added
        // it. The editor had snapshotted the global into the row's own
        // `wifiOnly` flag, so the OR in evaluateNetworkPolicy kept
        // waiting on the stale flag after the flip. Enqueue the row
        // exactly as the old editor did (wifiOnly = true) on cellular.
        (k().engineSettings as FakeEngineSettings).setWifiOnlyGlobal(true)
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), wifiOnly = true),
        )
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        assertEquals("WIFI_ONLY", k().repository.get(id)!!.errorReason)
        assertTrue(k().repository.get(id)!!.wifiOnly)

        // Flipping the global OFF (no re-enqueue, no resume call):
        // the flip clears the snapshotted flag and the row starts.
        (k().engineSettings as FakeEngineSettings).setWifiOnlyGlobal(false)
        awaitCompleted(id)
        assertFalse(k().repository.get(id)!!.wifiOnly)
    }

    @Test
    fun `manual resume after the global wifi-only rule is turned off starts the row`() = runBlocking {
        // Same park as above; the manual resume is the path the owner
        // would have tapped. resume() cancels the flip's pending
        // scheduled resume, so a completion here proves the manual path
        // re-checks the policy fresh (the cleared flag) instead of
        // re-parking on the stale one.
        (k().engineSettings as FakeEngineSettings).setWifiOnlyGlobal(true)
        pol().setSnapshot(
            ConnectivitySnapshot(
                isConnected = true,
                isWifi = false,
                isMetered = true,
                isCaptivePortal = false,
            ),
        )
        val id = k().engine.enqueue(
            EnqueueRequest(srv().url("range-ok"), wifiOnly = true),
        )
        awaitStatus(id, DownloadStatus.WAITING_NETWORK)
        (k().engineSettings as FakeEngineSettings).setWifiOnlyGlobal(false)
        // Wait for the flip's flag repair to land (the collector runs
        // async on the engine scope), then tap resume at once — the
        // scheduled resume cannot have fired yet (backoff ≥ 1.5 s).
        withTimeout(60_000) {
            while (k().repository.get(id)?.wifiOnly == true) delay(10)
        }
        k().engine.resume(id)
        awaitCompleted(id)
    }
}
