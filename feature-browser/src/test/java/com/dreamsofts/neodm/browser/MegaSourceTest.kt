package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MEGA-source tests (spec 025 Batch G1, UX-27 / OQ-4): the separate
 * source module over already-captured links — no MEGA API, no login
 * flow, no scraping. Pure JVM.
 */
class MegaSourceTest {

    private val megaHost = MegaSource.MEGA_HOST

    private fun link(url: String, pageUrl: String = "", filename: String? = null) =
        CapturedLink(
            url = url,
            pageUrl = pageUrl,
            kind = MediaKind.FILE,
            mimeType = null,
            sizeBytes = null,
            filename = filename,
            origin = CaptureOrigin.INTERCEPT,
        )

    @Test
    fun isMegaPageMatchesHostAndSubdomains() {
        assertTrue(MegaSource.isMegaPage("https://$megaHost/file/abc#key"))
        assertTrue(MegaSource.isMegaPage("https://eu.$megaHost/folder/abc#key"))
        assertFalse(MegaSource.isMegaPage("https://example.com/file/abc"))
        assertFalse(MegaSource.isMegaPage("https://not$megaHost.evil.com/"))
    }

    @Test
    fun fileAndFolderUrlsDistinguished() {
        assertTrue(MegaSource.isMegaFileUrl("https://$megaHost/file/abc123#key"))
        assertFalse(MegaSource.isMegaFileUrl("https://$megaHost/folder/abc123#key"))
        assertTrue(MegaSource.isMegaFolderUrl("https://$megaHost/folder/abc123#key"))
        assertFalse(MegaSource.isMegaFolderUrl("https://$megaHost/file/abc123#key"))
    }

    @Test
    fun extractLinksPopulatesResolutionAndLanguageFromFilename() {
        val page = "https://$megaHost/folder/abc#key"
        val links = MegaSource.extractLinks(
            capturedLinks = listOf(
                link("https://$megaHost/file/f1#k1", pageUrl = page, filename = "movie.4k.fr.mp4"),
            ),
            pageUrl = page,
            pageTitle = null,
        )
        assertEquals(1, links.size)
        assertEquals("3840x2160", links[0].resolution)
        assertEquals("fr", links[0].language)
    }

    @Test
    fun extractLinksReturnsFileAndFolderLinks() {
        val page = "https://$megaHost/folder/abc#key"
        val links = MegaSource.extractLinks(
            capturedLinks = listOf(
                link("https://$megaHost/file/f1#k1", pageUrl = page),
                link("https://$megaHost/folder/f2#k2", pageUrl = page),
                link("https://example.com/other.mp4", pageUrl = page),
            ),
            pageUrl = page,
            pageTitle = "Shared folder",
        )
        assertEquals(2, links.size)
        assertTrue(links.any { it.url.contains("/file/") })
        assertTrue(links.any { it.url.contains("/folder/") })
    }

    @Test
    fun extractLinksSkipsAlreadyDownloaded() {
        val page = "https://$megaHost/file/abc#key"
        val links = MegaSource.extractLinks(
            capturedLinks = listOf(link("https://$megaHost/file/abc#key", pageUrl = page)),
            pageUrl = page,
            pageTitle = null,
            isAlreadyDownloaded = { true },
        )
        assertTrue(links.isEmpty())
    }

    @Test
    fun extractLinksUsesCapturedFilenameFirst() {
        val page = "https://$megaHost/file/abc#key"
        val links = MegaSource.extractLinks(
            capturedLinks = listOf(
                link("https://$megaHost/file/abc#key", pageUrl = page, filename = "report.pdf"),
            ),
            pageUrl = page,
            pageTitle = "Something else",
        )
        assertEquals("report.pdf", links.single().filename)
    }

    @Test
    fun tokenStoreTrimsAndClears() {
        val store = InMemoryMegaTokenStore()
        kotlinx.coroutines.runBlocking {
            assertEquals(null, store.token())
            store.setToken("  token-123  ")
            assertEquals("token-123", store.token())
            store.setToken("   ")
            assertEquals(null, store.token())
        }
    }
}
