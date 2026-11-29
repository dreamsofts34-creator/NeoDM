package com.dreamsofts.neodm

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.RefreshedLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Composite routing tests (Phase 4.4, T054; FR-483, contracts §4.6).
 * Pure JVM — fake implementors, no WebView, no engine.
 */
class CompositeLinkRefresherTest {

    private val fresh = RefreshedLink(
        url = "https://cdn.example.com/fresh/film.mp4",
        fileName = "film.mp4",
        totalBytes = 100L,
        etag = null,
    )

    private fun fake(returning: RefreshedLink?): LinkRefresher =
        LinkRefresher { returning }

    private fun row(sourceType: SourceType, referrer: String? = null) =
        DownloadEntity(
            url = "https://example.com/old",
            fileName = "film.mp4",
            partPath = "",
            sourceType = sourceType,
            referrer = referrer,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        )

    @Test
    fun browserRowRoutesToBrowser() = runBlocking {
        val composite = CompositeLinkRefresher(browser = fake(fresh), extractor = fake(null))
        assertEquals(fresh, composite.refresh(row(SourceType.BROWSER)))
    }

    @Test
    fun extractorRowRoutesToExtractor() = runBlocking {
        val composite = CompositeLinkRefresher(browser = fake(null), extractor = fake(fresh))
        assertEquals(fresh, composite.refresh(row(SourceType.EXTRACTOR)))
    }

    @Test
    fun directRowWithReferrerRoutesToBrowser() = runBlocking {
        val composite = CompositeLinkRefresher(browser = fake(fresh), extractor = fake(null))
        assertEquals(fresh, composite.refresh(row(SourceType.DIRECT, referrer = "https://example.com/page")))
    }

    @Test
    fun directRowWithoutReferrerReturnsNull() = runBlocking {
        val composite = CompositeLinkRefresher(browser = fake(fresh), extractor = fake(null))
        assertNull(composite.refresh(row(SourceType.DIRECT, referrer = null)))
    }

    @Test
    fun nullImplementorReturnsNullInsteadOfCrashing() = runBlocking {
        // Extractor slot stays null until Phase 5 T133 (D-4B-6).
        val composite = CompositeLinkRefresher(browser = fake(fresh), extractor = null)
        assertNull(composite.refresh(row(SourceType.EXTRACTOR)))
        val empty = CompositeLinkRefresher(browser = null, extractor = null)
        assertNull(empty.refresh(row(SourceType.BROWSER)))
    }
}
