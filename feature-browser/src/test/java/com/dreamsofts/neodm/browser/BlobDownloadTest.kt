package com.dreamsofts.neodm.browser

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 4.2 (T028): `blob:` / `data:` classification + POST-form
 * detection. Pure classification — no WebView, no JS — so it runs on
 * the JVM. WebView behaviour (the JS bridge reading a blob) is proven
 * on-device only (Phase 8.2).
 */
class BlobDownloadTest {

    @Test
    fun `blob URL is extractable`() {
        assertEquals(
            BlobOutcome.Extractable,
            BlobDownloadClassifier.classify("blob:https://example.com/abc-123", "GET", null),
        )
    }

    @Test
    fun `data URL with a non-HTML type is extractable`() {
        assertEquals(
            BlobOutcome.Extractable,
            BlobDownloadClassifier.classify(
                "data:application/pdf;base64,JVBERi0=",
                "GET",
                "application/pdf",
            ),
        )
    }

    @Test
    fun `data URL with text-html is not extractable`() {
        val outcome = BlobDownloadClassifier.classify(
            "data:text/html;base64,PGh0bWw+",
            "GET",
            "text/html",
        )
        assertTrue(outcome is BlobOutcome.NotExtractable)
        assertTrue((outcome as BlobOutcome.NotExtractable).reason.isNotBlank())
    }

    @Test
    fun `malformed data URL without a comma is not extractable`() {
        val outcome = BlobDownloadClassifier.classify("data:application/pdf", "GET", null)
        assertTrue(outcome is BlobOutcome.NotExtractable)
    }

    @Test
    fun `POST method is a post form regardless of URL`() {
        assertEquals(
            BlobOutcome.PostForm,
            BlobDownloadClassifier.classify("https://example.com/file.zip", "POST", null),
        )
        assertEquals(
            BlobOutcome.PostForm,
            BlobDownloadClassifier.classify("blob:https://example.com/abc", "post", null),
        )
    }

    @Test
    fun `a normal GET is not a blob case`() {
        assertEquals(
            BlobOutcome.NotBlob,
            BlobDownloadClassifier.classify("https://example.com/file.zip", "GET", null),
        )
    }

    @Test
    fun `handle decodes a base64 data URL directly`() = runBlocking {
        val handler = BlobDownload(extractBytes = { null })
        val result = handler.handle(
            url = "data:text/plain;base64,aGVsbG8=",
            method = "GET",
            contentType = "text/plain",
            fileName = "hello.txt",
        )
        assertTrue(result is BlobHandleResult.BytesReady)
        val ready = result as BlobHandleResult.BytesReady
        assertEquals("hello", String(ready.bytes, Charsets.UTF_8))
        assertEquals("hello.txt", ready.fileName)
    }

    @Test
    fun `handle returns bytes when the page cooperates on a blob URL`() = runBlocking {
        val handler = BlobDownload(extractBytes = { "blob-bytes".toByteArray(Charsets.UTF_8) })
        val result = handler.handle(
            url = "blob:https://example.com/abc-123",
            method = "GET",
            contentType = "video/mp4",
            fileName = "clip.mp4",
        )
        assertTrue(result is BlobHandleResult.BytesReady)
        assertEquals("clip.mp4", (result as BlobHandleResult.BytesReady).fileName)
    }

    @Test
    fun `handle reports not supported when the page does not cooperate`() = runBlocking {
        val handler = BlobDownload(extractBytes = { null })
        val result = handler.handle(
            url = "blob:https://example.com/abc-123",
            method = "GET",
            contentType = "video/mp4",
            fileName = "clip.mp4",
        )
        assertTrue(result is BlobHandleResult.NotSupported)
        assertTrue((result as BlobHandleResult.NotSupported).reason.isNotBlank())
    }

    @Test
    fun `handle asks for confirmation on a POST form`() = runBlocking {
        val handler = BlobDownload(extractBytes = { null })
        val result = handler.handle(
            url = "https://example.com/file.zip",
            method = "POST",
            contentType = null,
            fileName = null,
        )
        assertTrue(result is BlobHandleResult.NeedsConfirmation)
        val confirm = result as BlobHandleResult.NeedsConfirmation
        assertTrue(confirm.reason.isNotBlank())
        assertEquals("https://example.com/file.zip", confirm.request.url)
    }

    @Test
    fun `handle passes a normal URL through as not-blob`() = runBlocking {
        val handler = BlobDownload(extractBytes = { null })
        val result = handler.handle(
            url = "https://example.com/file.zip",
            method = "GET",
            contentType = null,
            fileName = null,
        )
        assertEquals(BlobHandleResult.NotBlob, result)
    }
}
