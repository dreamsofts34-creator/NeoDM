package com.dreamsofts.neodm.fulguris.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the forked URL utilities (spec 019): the omnibox
 * resolver, the download filename guessing and the extension-mismatch
 * check the download listener relies on.
 */
@RunWith(RobolectricTestRunner::class)
class UrlUtilsTest {

    private val searchUrl = "https://www.google.com/search?q=%s"

    @Test
    fun `full URL passes through unchanged`() {
        val (url, isSearch) = smartUrlFilter("https://example.com/path", true, searchUrl)
        assertEquals("https://example.com/path", url)
        assertFalse(isSearch)
    }

    @Test
    fun `scheme is lowercased`() {
        val (url, isSearch) = smartUrlFilter("HTTP://example.com", true, searchUrl)
        assertEquals("http://example.com", url)
        assertFalse(isSearch)
    }

    @Test
    fun `bare domain becomes an http URL`() {
        val (url, isSearch) = smartUrlFilter("example.com", true, searchUrl)
        // URLUtil.guessUrl appends a trailing slash for a bare host.
        assertEquals("http://example.com/", url)
        assertFalse(isSearch)
    }

    @Test
    fun `free text becomes a search`() {
        val (url, isSearch) = smartUrlFilter("kotlin coroutines", true, searchUrl)
        assertTrue(isSearch)
        assertTrue(url.startsWith("https://www.google.com/search?q="))
        assertTrue(url.contains("kotlin"))
    }

    @Test
    fun `search disabled returns empty for free text`() {
        val (url, isSearch) = smartUrlFilter("kotlin coroutines", false, searchUrl)
        assertEquals("", url)
        assertFalse(isSearch)
    }

    @Test
    fun `guessFileName prefers content-disposition`() {
        assertEquals(
            "report.pdf",
            guessFileName(
                "https://example.com/dl",
                "attachment; filename=\"report.pdf\"",
                "application/pdf",
                null
            )
        )
    }

    @Test
    fun `guessFileName falls back to URL basename`() {
        assertEquals(
            "archive.zip",
            guessFileName("https://example.com/files/archive.zip", null, "application/zip", null)
        )
    }

    @Test
    fun `guessFileName adds extension from MIME type`() {
        assertEquals(
            "photo.png",
            guessFileName("https://example.com/photo", null, "image/png", null)
        )
    }

    @Test
    fun `guessFileNameWithoutExtensionChange keeps the original extension`() {
        // The MIME type says png but the name says .jpg: the no-change
        // variant keeps .jpg so the mismatch check can see it.
        assertEquals(
            "photo.jpg",
            guessFileNameWithoutExtensionChange(
                "https://example.com/photo.jpg",
                null,
                "image/png",
                null
            )
        )
    }

    @Test
    fun `extension mismatch is detected and corrected`() {
        val (mismatch, corrected) = hasExtensionMismatch("file.pdf", "image/png")
        assertTrue(mismatch)
        assertEquals("file.png", corrected)
    }

    @Test
    fun `matching extension has no mismatch`() {
        val (mismatch, corrected) = hasExtensionMismatch("file.pdf", "application/pdf")
        assertFalse(mismatch)
        assertNull(corrected)
    }

    @Test
    fun `null MIME type has no mismatch`() {
        assertEquals(Pair(false, null), hasExtensionMismatch("file.pdf", null))
    }

    @Test
    fun `filename without extension has no mismatch`() {
        assertEquals(Pair(false, null), hasExtensionMismatch("README", "text/plain"))
    }

    @Test
    fun `sanitizeMimeType strips parameters`() {
        assertEquals("application/pdf", sanitizeMimeType("application/pdf; qs=0.001"))
        assertEquals("text/html", sanitizeMimeType("text/html"))
        assertNull(sanitizeMimeType(null))
    }

    @Test
    fun `special URLs are recognised`() {
        assertTrue("fulguris://home".isSpecialUrl())
        assertTrue("about:blank".isSpecialUrl())
        assertFalse("https://example.com".isSpecialUrl())
        assertTrue("fulguris://home".isHomeUri())
        assertTrue("fulguris://incognito".isIncognitoUri())
        assertTrue("fulguris://history".isHistoryUri())
        assertFalse("fulguris://home".isHistoryUri())
    }
}
