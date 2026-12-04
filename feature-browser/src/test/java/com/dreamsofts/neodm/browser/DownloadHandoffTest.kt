package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hand-off decision tests (spec 025 Batch G1, §9): the pure
 * decision tree — entry classification, the skip-editor decision,
 * blob metadata helpers, data-URI MIME, magnet display, the
 * refresh referer fallback. Pure JVM.
 */
class DownloadHandoffTest {

    @Test
    fun entryKindClassifiesBlobDataMagnetNormal() {
        assertEquals(DownloadHandoff.EntryKind.BLOB, DownloadHandoff.entryKindOf("blob:https://example.com/abc"))
        assertEquals(DownloadHandoff.EntryKind.DATA_URI, DownloadHandoff.entryKindOf("data:text/plain;base64,aGVsbG8="))
        assertEquals(DownloadHandoff.EntryKind.MAGNET, DownloadHandoff.entryKindOf("magnet:?xt=urn:btih:abc"))
        assertEquals(DownloadHandoff.EntryKind.NORMAL, DownloadHandoff.entryKindOf("https://example.com/file.zip"))
    }

    @Test
    fun skipDecisionBlobDataUriAndServiceWorkerAlwaysShowEditor() {
        // Even with the global pref set to skip, the special kinds
        // always show the dialog — the editor is the only place
        // their bytes are read / decoded / streamed.
        assertEquals(
            DownloadHandoff.SkipDecision.ShowEditor,
            DownloadHandoff.decideSkipEditor(isBlob = true, isDataUri = false, isServiceWorker = false, perSiteSkip = true, globalSkipEditor = true),
        )
        assertEquals(
            DownloadHandoff.SkipDecision.ShowEditor,
            DownloadHandoff.decideSkipEditor(isBlob = false, isDataUri = true, isServiceWorker = false, perSiteSkip = true, globalSkipEditor = true),
        )
        assertEquals(
            DownloadHandoff.SkipDecision.ShowEditor,
            DownloadHandoff.decideSkipEditor(isBlob = false, isDataUri = false, isServiceWorker = true, perSiteSkip = true, globalSkipEditor = true),
        )
    }

    @Test
    fun skipDecisionPerSiteWinsOverGlobal() {
        // Per-site skip (1) → direct start even when the global
        // pref says show.
        assertEquals(
            DownloadHandoff.SkipDecision.DirectStart,
            DownloadHandoff.decideSkipEditor(false, false, false, perSiteSkip = true, globalSkipEditor = false),
        )
        // Per-site show (0) → editor even when the global pref
        // says skip.
        assertEquals(
            DownloadHandoff.SkipDecision.ShowEditor,
            DownloadHandoff.decideSkipEditor(false, false, false, perSiteSkip = false, globalSkipEditor = true),
        )
    }

    @Test
    fun skipDecisionUnsetFallsBackToGlobal() {
        assertEquals(
            DownloadHandoff.SkipDecision.DirectStart,
            DownloadHandoff.decideSkipEditor(false, false, false, perSiteSkip = null, globalSkipEditor = true),
        )
        assertEquals(
            DownloadHandoff.SkipDecision.ShowEditor,
            DownloadHandoff.decideSkipEditor(false, false, false, perSiteSkip = null, globalSkipEditor = false),
        )
    }

    @Test
    fun dataUriMimeTypeParsed() {
        assertEquals("text/plain", DownloadHandoff.getDataUriMimeType("data:text/plain;base64,aGVsbG8="))
        assertEquals("image/png", DownloadHandoff.getDataUriMimeType("data:image/png;base64,iVBORw0="))
        assertNull(DownloadHandoff.getDataUriMimeType("data:;base64,aGVsbG8="))
        assertNull(DownloadHandoff.getDataUriMimeType("https://example.com/file.txt"))
    }

    @Test
    fun magnetDisplayNameDecodesDn() {
        assertEquals(
            "Big Buck Bunny",
            DownloadHandoff.magnetDisplayName("magnet:?xt=urn:btih:abc&dn=Big+Buck+Bunny"),
        )
        assertNull(DownloadHandoff.magnetDisplayName("magnet:?xt=urn:btih:abc"))
        assertNull(DownloadHandoff.magnetDisplayName("https://example.com/file.torrent"))
    }

    @Test
    fun blobMetadataParsesRegistryJson() {
        val json = """{"fileName":"clip.mp4","extension":"mp4","mimeType":"video/mp4","size":12345,"isFile":true}"""
        val metadata = DownloadHandoff.parseBlobMetadataResult(json)
        assertEquals("clip.mp4", metadata?.fileName)
        assertEquals("mp4", metadata?.extension)
        assertEquals("video/mp4", metadata?.mimeType)
        assertEquals(12345L, metadata?.size)
        assertEquals(true, metadata?.isFile)
    }

    @Test
    fun blobMetadataNullWhenRegistryHasNoEntry() {
        assertNull(DownloadHandoff.parseBlobMetadataResult(null))
        assertNull(DownloadHandoff.parseBlobMetadataResult("null"))
        assertNull(DownloadHandoff.parseBlobMetadataResult(""))
        assertNull(DownloadHandoff.parseBlobMetadataResult("not json"))
    }

    @Test
    fun blobContentLengthAndMimePreferMetadata() {
        val metadata = DownloadHandoff.BlobMetadata("clip.mp4", "mp4", "video/mp4", 12345L, true)
        assertEquals(12345L, DownloadHandoff.resolveBlobContentLength(metadata, -1L))
        assertEquals("video/mp4", DownloadHandoff.resolveBlobMimeType(metadata, "application/octet-stream"))
        assertEquals("clip.mp4", DownloadHandoff.resolveBlobFileName(metadata, "download"))
        assertEquals(-1L, DownloadHandoff.resolveBlobContentLength(null, -1L))
        assertEquals("fallback", DownloadHandoff.resolveBlobMimeType(null, "fallback"))
    }

    @Test
    fun blobMetadataScriptJsonEncodesUrl() {
        val script = DownloadHandoff.buildBlobMetadataScript("blob:https://example.com/a\"b")
        assertTrue(script.contains("window.__ndm_blobs"))
        assertTrue(script.contains("getMetadata"))
        // The quote inside the URL is escaped, never raw.
        assertFalse(script.contains("a\"b"))
        assertTrue(script.contains("a\\\"b"))
    }

    @Test
    fun blobRetainAndReleaseScripts() {
        val retain = DownloadHandoff.buildBlobRetainScript("blob:https://example.com/x", "editor-1")
        assertTrue(retain.contains("retain"))
        assertTrue(retain.contains("editor-1"))
        val release = DownloadHandoff.buildBlobReleaseScript("blob:https://example.com/x", "editor-1", true)
        assertTrue(release.contains("release"))
        assertTrue(release.contains("true"))
    }

    @Test
    fun unsafeBlobExtensionsBlocked() {
        assertFalse(DownloadHandoff.isSafeBlobExtension("exe"))
        assertFalse(DownloadHandoff.isSafeBlobExtension("apk"))
        assertFalse(DownloadHandoff.isSafeBlobExtension("js"))
        assertTrue(DownloadHandoff.isSafeBlobExtension("mp4"))
        assertTrue(DownloadHandoff.isSafeBlobExtension("pdf"))
        assertTrue(DownloadHandoff.isSafeBlobExtension(""))
    }

    @Test
    fun linkTypeDerivedFromMimeThenExtension() {
        assertEquals("video", DownloadHandoff.deriveLinkType("https://example.com/x", "video/mp4"))
        assertEquals("audio", DownloadHandoff.deriveLinkType("https://example.com/x.mp3", "application/octet-stream"))
        assertEquals("image", DownloadHandoff.deriveLinkType("https://example.com/x.png", null))
        assertEquals("file", DownloadHandoff.deriveLinkType("https://example.com/x", null))
    }

    @Test
    fun refererAnyForRefreshPrefersReferrer() {
        assertEquals("https://a.example/", DownloadHandoff.refererAnyForRefresh("https://a.example/", "https://b.example/"))
        assertEquals("https://b.example/", DownloadHandoff.refererAnyForRefresh(null, "https://b.example/"))
        assertEquals("https://b.example/", DownloadHandoff.refererAnyForRefresh("", "https://b.example/"))
        assertNull(DownloadHandoff.refererAnyForRefresh(null, null))
    }

    @Test
    fun builderDerivesNameAndType() {
        val info = DownloadInfoBuilder()
            .setUri("https://example.com/files/report.pdf")
            .setContentType("application/pdf")
            .setLength(1024L)
            .setUserAgent("NeoDM/1.0")
            .setReferer("https://example.com/")
            .setRefererOriginal("https://example.com/")
            .build()
        assertEquals("report.pdf", info.fileName)
        assertEquals("document", info.linkType)
        assertEquals(1024L, info.contentLength)
        assertEquals("NeoDM/1.0", info.userAgent)
        assertEquals("https://example.com/", info.refererOriginal)
        assertFalse(info.isBlob)
        assertFalse(info.isServiceWorker)
    }

    @Test
    fun builderContentDispositionWinsForName() {
        val info = DownloadInfoBuilder()
            .setUri("https://example.com/download?id=7")
            .setContentDisposition("attachment; filename=\"invoice.pdf\"")
            .setContentType("application/pdf")
            .build()
        assertEquals("invoice.pdf", info.fileName)
    }

    // ---- Spec 025 §4/§9 (gap fix 2026-12-03) ----

    @Test
    fun unwrapJsStringResultDecodesTheEvaluateCallback() {
        // WebView wraps a JS string result in a JSON literal.
        assertEquals(
            "{\"fileName\":\"clip.mp4\"}",
            DownloadHandoff.unwrapJsStringResult("\"{\\\"fileName\\\":\\\"clip.mp4\\\"}\""),
        )
        assertEquals("{\"a\":1}", DownloadHandoff.unwrapJsStringResult("{\"a\":1}"))
        assertNull(DownloadHandoff.unwrapJsStringResult(null))
        assertNull(DownloadHandoff.unwrapJsStringResult("null"))
        assertNull(DownloadHandoff.unwrapJsStringResult("undefined"))
        assertNull(DownloadHandoff.unwrapJsStringResult("  "))
        // A QUOTED "null" is a real string result (the registry
        // returned the string "null") — it decodes, and the parser
        // below turns it into no metadata.
        assertEquals("null", DownloadHandoff.unwrapJsStringResult("\"null\""))
        assertNull(DownloadHandoff.parseBlobMetadataResult("null"))
    }

    @Test
    fun unwrapJsStringResultRoundTripsThroughParse() {
        // The hand-off's real path: unwrap, then parse the registry JSON.
        val raw = DownloadHandoff.unwrapJsStringResult(
            "\"{\\\"fileName\\\":\\\"clip.mp4\\\",\\\"mimeType\\\":\\\"video/mp4\\\",\\\"size\\\":12345}\"",
        )
        val metadata = DownloadHandoff.parseBlobMetadataResult(raw)
        assertEquals("clip.mp4", metadata?.fileName)
        assertEquals("video/mp4", metadata?.mimeType)
        assertEquals(12345L, metadata?.size)
    }

    @Test
    fun stripSensitiveHeadersDropsCredentialsCaseInsensitively() {
        val stripped = DownloadHandoff.stripSensitiveHeaders(
            mapOf(
                "X-Page-Header" to "keep-me",
                "Referer" to "https://example.com/",
                "Cookie" to "session=secret",
                "COOKIE2" to "other=secret",
                "Authorization" to "Basic xyz",
                "Proxy-Authorization" to "Basic xyz",
            ),
        )
        assertEquals(
            mapOf("X-Page-Header" to "keep-me", "Referer" to "https://example.com/"),
            stripped,
        )
        assertTrue(DownloadHandoff.stripSensitiveHeaders(emptyMap()).isEmpty())
    }

    @Test
    fun formatLinkInfoIncludesNameUrlAudioAndReferer() {
        assertEquals(
            "clip.mp4\nhttps://example.com/clip.mp4\nAudio: https://example.com/clip-audio.mp4\nFrom: https://example.com/watch",
            DownloadHandoff.formatLinkInfo(
                fileName = "clip.mp4",
                url = "https://example.com/clip.mp4",
                audioUrl = "https://example.com/clip-audio.mp4",
                referer = "https://example.com/watch",
            ),
        )
    }

    @Test
    fun formatLinkInfoDedupesIdenticalLegs() {
        // No audio line when the audio leg IS the URL; no From line
        // when the referer IS the URL; the name falls back to the URL.
        assertEquals(
            "https://example.com/file.bin\nhttps://example.com/file.bin",
            DownloadHandoff.formatLinkInfo(
                fileName = "  ",
                url = "https://example.com/file.bin",
                audioUrl = "https://example.com/file.bin",
                referer = "https://example.com/file.bin",
            ),
        )
        assertEquals(
            "file.bin\nhttps://example.com/file.bin",
            DownloadHandoff.formatLinkInfo(
                fileName = "file.bin",
                url = "https://example.com/file.bin",
                audioUrl = null,
                referer = null,
            ),
        )
    }

    // ---- Sim run 1 (S15): hand-off suppression ----

    @Test
    fun suppressRestoredTabReloadWhenTabIsAlreadyOnTheUrl() {
        // S15: the restored tab sits on the direct PDF URL, so the
        // listener re-fires with the tab's own URL as the referer.
        // That reload must not open the editor.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        assertEquals(
            DownloadHandoff.HandoffSuppression.RestoredTabReload,
            DownloadHandoff.shouldSuppressHandoff(url = pdf, referer = pdf, hasCompletedDownload = false),
        )
    }

    @Test
    fun suppressCompletedDownloadUrl() {
        // S15: pdf.pdf was already Done — re-offering the editor
        // would duplicate the row (re-download lives on the row).
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        assertEquals(
            DownloadHandoff.HandoffSuppression.AlreadyDownloaded,
            DownloadHandoff.shouldSuppressHandoff(
                url = pdf,
                referer = "https://www.pdf995.com/samples/",
                hasCompletedDownload = true,
            ),
        )
    }

    @Test
    fun freshNavigationToADirectFileIsNotSuppressed() {
        // The control: a link tap from a page (referer = the page)
        // to a file with no completed download still offers it.
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        assertEquals(
            DownloadHandoff.HandoffSuppression.None,
            DownloadHandoff.shouldSuppressHandoff(
                url = pdf,
                referer = "https://www.pdf995.com/samples/",
                hasCompletedDownload = false,
            ),
        )
        // No referer at all (the host falls back to the tab URL,
        // which is a page here) — also offered.
        assertEquals(
            DownloadHandoff.HandoffSuppression.None,
            DownloadHandoff.shouldSuppressHandoff(
                url = pdf,
                referer = null,
                hasCompletedDownload = false,
            ),
        )
    }

    @Test
    fun restoredReloadWinsOverCompletedDownload() {
        // Both signals true: the reload reason is reported (the
        // suppression itself is the same either way).
        val pdf = "https://www.pdf995.com/samples/pdf.pdf"
        assertEquals(
            DownloadHandoff.HandoffSuppression.RestoredTabReload,
            DownloadHandoff.shouldSuppressHandoff(url = pdf, referer = pdf, hasCompletedDownload = true),
        )
    }
}
