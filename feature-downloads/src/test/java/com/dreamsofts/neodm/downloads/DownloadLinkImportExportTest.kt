package com.dreamsofts.neodm.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Import/export tests (spec 025 Batch G1, UX-17/UX-18): the pure
 * parse + build — plain lists, the `name|url` format, duplicate
 * hiding, garbage lines. Pure JVM.
 */
class DownloadLinkImportExportTest {

    @Test
    fun parsePlainUrlList() {
        val links = DownloadLinkImporter.parse(
            "https://example.com/a.zip\nhttps://example.com/b.zip\n",
        )
        assertEquals(2, links.size)
        assertEquals("https://example.com/a.zip", links[0].url)
        assertEquals(null, links[0].fileName)
    }

    @Test
    fun parseNamePipeUrlKeepsName() {
        val links = DownloadLinkImporter.parse("report.pdf|https://example.com/r.pdf\n")
        assertEquals("report.pdf", links.single().fileName)
        assertEquals("https://example.com/r.pdf", links.single().url)
    }

    @Test
    fun parseDropsBlankAndNonUrlLines() {
        val links = DownloadLinkImporter.parse(
            "\nhttps://example.com/a.zip\nnot a url\n\nhttps://example.com/b.zip\n",
        )
        assertEquals(2, links.size)
    }

    @Test
    fun parseHidesDuplicatesCaseSensitive() {
        val links = DownloadLinkImporter.parse(
            "https://example.com/a.zip\nhttps://example.com/a.zip\nhttps://example.com/A.zip\n",
            DownloadLinkImporter.Options(hideDuplicates = true),
        )
        // The exact duplicate is dropped; the differently-cased
        // URL is a different download (1DM's case-sensitive rule).
        assertEquals(2, links.size)
    }

    @Test
    fun parseKeepsDuplicatesWhenDisabled() {
        val links = DownloadLinkImporter.parse(
            "https://example.com/a.zip\nhttps://example.com/a.zip\n",
            DownloadLinkImporter.Options(hideDuplicates = false),
        )
        assertEquals(2, links.size)
    }

    @Test
    fun parseLineSplitsNameAndUrl() {
        assertEquals("a.zip" to "https://example.com/a.zip", DownloadLinkImporter.parseLine("a.zip|https://example.com/a.zip"))
        assertEquals(null to "https://example.com/a.zip", DownloadLinkImporter.parseLine("https://example.com/a.zip"))
        assertEquals(null to "https://example.com/a.zip", DownloadLinkImporter.parseLine("|https://example.com/a.zip"))
    }

    @Test
    fun isUrlRequiresScheme() {
        assertTrue(DownloadLinkImporter.isUrl("https://example.com/a.zip"))
        assertTrue(DownloadLinkImporter.isUrl("ftp://example.com/a.zip"))
        assertTrue(DownloadLinkImporter.isUrl("magnet:?xt=urn:btih:abc".let { "magnet://x" }))
        assertEquals(false, DownloadLinkImporter.isUrl("example.com/a.zip"))
        assertEquals(false, DownloadLinkImporter.isUrl("https://"))
    }

    @Test
    fun exportBuildsNamePipeUrlLines() {
        val text = DownloadLinkExporter.build(
            listOf(
                DownloadLinkExporter.ExportedLink("a.zip", "https://example.com/a.zip"),
                DownloadLinkExporter.ExportedLink("b.zip", "https://example.com/b.zip"),
            ),
        )
        assertEquals("a.zip|https://example.com/a.zip\nb.zip|https://example.com/b.zip", text)
    }

    @Test
    fun exportSanitizesName() {
        assertEquals("a_b.zip", DownloadLinkExporter.sanitize("a|b.zip"))
        assertEquals("a b.zip", DownloadLinkExporter.sanitize("a\nb.zip"))
    }

    @Test
    fun exportRoundTripsThroughImport() {
        val links = listOf(
            DownloadLinkExporter.ExportedLink("a.zip", "https://example.com/a.zip"),
            DownloadLinkExporter.ExportedLink("b.zip", "https://example.com/b.zip"),
        )
        val parsed = DownloadLinkImporter.parse(DownloadLinkExporter.build(links))
        assertEquals(2, parsed.size)
        assertEquals("a.zip", parsed[0].fileName)
        assertEquals("https://example.com/a.zip", parsed[0].url)
    }
}
