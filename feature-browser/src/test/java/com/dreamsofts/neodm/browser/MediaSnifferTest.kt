package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.fulguris.pipeline.InterceptedResource
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sniffer-classification unit tests (Phase 4.3, T037; FR-416–FR-421,
 * contracts §3). Pure JVM — no WebView, no network, no body reads.
 */
class MediaSnifferTest {

    private val sniffer = MediaSniffer()

    @Test
    fun mp4ClassifiesAsVideo() {
        assertEquals(MediaKind.VIDEO, sniffer.classify("https://cdn.example.com/clip.mp4", "GET"))
    }

    @Test
    fun mp3ClassifiesAsAudio() {
        assertEquals(MediaKind.AUDIO, sniffer.classify("https://cdn.example.com/song.mp3", "GET"))
    }

    @Test
    fun m3u8ClassifiesAsPlaylist() {
        assertEquals(MediaKind.PLAYLIST, sniffer.classify("https://cdn.example.com/stream.m3u8", "GET"))
    }

    @Test
    fun mpdClassifiesAsPlaylist() {
        assertEquals(MediaKind.PLAYLIST, sniffer.classify("https://cdn.example.com/stream.mpd", "GET"))
    }

    @Test
    fun queryStringAndFragmentAreStrippedBeforeSuffixMatch() {
        assertEquals(
            MediaKind.VIDEO,
            sniffer.classify("https://cdn.example.com/clip.mp4?token=abc123&t=5#frag", "GET"),
        )
    }

    @Test
    fun extensionMatchIsCaseInsensitive() {
        assertEquals(MediaKind.VIDEO, sniffer.classify("https://cdn.example.com/CLIP.MP4", "GET"))
    }

    @Test
    fun postRequestsAreExcludedByConstruction() {
        assertNull(sniffer.classify("https://cdn.example.com/clip.mp4", "POST"))
    }

    @Test
    fun blobUrlsAreExcludedByConstruction() {
        assertNull(sniffer.classify("blob:https://example.com/9f3a2c", "GET"))
    }

    @Test
    fun dataUrlsAreExcludedByConstruction() {
        assertNull(sniffer.classify("data:video/mp4;base64,AAAA", "GET"))
    }

    @Test
    fun nonMediaUrlsClassifyAsNothing() {
        assertNull(sniffer.classify("https://example.com/page.html", "GET"))
        assertNull(sniffer.classify("https://example.com/image.png", "GET"))
        assertNull(sniffer.classify("https://example.com/app.js", "GET"))
    }

    @Test
    fun mimeTypeComesFromTheExtensionTable() {
        assertEquals("video/mp4", sniffer.mimeTypeFor("https://cdn.example.com/clip.mp4"))
        assertEquals("application/vnd.apple.mpegurl", sniffer.mimeTypeFor("https://cdn.example.com/s.m3u8"))
        assertNull(sniffer.mimeTypeFor("https://example.com/page.html"))
    }

    @Test
    fun observationsArePerTabAndClearedWithTheTab() {
        sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        sniffer.observe("tab-b", "https://cdn.example.com/b.mp3", "GET")
        assertEquals(1, sniffer.observationsFor("tab-a").size)
        assertEquals(1, sniffer.observationsFor("tab-b").size)

        sniffer.clearTab("tab-a")
        assertTrue(sniffer.observationsFor("tab-a").isEmpty())
        // Clearing one tab never touches another tab (FR-420).
        assertEquals(1, sniffer.observationsFor("tab-b").size)
        assertEquals("https://cdn.example.com/b.mp3", sniffer.observationsFor("tab-b")[0].url)
    }

    @Test
    fun sameUrlObservedTwiceIsStoredOnce() {
        sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        assertEquals(1, sniffer.observationsFor("tab-a").size)
    }

    @Test
    fun nonMediaObservationIsNotStored() {
        assertNull(sniffer.observe("tab-a", "https://example.com/page.html", "GET"))
        assertTrue(sniffer.observationsFor("tab-a").isEmpty())
    }

    @Test
    fun observationCarriesSourceAndKind() {
        val observed = sniffer.observe("tab-a", "https://cdn.example.com/s.m3u8", "GET")
        assertEquals(MediaKind.PLAYLIST, observed?.kind)
        assertEquals(MediaSource.PLAYLIST, observed?.source)
        val direct = sniffer.observe("tab-a", "https://cdn.example.com/a.mp4", "GET")
        assertEquals(MediaSource.DIRECT, direct?.source)
    }

    // ---- Spec 025 Batch F (§5/§6): the 3-input sniffer ----

    private fun record(
        url: String,
        method: String = "GET",
        pageUrl: String = "https://example.com/page",
        hint: ResourceTypeHint = ResourceTypeHint.MEDIA,
        isSubdocument: Boolean = false,
        isMainFrame: Boolean = false,
        blocked: Boolean = false,
    ) = InterceptedResource(
        url = url,
        method = method,
        pageUrl = pageUrl,
        typeHint = hint,
        isSubdocument = isSubdocument,
        isMainFrame = isMainFrame,
        blocked = blocked,
        rule = null,
        response = null,
    )

    private fun fakeProbe(
        mime: String?,
        totalBytes: Long?,
        fileName: String,
        finalUrl: String? = null,
        isTrap: Boolean = false,
        failureReason: String? = null,
    ): ProbeClient = object : ProbeClient {
        override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult =
            ProbeResult(
                finalUrl = finalUrl ?: url,
                redirectTrail = emptyList(),
                totalBytes = totalBytes,
                rangeSupported = totalBytes != null,
                etag = null,
                etagWeak = null,
                lastModified = null,
                fileName = fileName,
                mimeType = mime,
                isTrap = isTrap,
                failureReason = failureReason,
            )
    }

    @Test
    fun interceptRecordCapturesVideoWithUnknownSize() {
        val link = sniffer.observeRecord("tab-a", record("https://cdn.example.com/clip.mp4"))
        assertEquals(MediaKind.VIDEO, link?.kind)
        assertEquals(CaptureOrigin.INTERCEPT, link?.origin)
        // The pipeline cannot see a pass-through response's size —
        // the MIME/size come from the AJAX / Connect inputs.
        assertNull(link?.sizeBytes)
        assertEquals(1, sniffer.capturedLinksFor("tab-a").size)
    }

    @Test
    fun blockedRecordIsNotCaptured() {
        assertNull(sniffer.observeRecord("tab-a", record("https://cdn.example.com/clip.mp4", blocked = true)))
        assertTrue(sniffer.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun mainFrameRecordIsNotCaptured() {
        assertNull(sniffer.observeRecord("tab-a", record("https://example.com/page", hint = ResourceTypeHint.DOCUMENT, isMainFrame = true)))
        assertTrue(sniffer.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun postRecordIsNotCaptured() {
        assertNull(sniffer.observeRecord("tab-a", record("https://cdn.example.com/clip.mp4", method = "POST")))
        assertTrue(sniffer.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun iframeRecordIsCapturedByDefault() {
        val link = sniffer.observeRecord(
            "tab-a",
            record("https://cdn.example.com/embed.mp4", isSubdocument = true),
        )
        assertEquals(MediaKind.VIDEO, link?.kind)
    }

    @Test
    fun iframeRecordIsSkippedWhenCacheIFrameUrlsDisabled() {
        val settings = object : SnifferSiteSettings {
            override fun cacheIFrameUrlsEnabled(domain: String): Boolean = false
        }
        val strict = MediaSniffer(siteSettings = settings)
        assertNull(
            strict.observeRecord(
                "tab-a",
                record("https://cdn.example.com/embed.mp4", isSubdocument = true),
            ),
        )
    }

    @Test
    fun captureResourcesOffSkipsInterceptRecords() {
        val settings = object : SnifferSiteSettings {
            override fun captureResources(domain: String): Boolean = false
        }
        val off = MediaSniffer(siteSettings = settings)
        assertNull(off.observeRecord("tab-a", record("https://cdn.example.com/clip.mp4")))
        assertTrue(off.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun ajaxPlaylistCaptureCarriesDuration() {
        val sink = sniffer.captureSink("tab-a")
        val body = "#EXTM3U\n#EXTINF:10.0,\nseg1.ts\n#EXTINF:5.5,\nseg2.ts\n"
        sink.onPlaylistFound("https://cdn.example.com/stream.m3u8", body, "application/vnd.apple.mpegurl", "https://example.com/page")
        val link = sniffer.capturedLinksFor("tab-a").single()
        assertEquals(MediaKind.PLAYLIST, link.kind)
        assertEquals(CaptureOrigin.AJAX, link.origin)
        assertEquals(15_500L, link.durationMs)
    }

    @Test
    fun ajaxMediaLinkCarriesMimeAndSize() {
        val sink = sniffer.captureSink("tab-a")
        sink.onMediaLinkFound(
            "https://cdn.example.com/clip.mp4",
            "clip.mp4",
            "video/mp4",
            12_345L,
            "https://example.com/page",
        )
        val link = sniffer.capturedLinksFor("tab-a").single()
        assertEquals("video/mp4", link.mimeType)
        assertEquals(12_345L, link.sizeBytes)
        assertEquals(CaptureOrigin.AJAX, link.origin)
    }

    @Test
    fun probeUpgradesInterceptCaptureWithMimeAndSize() = runBlocking {
        val prober = MediaProber(fakeProbe("video/mp4", 99_999L, "clip.mp4"))
        val probing = MediaSniffer(prober = prober)
        probing.observeRecord("tab-a", record("https://cdn.example.com/clip.mp4"))
        val before = probing.capturedLinksFor("tab-a").single()
        assertNull(before.sizeBytes)
        val upgraded = probing.probeAndAdd("tab-a", "https://cdn.example.com/clip.mp4", "https://example.com/page")
        assertEquals(99_999L, upgraded?.sizeBytes)
        assertEquals("video/mp4", upgraded?.mimeType)
        // The upgrade replaces the bare intercept capture — one link, not two.
        assertEquals(1, probing.capturedLinksFor("tab-a").size)
        assertEquals(CaptureOrigin.PROBE, probing.capturedLinksFor("tab-a").single().origin)
    }

    @Test
    fun probeTrapIsNotCaptured() = runBlocking {
        val prober = MediaProber(fakeProbe("text/html", null, "page.html", isTrap = true))
        val probing = MediaSniffer(prober = prober)
        assertNull(probing.probeAndAdd("tab-a", "https://example.com/page.html", "https://example.com/page"))
        assertTrue(probing.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun fileKindCapturesZip() {
        assertEquals(MediaKind.FILE, sniffer.classify("https://cdn.example.com/archive.zip", "GET"))
        assertEquals("application/zip", sniffer.mimeTypeFor("https://cdn.example.com/archive.zip"))
    }

    @Test
    fun genericVideoLinkFindsPageVideo() {
        sniffer.observeRecord(
            "tab-a",
            record("https://cdn.example.com/clip.mp4", pageUrl = "https://example.com/watch"),
        )
        assertEquals(
            "https://cdn.example.com/clip.mp4",
            sniffer.getGenericVideoLink("tab-a", "https://example.com/watch"),
        )
        assertNull(sniffer.getGenericVideoLink("tab-a", "https://example.com/other"))
    }

    @Test
    fun getExtensionsExtractsExtensions() {
        assertEquals(listOf("mp4"), sniffer.getExtensions("https://cdn.example.com/clip.mp4?token=1"))
        assertEquals(listOf("m3u8"), sniffer.getExtensions("https://cdn.example.com/stream.m3u8"))
        // The host's TLD is not a file extension.
        assertEquals(listOf("mp4"), sniffer.getExtensions("https://example.com/clip.mp4"))
        assertEquals(listOf("tar", "gz"), sniffer.getExtensions("https://example.com/archive.tar.gz"))
    }

    @Test
    fun getHttpUrlsFromSmallJsonResponseFindsUrls() {
        val found = sniffer.getHttpUrlsFromSmallJsonResponse(
            """{"video":"https://cdn.example.com/clip.mp4","other":"https://example.com/page"}""",
        )
        assertTrue(found.contains("https://cdn.example.com/clip.mp4"))
        assertTrue(found.contains("https://example.com/page"))
    }

    @Test
    fun prepareServiceWorkerDownloadWithNoBridgeReturnsFalse() {
        val link = CapturedLink(
            url = "https://cdn.example.com/clip.mp4",
            pageUrl = "https://example.com/page",
            kind = MediaKind.VIDEO,
            mimeType = "video/mp4",
            sizeBytes = null,
            filename = "clip.mp4",
            origin = CaptureOrigin.INTERCEPT,
        )
        // No bridge: the caller falls back to the normal editor flow.
        assertFalse(sniffer.prepareServiceWorkerDownload(null, link) {})
    }

    // ---- Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1) ----

    @Test
    fun markServedByServiceWorkerUpgradesTheStoredLink() {
        val link = CapturedLink(
            url = "https://cdn.example.com/clip.mp4",
            pageUrl = "https://example.com/page",
            kind = MediaKind.VIDEO,
            mimeType = "video/mp4",
            sizeBytes = 1024L,
            filename = "clip.mp4",
            origin = CaptureOrigin.INTERCEPT,
        )
        sniffer.addCapturedLink("tab-1", link)
        assertFalse(sniffer.capturedLinksFor("tab-1").first().servedByServiceWorker)
        sniffer.markServedByServiceWorker("tab-1", link.url)
        val marked = sniffer.capturedLinksFor("tab-1").first()
        assertTrue(marked.servedByServiceWorker)
        assertEquals(CaptureOrigin.SERVICE_WORKER, marked.origin)
        // The merge keeps the stored entry's other fields.
        assertEquals("clip.mp4", marked.filename)
        assertEquals(1024L, marked.sizeBytes)
        // Idempotent: a second mark leaves the entry alone.
        sniffer.markServedByServiceWorker("tab-1", link.url)
        assertEquals(1, sniffer.capturedLinksFor("tab-1").size)
    }

    @Test
    fun markServedByServiceWorkerIsANoOpWithoutAStoredLink() {
        // No stored link for the URL (or the tab): nothing to mark,
        // nothing crashes, no phantom link appears.
        sniffer.markServedByServiceWorker("tab-9", "https://cdn.example.com/missing.mp4")
        assertTrue(sniffer.capturedLinksFor("tab-9").isEmpty())
    }

    // ---- Spec 025 §4 (SW trigger fix 2026-12-03, R-1) ----
    // The flag means the worker CAN serve the URL, not that it HAS:
    // a link is marked at capture time when the tab's worker can
    // serve it, so a first-seen link is SW-servable on first sight.

    private fun servableLink() = CapturedLink(
        url = "https://example.com/clip.mp4",
        pageUrl = "https://example.com/page",
        kind = MediaKind.VIDEO,
        mimeType = "video/mp4",
        sizeBytes = 1024L,
        filename = "clip.mp4",
        origin = CaptureOrigin.INTERCEPT,
    )

    @Test
    fun captureMarksAServableLinkAtCaptureTime() {
        val marking = MediaSniffer(swServable = { _, url -> url == "https://example.com/clip.mp4" })
        marking.addCapturedLink("tab-1", servableLink())
        val stored = marking.capturedLinksFor("tab-1").first()
        assertTrue(stored.servedByServiceWorker)
        assertEquals(CaptureOrigin.SERVICE_WORKER, stored.origin)
        // The merge keeps the stored entry's other fields.
        assertEquals("clip.mp4", stored.filename)
        assertEquals(1024L, stored.sizeBytes)
    }

    @Test
    fun captureLeavesANonServableLinkUnmarked() {
        val marking = MediaSniffer(swServable = { _, _ -> false })
        marking.addCapturedLink("tab-1", servableLink())
        val stored = marking.capturedLinksFor("tab-1").first()
        assertFalse(stored.servedByServiceWorker)
        assertEquals(CaptureOrigin.INTERCEPT, stored.origin)
    }

    @Test
    fun captureTimeMarkSurvivesAnUpgrade() {
        val marking = MediaSniffer(swServable = { _, _ -> true })
        marking.addCapturedLink("tab-1", servableLink())
        // A later probe capture upgrades the MIME/size but must not
        // drop the mark (the merge ORs the flag; SERVICE_WORKER
        // outranks PROBE as the origin).
        marking.addCapturedLink(
            "tab-1",
            servableLink().copy(origin = CaptureOrigin.PROBE, sizeBytes = 2048L),
        )
        val stored = marking.capturedLinksFor("tab-1").first()
        assertEquals(1, marking.capturedLinksFor("tab-1").size)
        assertTrue(stored.servedByServiceWorker)
        assertEquals(CaptureOrigin.SERVICE_WORKER, stored.origin)
        assertEquals(2048L, stored.sizeBytes)
    }

    @Test
    fun throwingServabilityPredicateNeverBreaksCapture() {
        val marking = MediaSniffer(swServable = { _, _ -> throw RuntimeException("boom") })
        val stored = marking.addCapturedLink("tab-1", servableLink())
        assertNotNull(stored)
        assertFalse(stored!!.servedByServiceWorker)
        assertEquals(1, marking.capturedLinksFor("tab-1").size)
    }

    @Test
    fun playlistDurationSumsExtinf() {
        assertEquals(15_500L, MediaSniffer.parsePlaylistDurationMs("#EXTM3U\n#EXTINF:10.0,\na\n#EXTINF:5.5,\nb\n"))
        assertNull(MediaSniffer.parsePlaylistDurationMs(null))
        assertNull(MediaSniffer.parsePlaylistDurationMs("#EXTM3U\n#EXT-X-VERSION:3\n"))
    }

    @Test
    fun executeOnServiceWithoutScopeRunsInline() {
        // No scope: the task runs inline on the caller, never dropped.
        var ran = false
        val job = sniffer.executeOnService { ran = true }
        assertTrue(ran)
        assertNull(job)
    }

    @Test
    fun executeOnServiceWithScopeRunsOnTheScope() {
        val latch = java.util.concurrent.CountDownLatch(1)
        val scoped = MediaSniffer(scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default))
        val job = scoped.executeOnService { latch.countDown() }
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // The latch fires inside the launched coroutine, but the Job is
        // not marked complete until the coroutine returns — under load
        // the test thread can read isCompleted before that happens.
        // join() is deterministic: it returns only once the job is done.
        runBlocking { job?.join() }
        assertEquals(true, job?.isCompleted)
    }

    @Test
    fun executeOnServiceNeverThrowsIntoTheCaller() {
        // A throwing task is swallowed (capture work never crashes
        // the page) — the no-scope form runs inline, so the catch
        // must be inside executeOnService itself.
        val scoped = MediaSniffer(scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default))
        val job = scoped.executeOnService { throw RuntimeException("boom") }
        runBlocking { job?.join() }
    }

    // ---- Gap fix 2026-12-03 (Gap 5): fragments never listed ----

    @Test
    fun tsFragmentRecordIsNotCapturedEvenWithAMediaHint() {
        // The leak: the pipeline maps `.ts` to a MEDIA hint, and
        // the old `classifyKind` trusted the hint — the fragment
        // landed in the media sheet / Grabber as a "video".
        assertNull(sniffer.observeRecord("tab-a", record("https://cdn.example.com/seg0.ts")))
        assertTrue(sniffer.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun m4sFragmentRecordIsNotCapturedEvenWithAVideoMime() {
        assertNull(sniffer.classifyKind("https://cdn.example.com/seg0.m4s", ResourceTypeHint.MEDIA, "video/iso.segment"))
        assertNull(sniffer.observeRecord("tab-a", record("https://cdn.example.com/seg0.m4s")))
        assertTrue(sniffer.capturedLinksFor("tab-a").isEmpty())
    }

    @Test
    fun fragmentGuardDoesNotBlockRealMedia() {
        assertEquals(MediaKind.VIDEO, sniffer.classifyKind("https://cdn.example.com/clip.mp4", ResourceTypeHint.MEDIA, "video/mp4"))
        assertEquals(MediaKind.PLAYLIST, sniffer.classifyKind("https://cdn.example.com/stream.m3u8", null, "application/vnd.apple.mpegurl"))
    }

    // ---- Gap fix 2026-12-03 (Gap 6): captured request headers ----

    @Test
    fun ajaxMediaLinkCarriesTheCapturedRequestHeaders() {
        val sink = sniffer.captureSink("tab-a")
        sink.onMediaLinkFound(
            "https://cdn.example.com/clip.mp4",
            "clip.mp4",
            "video/mp4",
            12_345L,
            "https://example.com/page",
            mapOf("Authorization" to "Bearer abc"),
        )
        val link = sniffer.capturedLinksFor("tab-a").single()
        assertEquals("Bearer abc", link.headers["Authorization"])
    }

    @Test
    fun ajaxPlaylistCarriesTheCapturedRequestHeaders() {
        val sink = sniffer.captureSink("tab-a")
        sink.onPlaylistFound(
            "https://cdn.example.com/stream.m3u8",
            "#EXTM3U\n",
            "application/vnd.apple.mpegurl",
            "https://example.com/page",
            mapOf("Referer" to "https://example.com/"),
        )
        val link = sniffer.capturedLinksFor("tab-a").single()
        assertEquals("https://example.com/", link.headers["Referer"])
    }

    // ---- E2E run 2 (F10): the flow-10 record ----

    @Test
    fun flow10RecordCapturesMovBbbAndFiresOnCaptured() {
        // The exact flow-10 intercept: the w3schools HTML5 video
        // page fetched mov_bbb.mp4 four times (logcat 14:13:36–39)
        // and no capture ever surfaced. The record must capture
        // and the host callback must fire — that is the link the
        // run-2 logging now traces.
        val captured = mutableListOf<CapturedLink>()
        val traced = MediaSniffer(onCaptured = { _, link -> captured += link })
        val link = traced.observeRecord(
            "tab-10",
            record(
                "https://www.w3schools.com/html/mov_bbb.mp4",
                pageUrl = "https://www.w3schools.com/html/html5_video.asp",
            ),
        )
        assertEquals(MediaKind.VIDEO, link?.kind)
        assertEquals(CaptureOrigin.INTERCEPT, link?.origin)
        assertEquals(1, traced.capturedLinksFor("tab-10").size)
        assertEquals(1, captured.size)
        assertEquals("https://www.w3schools.com/html/mov_bbb.mp4", captured.single().url)
        // A repeat fetch of the same URL does not fire again.
        traced.observeRecord(
            "tab-10",
            record(
                "https://www.w3schools.com/html/mov_bbb.mp4",
                pageUrl = "https://www.w3schools.com/html/html5_video.asp",
            ),
        )
        assertEquals(1, captured.size)
    }
}
