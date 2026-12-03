package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.fulguris.pipeline.InterceptedResource
import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Grabber tests (spec 025 Batch F, §6): the adapter methods, the
 * sort/search/filter, the multi-link / multi-post requests, the
 * provider routing, and the executor pool. Pure JVM — the sniffer
 * is real, the prober is a fake; no network is touched.
 */
class GrabberRepositoryTest {

    private val tabId = "tab-a"
    private val pageUrl = "https://example.com/page"

    private fun file(
        url: String,
        filename: String = "clip.mp4",
        sizeBytes: Long? = 1000L,
        durationMs: Long? = 60_000L,
        resolution: String? = "1080p",
        language: String? = "en",
        type: MediaKind = MediaKind.VIDEO,
        selected: Boolean = false,
    ) = RemoteFile(url, filename, sizeBytes, durationMs, resolution, language, type, selected)

    private fun repo(prober: MediaProber? = null): GrabberRepository {
        val sniffer = MediaSniffer(prober = prober)
        return GrabberRepository(sniffer, prober)
    }

    private fun record(url: String) = InterceptedResource(
        url = url,
        method = "GET",
        pageUrl = pageUrl,
        typeHint = ResourceTypeHint.MEDIA,
        isSubdocument = false,
        isMainFrame = false,
        blocked = false,
        rule = null,
        response = null,
    )

    @Test
    fun refreshFromSnifferBuildsListFromCapturedLinks() {
        val sniffer = MediaSniffer()
        sniffer.observeRecord(tabId, record("https://cdn.example.com/a.mp4"))
        sniffer.observeRecord(tabId, record("https://cdn.example.com/b.mp3"))
        val grabber = GrabberRepository(sniffer, null)
        grabber.refreshFromSniffer(tabId)
        val files = grabber.filesFor(tabId)
        assertEquals(2, files.size)
        assertEquals(MediaKind.VIDEO, files[0].type)
        assertEquals(MediaKind.AUDIO, files[1].type)
    }

    @Test
    fun refreshFromSnifferPreservesSelectionAndRenames() {
        val sniffer = MediaSniffer()
        sniffer.observeRecord(tabId, record("https://cdn.example.com/a.mp4"))
        val grabber = GrabberRepository(sniffer, null)
        grabber.refreshFromSniffer(tabId)
        grabber.update(tabId, file("https://cdn.example.com/a.mp4", filename = "renamed.mp4", selected = true))
        grabber.refreshFromSniffer(tabId)
        val files = grabber.filesFor(tabId)
        assertEquals(1, files.size)
        assertEquals("renamed.mp4", files[0].filename)
        assertTrue(files[0].selected)
    }

    @Test
    fun addAllDedupesByUrl() {
        val grabber = repo()
        grabber.addAll(tabId, listOf(file("https://cdn.example.com/a.mp4"), file("https://cdn.example.com/a.mp4")))
        assertEquals(1, grabber.filesFor(tabId).size)
        assertEquals(0, grabber.getExistingIndex(tabId, "https://cdn.example.com/a.mp4"))
        assertEquals(-1, grabber.getExistingIndex(tabId, "https://cdn.example.com/nope.mp4"))
    }

    @Test
    fun selectAllAndSelectedCountAndSize() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", sizeBytes = 1000L),
                file("https://cdn.example.com/b.mp4", sizeBytes = 2000L),
            ),
        )
        grabber.selectAll(tabId, true)
        assertEquals(2, grabber.getSelectedItemCount(tabId))
        assertEquals(3000L, grabber.getSelectedItemSize(tabId))
        assertTrue(grabber.hasLinksForExport(tabId))
        grabber.selectAll(tabId, false)
        assertEquals(0, grabber.getSelectedItemCount(tabId))
        assertFalse(grabber.hasLinksForExport(tabId))
    }

    @Test
    fun setSelectedCountSelectsFirstN() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4"),
                file("https://cdn.example.com/b.mp4"),
                file("https://cdn.example.com/c.mp4"),
            ),
        )
        grabber.setSelectedCount(tabId, 2)
        assertEquals(2, grabber.getSelectedItemCount(tabId))
        assertTrue(grabber.filesFor(tabId)[0].selected)
        assertTrue(grabber.filesFor(tabId)[1].selected)
        assertFalse(grabber.filesFor(tabId)[2].selected)
    }

    @Test
    fun setFullFileNameRenames() {
        val grabber = repo()
        grabber.addAll(tabId, listOf(file("https://cdn.example.com/a.mp4", filename = "a.mp4")))
        grabber.setFullFileName(tabId, "https://cdn.example.com/a.mp4", "renamed.mp4")
        assertEquals("renamed.mp4", grabber.filesFor(tabId)[0].filename)
    }

    @Test
    fun sortListBySizeDesc() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", filename = "a.mp4", sizeBytes = 100L),
                file("https://cdn.example.com/b.mp4", filename = "b.mp4", sizeBytes = 300L),
                file("https://cdn.example.com/c.mp4", filename = "c.mp4", sizeBytes = 200L),
            ),
        )
        grabber.sortList(tabId, GrabberSort.SIZE_DESC)
        assertEquals(listOf("b.mp4", "c.mp4", "a.mp4"), grabber.filesFor(tabId).map { it.filename })
        grabber.sortList(tabId, GrabberSort.NAME_ASC)
        assertEquals(listOf("a.mp4", "b.mp4", "c.mp4"), grabber.filesFor(tabId).map { it.filename })
    }

    @Test
    fun searchMatchesFilenameSubstring() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/cats.mp4", filename = "cats.mp4"),
                file("https://cdn.example.com/dogs.mp4", filename = "dogs.mp4"),
            ),
        )
        assertEquals(1, grabber.search(tabId, "cat").size)
        assertEquals(2, grabber.search(tabId, "").size)
    }

    @Test
    fun searchResolutionAndLanguageTokens() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", filename = "a.mp4", resolution = "1080p", language = "en"),
                file("https://cdn.example.com/b.mp4", filename = "b.mp4", resolution = "720p", language = "fr"),
            ),
        )
        assertEquals(1, grabber.search(tabId, "1080p").size)
        assertEquals(1, grabber.search(tabId, "lang:fr").size)
        assertEquals(0, grabber.search(tabId, "4k").size)
    }

    @Test
    fun search4kTokenMatchesFilenameAndExplicitResolution() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/movie4k.mp4", filename = "movie.4k.mp4", resolution = null, language = null),
                file("https://cdn.example.com/clip2160.mp4", filename = "clip.3840x2160.mp4", resolution = null, language = null),
                file("https://cdn.example.com/plain.mp4", filename = "plain.mp4", resolution = "3840x2160", language = null),
                file("https://cdn.example.com/show.mp4", filename = "show.1080p.mp4", resolution = null, language = null),
            ),
        )
        // The 4K file (filename token), the 3840x2160 file (filename
        // dimensions), and the file whose resolution is stored as
        // 3840x2160 — but not the 1080p file.
        val fourK = grabber.search(tabId, "4k")
        assertEquals(3, fourK.size)
        assertTrue(fourK.any { it.filename == "movie.4k.mp4" })
        assertTrue(fourK.any { it.filename == "clip.3840x2160.mp4" })
        assertTrue(fourK.any { it.filename == "plain.mp4" })
        assertEquals(3, grabber.search(tabId, "4K").size)
        assertEquals(3, grabber.search(tabId, "2160p").size)
        assertEquals(1, grabber.search(tabId, "1080p").size)
    }

    @Test
    fun searchLangTokenMatchesFilename() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/movie.mp4", filename = "movie.en.srt", resolution = null, language = null),
                file("https://cdn.example.com/film.mp4", filename = "film.fr.1080p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/clip.mp4", filename = "clip.eng.720p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/doc.mp4", filename = "doc.german.1080p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/show.mp4", filename = "show.1080p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/it.mp4", filename = "It.2017.1080p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/plain.mp4", filename = "plain.mp4", resolution = null, language = "fr"),
            ),
        )
        // 2-letter, 3-letter (normalised to 639-1), and full-name
        // filename tags all match; a stored language still matches.
        assertEquals(2, grabber.search(tabId, "lang:en").size)
        assertEquals(2, grabber.search(tabId, "lang:fr").size)
        assertEquals(1, grabber.search(tabId, "lang:de").size)
        assertEquals(0, grabber.search(tabId, "lang:es").size)
        // "It" is the title, not an Italian tag (first-token guard).
        assertEquals(0, grabber.search(tabId, "lang:it").size)
    }

    @Test
    fun search720p1080pFilenameFallbackIntact() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", filename = "a.1080p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/b.mp4", filename = "b.720p.mp4", resolution = null, language = null),
                file("https://cdn.example.com/c.mp4", filename = "c.mp4", resolution = null, language = null),
            ),
        )
        assertEquals(1, grabber.search(tabId, "1080p").size)
        assertEquals(1, grabber.search(tabId, "720p").size)
        assertEquals(0, grabber.search(tabId, "4k").size)
        assertEquals(3, grabber.search(tabId, "").size)
    }

    @Test
    fun refreshFromSnifferPopulatesResolutionAndLanguageFromFilename() {
        val sniffer = MediaSniffer()
        sniffer.observeRecord(tabId, record("https://cdn.example.com/movie.2160p.en.mp4"))
        val grabber = GrabberRepository(sniffer, null)
        grabber.refreshFromSniffer(tabId)
        val files = grabber.filesFor(tabId)
        assertEquals(1, files.size)
        assertEquals("2160p", files[0].resolution)
        assertEquals("en", files[0].language)
        assertEquals(1, grabber.search(tabId, "4k").size)
        assertEquals(1, grabber.search(tabId, "lang:en").size)
    }

    @Test
    fun deriveResolutionAndLanguageFromFilename() {
        assertEquals("3840x2160", deriveResolutionFromFilename("movie.4k.mp4"))
        assertEquals("3840x2160", deriveResolutionFromFilename("clip.3840x2160.mp4"))
        assertEquals("1080p", deriveResolutionFromFilename("show.1080p.mp4"))
        assertEquals("3840x2160", deriveResolutionFromFilename("film.UHD.mkv"))
        assertEquals("7680x4320", deriveResolutionFromFilename("film.8k.mkv"))
        assertEquals(null, deriveResolutionFromFilename("show.1080px.mp4"))
        assertEquals(null, deriveResolutionFromFilename("a4k.mp4"))
        assertEquals(null, deriveResolutionFromFilename("plain.mp4"))
        assertEquals("en", deriveLanguageFromFilename("movie.en.srt"))
        assertEquals("en", deriveLanguageFromFilename("clip.eng.720p.mp4"))
        assertEquals("de", deriveLanguageFromFilename("doc.german.1080p.mp4"))
        assertEquals("fr", deriveLanguageFromFilename("film [fr].mp4"))
        assertEquals(null, deriveLanguageFromFilename("It.2017.1080p.mp4"))
        assertEquals(null, deriveLanguageFromFilename("plain.mp4"))
    }

    @Test
    fun filterMatchesSizeBoundsAndNeverExcludesUnknown() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", filename = "a.mp4", sizeBytes = 100L),
                file("https://cdn.example.com/b.mp4", filename = "b.mp4", sizeBytes = 500L),
                file("https://cdn.example.com/c.mp4", filename = "c.mp4", sizeBytes = null),
            ),
        )
        val filtered = grabber.filter(tabId, GrabberFilterInfo(minSizeBytes = 200L, maxSizeBytes = 600L))
        assertEquals(2, filtered.size)
        assertTrue(filtered.any { it.filename == "b.mp4" })
        // Unknown size never excludes a file.
        assertTrue(filtered.any { it.filename == "c.mp4" })
        val bad = GrabberFilterInfo(minSizeBytes = 600L, maxSizeBytes = 200L)
        assertFalse(bad.isFilterOk)
        assertEquals("Minimum size is greater than the maximum size.", bad.errorMessage())
    }

    @Test
    fun exportSelectedJoinsUrls() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", selected = true),
                file("https://cdn.example.com/b.mp4", selected = false),
            ),
        )
        assertEquals("https://cdn.example.com/a.mp4", grabber.exportSelected(tabId))
    }

    @Test
    fun multiLinkRequestsUsePageTitle() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", filename = "a.mp4", selected = true),
                file("https://cdn.example.com/b.mp4", filename = "b.mp4", selected = true),
            ),
        )
        val requests = grabber.multiLinkRequests(
            tabId = tabId,
            pageUrl = pageUrl,
            pageTitle = "My Post",
            parts = 8,
            speedLimitBps = 1_000_000L,
            advanceMethod = AdvanceMethod.NORMAL,
            usePageTitle = true,
            referrer = pageUrl,
            userAgent = null,
            incognito = false,
        )
        assertEquals(2, requests.size)
        assertEquals("My Post - 1.mp4", requests[0].fileNameOverride)
        assertEquals("My Post - 2.mp4", requests[1].fileNameOverride)
        assertEquals(8, requests[0].requestedConnections)
        assertEquals(1_000_000L, requests[0].speedLimitBytesPerSec)
        assertTrue(requests[0].startNow)
        assertFalse(requests[0].sequential)
    }

    @Test
    fun multiLinkSingleConnectionIsSequentialAndLaterIsPaused() {
        val grabber = repo()
        grabber.addAll(tabId, listOf(file("https://cdn.example.com/a.mp4", selected = true)))
        val single = grabber.multiLinkRequests(
            tabId, pageUrl, "T", 1, null, AdvanceMethod.SINGLE_CONNECTION, false, null, null, false,
        )
        assertTrue(single[0].sequential)
        assertTrue(single[0].startNow)
        val later = grabber.multiLinkRequests(
            tabId, pageUrl, "T", 1, null, AdvanceMethod.LATER, false, null, null, false,
        )
        assertFalse(later[0].startNow)
    }

    @Test
    fun multiPostRequestsSkipAlreadyDownloadedAndHonorWifiOnly() {
        val grabber = repo()
        grabber.addAll(
            tabId,
            listOf(
                file("https://cdn.example.com/a.mp4", filename = "a.mp4", selected = true),
                file("https://cdn.example.com/b.mp4", filename = "b.mp4", selected = true),
            ),
        )
        val requests = grabber.multiPostRequests(
            tabId = tabId,
            pageUrl = pageUrl,
            postTitle = "Post",
            parts = 4,
            speedLimitBps = null,
            advanceMethod = AdvanceMethod.NORMAL,
            wifiOnly = true,
            isAlreadyDownloaded = { it == "https://cdn.example.com/a.mp4" },
            referrer = pageUrl,
            userAgent = null,
            incognito = false,
        )
        assertEquals(1, requests.size)
        assertEquals("https://cdn.example.com/b.mp4", requests[0].url)
        assertEquals("Post.mp4", requests[0].fileNameOverride)
        assertTrue(requests[0].wifiOnly)
    }

    @Test
    fun getProviderLinkTypeRoutesFacebookMegaAndPlaylist() {
        val grabber = repo()
        val fb = "https://www." + GrabberRepository.FACEBOOK_HOST + "/watch/video"
        val mega = "https://" + GrabberRepository.MEGA_HOST + "/file/abc"
        assertEquals(ProviderLinkType.FACEBOOK, grabber.getProviderLinkType(fb))
        assertEquals(ProviderLinkType.MEGA, grabber.getProviderLinkType(mega))
        assertEquals(
            ProviderLinkType.PLAYLIST,
            grabber.getProviderLinkType("https://cdn.example.com/stream.m3u8"),
        )
        assertEquals(
            ProviderLinkType.GENERIC_VIDEO,
            grabber.getProviderLinkType("https://cdn.example.com/clip.mp4"),
        )
        assertEquals(
            ProviderLinkType.DIRECT,
            grabber.getProviderLinkType("https://example.com/file.zip"),
        )
    }

    @Test
    fun getUrlLevelBasedOnLevelClamps() {
        val grabber = repo()
        assertEquals(2, grabber.getUrlLevelBasedOnLevel("https://example.com/a/b/c.mp4", 2))
        assertEquals(1, grabber.getUrlLevelBasedOnLevel("https://example.com/a.mp4", 3))
        assertEquals(0, grabber.getUrlLevelBasedOnLevel("https://example.com/", 3))
    }

    @Test
    fun isValidContentTypeChecks() {
        val grabber = repo()
        assertTrue(grabber.isValidContentType(ContentTypeId.VIDEO, "video/mp4"))
        assertFalse(grabber.isValidContentType(ContentTypeId.VIDEO, "audio/mpeg"))
        assertTrue(grabber.isValidContentType(ContentTypeId.AUDIO, "audio/mpeg"))
        assertTrue(grabber.isValidContentType(ContentTypeId.PLAYLIST, "application/vnd.apple.mpegurl"))
        assertTrue(grabber.isValidContentType(ContentTypeId.FILE, "application/zip"))
        assertTrue(grabber.isValidContentType(ContentTypeId.ANY, "text/html"))
        assertFalse(grabber.isValidContentType(99, "video/mp4"))
    }

    @Test
    fun sortMenuMappingRoundTrips() {
        val grabber = repo()
        for (sort in GrabberSort.entries) {
            val menuId = grabber.getSortMenuIdFromId(sort.ordinal)
            assertEquals(sort.ordinal, grabber.getSortIdFromMenuId(menuId))
        }
    }

    @Test
    fun executeGrabTaskAndFinishGrabIfIdle() {
        val grabber = repo()
        val latch = CountDownLatch(1)
        grabber.executeGrabTask(1) {
            Thread.sleep(50)
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        val done = CountDownLatch(1)
        grabber.finishGrabIfIdle { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun refreshLinksReProbesUnprobed() = runBlocking {
        val probeClient = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult =
                ProbeResult(
                    finalUrl = url,
                    redirectTrail = emptyList(),
                    totalBytes = 42_000L,
                    rangeSupported = true,
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    fileName = "clip.mp4",
                    mimeType = "video/mp4",
                    isTrap = false,
                    failureReason = null,
                )
        }
        val prober = MediaProber(probeClient)
        val grabber = repo(prober)
        grabber.refreshLinks(tabId, pageUrl, listOf(record("https://cdn.example.com/clip.mp4")))
        val files = grabber.filesFor(tabId)
        assertEquals(1, files.size)
        assertEquals(42_000L, files[0].sizeBytes)
    }
}
