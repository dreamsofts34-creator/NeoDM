package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.extractor.sites.ArchiveOrgExtractor
import com.dreamsofts.neodm.extractor.sites.FramatubeExtractor
import com.dreamsofts.neodm.extractor.sites.SiteExtractors
import com.dreamsofts.neodm.extractor.sites.WikimediaCommonsExtractor
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Site-extractor framework contract tests (Phase 5.6, T136/T140,
 * FR-539–FR-545, SC-5.6): registration by URL pattern, one extractor
 * per site, the isolation rule (a simulated site change breaks only
 * its extractor's tests), and the architecture rule that no site
 * extractor special-cases the engine (no site host string in
 * `:core-engine`).
 *
 * Written first, per the per-story rule; executed once in the Phase 5
 * verification gate. Fixtures are synthetic JSON modelled on the
 * sites' documented public-API shapes — no copied real content.
 */
class SiteExtractorTest {

    // -- Fake fetch seam -------------------------------------------------

    private class MapFetcher(
        private val responses: Map<String, String>,
    ) : ManifestFetcher {
        val requested = mutableListOf<String>()

        override suspend fun fetchText(
            url: String,
            context: ExtractContext,
        ): FetchResult {
            requested += url
            val text = responses[url] ?: return FetchResult.Err("no fixture for $url")
            return FetchResult.Ok(text)
        }
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("sites/$name")) {
            "missing fixture sites/$name"
        }.bufferedReader().use { it.readText() }

    private val archiveFetcher
        get() = MapFetcher(
            mapOf(
                "https://archive.org/metadata/neodm-test-video" to
                    fixture("archive-metadata.json"),
                "https://archive.org/metadata/neodm-test-book" to
                    fixture("archive-metadata-no-video.json"),
            ),
        )

    private val wikimediaFetcher
        get() = MapFetcher(
            mapOf(
                "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
                    "&prop=imageinfo&iiprop=url%7Csize%7Cmime" +
                    "&titles=File%3ANeodmTest.webm" to
                    fixture("wikimedia-imageinfo.json"),
                "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
                    "&prop=imageinfo&iiprop=url%7Csize%7Cmime" +
                    "&titles=File%3ANoSuch.webm" to
                    fixture("wikimedia-missing.json"),
            ),
        )

    private val framatubeFetcher
        get() = MapFetcher(
            mapOf(
                "https://framatube.org/api/v1/videos/11111111-2222-3333-4444-555555555555" to
                    fixture("framatube-video.json"),
            ),
        )

    private val context = ExtractContext()

    // -- Archive.org ------------------------------------------------------

    @Test
    fun `archive details page extracts video streams`() = runTest {
        val fetcher = archiveFetcher
        val result = ArchiveOrgExtractor(fetcher)
            .extract("https://archive.org/details/neodm-test-video", context)
        assertTrue(result is ExtractResult.Success)
        val success = result as ExtractResult.Success
        assertEquals("NeoDM Test Reel", success.title)
        // The original mp4 + the derivative 512kb mp4; the thumbnail
        // and the files.xml are not video and are not listed.
        assertEquals(2, success.streams.size)
        val first = success.streams[0]
        assertEquals(StreamKind.PROGRESSIVE, first.kind)
        assertEquals(
            "https://archive.org/download/neodm-test-video/neodm-test-video.mp4",
            first.url,
        )
        assertEquals("h.264", first.qualityLabel)
        assertEquals("video/mp4", first.mimeType)
        assertEquals(
            listOf("https://archive.org/metadata/neodm-test-video"),
            fetcher.requested,
        )
    }

    @Test
    fun `archive download page url also extracts`() = runTest {
        val result = ArchiveOrgExtractor(archiveFetcher).extract(
            "https://archive.org/download/neodm-test-video/neodm-test-video.mp4",
            context,
        )
        assertTrue(result is ExtractResult.Success)
        assertEquals("NeoDM Test Reel", (result as ExtractResult.Success).title)
    }

    @Test
    fun `archive item without video returns an error`() = runTest {
        val result = ArchiveOrgExtractor(archiveFetcher).extract(
            "https://archive.org/details/neodm-test-book",
            context,
        )
        assertTrue(result is ExtractResult.Error)
        assertTrue((result as ExtractResult.Error).reason.contains("no video"))
    }

    @Test
    fun `archive fetch failure returns an error`() = runTest {
        val result = ArchiveOrgExtractor(MapFetcher(emptyMap())).extract(
            "https://archive.org/details/neodm-test-video",
            context,
        )
        assertTrue(result is ExtractResult.Error)
    }

    @Test
    fun `archive extractor supports only archive urls`() {
        val extractor = ArchiveOrgExtractor(archiveFetcher)
        assertTrue(extractor.supports("https://archive.org/details/neodm-test-video"))
        assertTrue(
            extractor.supports("https://archive.org/download/neodm-test-video/x.mp4"),
        )
        assertFalse(extractor.supports("https://example.com/details/neodm-test-video"))
        assertFalse(extractor.supports("https://framatube.org/w/abc"))
        assertFalse(
            extractor.supports("https://commons.wikimedia.org/wiki/File:X.webm"),
        )
        assertFalse(extractor.supports("not a url"))
        assertFalse(extractor.supports("https://archive.org/"))
    }

    // -- Wikimedia Commons -------------------------------------------------

    @Test
    fun `wikimedia file page extracts one stream`() = runTest {
        val fetcher = wikimediaFetcher
        val result = WikimediaCommonsExtractor(fetcher).extract(
            "https://commons.wikimedia.org/wiki/File:NeodmTest.webm",
            context,
        )
        assertTrue(result is ExtractResult.Success)
        val success = result as ExtractResult.Success
        assertEquals("NeodmTest.webm", success.title)
        assertEquals(1, success.streams.size)
        val stream = success.streams[0]
        assertEquals(StreamKind.PROGRESSIVE, stream.kind)
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/4/42/NeodmTest.webm",
            stream.url,
        )
        assertEquals("video/webm", stream.mimeType)
        assertEquals(
            listOf(
                "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
                    "&prop=imageinfo&iiprop=url%7Csize%7Cmime" +
                    "&titles=File%3ANeodmTest.webm",
            ),
            fetcher.requested,
        )
    }

    @Test
    fun `wikimedia missing file returns an error`() = runTest {
        val result = WikimediaCommonsExtractor(wikimediaFetcher).extract(
            "https://commons.wikimedia.org/wiki/File:NoSuch.webm",
            context,
        )
        assertTrue(result is ExtractResult.Error)
    }

    @Test
    fun `wikimedia extractor supports only file pages`() {
        val extractor = WikimediaCommonsExtractor(wikimediaFetcher)
        assertTrue(
            extractor.supports("https://commons.wikimedia.org/wiki/File:NeodmTest.webm"),
        )
        assertFalse(extractor.supports("https://commons.wikimedia.org/wiki/Main_Page"))
        assertFalse(extractor.supports("https://en.wikipedia.org/wiki/File:X.webm"))
        assertFalse(extractor.supports("https://archive.org/details/x"))
    }

    // -- Framatube ----------------------------------------------------------

    @Test
    fun `framatube watch page extracts streams and hls manifest`() = runTest {
        val fetcher = framatubeFetcher
        val result = FramatubeExtractor(fetcher).extract(
            "https://framatube.org/w/11111111-2222-3333-4444-555555555555",
            context,
        )
        assertTrue(result is ExtractResult.Success)
        val success = result as ExtractResult.Success
        assertEquals("Framatube Test Clip", success.title)
        assertEquals(2, success.streams.size)
        assertEquals("1080p", success.streams[0].qualityLabel)
        assertEquals(StreamKind.PROGRESSIVE, success.streams[0].kind)
        assertEquals("720p", success.streams[1].qualityLabel)
        assertEquals(1, success.manifests.size)
        assertEquals(ManifestKind.HLS, success.manifests[0].kind)
        assertEquals(
            "https://framatube.org/static/streaming-playlists/hls/" +
                "11111111-2222-3333-4444-555555555555/master.m3u8",
            success.manifests[0].url,
        )
        assertEquals(
            listOf(
                "https://framatube.org/api/v1/videos/" +
                    "11111111-2222-3333-4444-555555555555",
            ),
            fetcher.requested,
        )
    }

    @Test
    fun `framatube legacy watch url also extracts`() = runTest {
        val result = FramatubeExtractor(framatubeFetcher).extract(
            "https://framatube.org/videos/watch/11111111-2222-3333-4444-555555555555",
            context,
        )
        assertTrue(result is ExtractResult.Success)
        assertEquals("Framatube Test Clip", (result as ExtractResult.Success).title)
    }

    @Test
    fun `framatube api change returns an error`() = runTest {
        // The v2 fixture renames `files` to `mediaFiles` — the shape
        // the current parser does not know. This is the simulated site
        // change the isolation rule and the maintenance drill use.
        val fetcher = MapFetcher(
            mapOf(
                "https://framatube.org/api/v1/videos/11111111-2222-3333-4444-555555555555" to
                    fixture("framatube-video-v2.json"),
            ),
        )
        val result = FramatubeExtractor(fetcher).extract(
            "https://framatube.org/w/11111111-2222-3333-4444-555555555555",
            context,
        )
        assertTrue(result is ExtractResult.Error)
    }

    @Test
    fun `framatube extractor supports only framatube watch urls`() {
        val extractor = FramatubeExtractor(framatubeFetcher)
        assertTrue(
            extractor.supports("https://framatube.org/w/11111111-2222-3333-4444-555555555555"),
        )
        assertTrue(
            extractor.supports(
                "https://framatube.org/videos/watch/11111111-2222-3333-4444-555555555555",
            ),
        )
        assertFalse(extractor.supports("https://framatube.org/videos/list"))
        assertFalse(extractor.supports("https://framatube.org/"))
        assertFalse(extractor.supports("https://other-tube.example/w/abc"))
        assertFalse(extractor.supports("https://archive.org/details/x"))
    }

    // -- Registry: one extractor per site, dispatched by URL ---------------

    @Test
    fun `site extractors register by url pattern and dispatch per site`() = runTest {
        val fetcher = MapFetcher(
            mapOf(
                "https://archive.org/metadata/neodm-test-video" to
                    fixture("archive-metadata.json"),
                "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
                    "&prop=imageinfo&iiprop=url%7Csize%7Cmime" +
                    "&titles=File%3ANeodmTest.webm" to
                    fixture("wikimedia-imageinfo.json"),
                "https://framatube.org/api/v1/videos/11111111-2222-3333-4444-555555555555" to
                    fixture("framatube-video.json"),
            ),
        )
        val extractors = SiteExtractors.all(fetcher)
        assertEquals(3, extractors.size)
        val registry = ExtractorRegistry()
        // Site extractors first, generic fallback after them — the
        // registry picks the first match, so a site URL must reach its
        // site extractor and never fall through to the generic one.
        extractors.forEach { registry.register(it) }
        registry.register(GenericManifestExtractor(fetcher))
        val archive = registry.extract(
            "https://archive.org/details/neodm-test-video",
            context,
        ) as ExtractResult.Success
        assertEquals("NeoDM Test Reel", archive.title)
        val wiki = registry.extract(
            "https://commons.wikimedia.org/wiki/File:NeodmTest.webm",
            context,
        ) as ExtractResult.Success
        assertEquals("NeodmTest.webm", wiki.title)
        val frama = registry.extract(
            "https://framatube.org/w/11111111-2222-3333-4444-555555555555",
            context,
        ) as ExtractResult.Success
        assertEquals("Framatube Test Clip", frama.title)
    }

    // -- Isolation rule (FR-542) ---------------------------------------------

    @Test
    fun `a site change breaks only its own extractor`() = runTest {
        // Only framatube's fixture is the changed (v2) shape; the
        // other two sites keep their known-good fixtures.
        val fetcher = MapFetcher(
            mapOf(
                "https://archive.org/metadata/neodm-test-video" to
                    fixture("archive-metadata.json"),
                "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
                    "&prop=imageinfo&iiprop=url%7Csize%7Cmime" +
                    "&titles=File%3ANeodmTest.webm" to
                    fixture("wikimedia-imageinfo.json"),
                "https://framatube.org/api/v1/videos/11111111-2222-3333-4444-555555555555" to
                    fixture("framatube-video-v2.json"),
            ),
        )
        val archive = ArchiveOrgExtractor(fetcher).extract(
            "https://archive.org/details/neodm-test-video",
            context,
        )
        val wiki = WikimediaCommonsExtractor(fetcher).extract(
            "https://commons.wikimedia.org/wiki/File:NeodmTest.webm",
            context,
        )
        val frama = FramatubeExtractor(fetcher).extract(
            "https://framatube.org/w/11111111-2222-3333-4444-555555555555",
            context,
        )
        assertTrue("archive must still succeed", archive is ExtractResult.Success)
        assertTrue("wikimedia must still succeed", wiki is ExtractResult.Success)
        assertTrue("framatube must fail on the changed shape", frama is ExtractResult.Error)
    }

    // -- Architecture rule (FR-545, T140) ------------------------------------

    @Test
    fun `no site host string appears in core-engine sources`() {
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException(
                "Project root (settings.gradle.kts) not found above user.dir",
            )
        val tree = File(projectRoot, "core-engine/src")
        require(tree.isDirectory) { "Missing source tree: $tree" }
        // A site extractor never special-cases the engine: no per-site
        // branch, no site host string, inside :core-engine (FR-545).
        val hosts = listOf("archive.org", "commons.wikimedia.org", "framatube.org")
        val offending = mutableListOf<String>()
        tree.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "kts") }
            .forEach { file ->
                val text = file.readText()
                for (host in hosts) {
                    if (host in text) {
                        offending.add("${file.relativeTo(projectRoot)} contains '$host'")
                    }
                }
            }
        assertTrue(
            "Site host strings found in :core-engine:\n" + offending.joinToString("\n"),
            offending.isEmpty(),
        )
    }
}
