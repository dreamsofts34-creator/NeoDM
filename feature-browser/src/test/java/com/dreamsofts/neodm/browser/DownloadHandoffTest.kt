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
        // restore reload re-fires the listener. That reload must
        // not open the editor. Sim run 2: the signal is the tab's
        // restore flag, NOT `referer == url` — the referer is no
        // longer an input at all (see below).
        assertEquals(
            DownloadHandoff.HandoffSuppression.RestoredTabReload,
            DownloadHandoff.shouldSuppressHandoff(isRestoredTabReload = true, hasCompletedDownload = false),
        )
    }

    @Test
    fun suppressCompletedDownloadUrl() {
        // S15: pdf.pdf was already Done — re-offering the editor
        // would duplicate the row (re-download lives on the row).
        assertEquals(
            DownloadHandoff.HandoffSuppression.AlreadyDownloaded,
            DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = false,
                hasCompletedDownload = true,
            ),
        )
    }

    @Test
    fun freshNavigationToADirectFileIsNotSuppressed() {
        // The control: a link tap from a page to a file with no
        // completed download still offers it.
        assertEquals(
            DownloadHandoff.HandoffSuppression.None,
            DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = false,
                hasCompletedDownload = false,
            ),
        )
    }

    @Test
    fun typedUrlToADirectFileIsNotSuppressedEvenWhenRefererIsTheUrl() {
        // Sim run 2 (S01–S05/S14/S15) NEGATIVE leg — the case the
        // run-1 suite missed: the user types a file URL in the
        // omnibox, WebView navigates to it and commits it BEFORE
        // the listener fires, so by hand-off time the tab's URL
        // (and the listener's referer) IS the file URL. The old
        // `referer == url` signal suppressed exactly this — the
        // primary download entry path. The new signal is the
        // tab's restore flag only: a fresh tab has it clear, so
        // the typed URL is offered. The referer is deliberately
        // not a parameter anymore — no URL comparison can ever
        // suppress a fresh navigation again.
        assertEquals(
            DownloadHandoff.HandoffSuppression.None,
            DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = false,
                hasCompletedDownload = false,
            ),
        )
    }

    @Test
    fun restoredReloadWinsOverCompletedDownload() {
        // Both signals true: the reload reason is reported (the
        // suppression itself is the same either way).
        assertEquals(
            DownloadHandoff.HandoffSuppression.RestoredTabReload,
            DownloadHandoff.shouldSuppressHandoff(isRestoredTabReload = true, hasCompletedDownload = true),
        )
    }

    // ---- B14 (CP-BRW-5 / P1-BRW-3): live-download dedup ----

    @Test
    fun suppressLiveDownloadUrl() {
        // B14: the URL already has a Running / Paused / Waiting
        // row — re-offering the editor would enqueue a second
        // row for the same file.
        assertEquals(
            DownloadHandoff.HandoffSuppression.AlreadyRunning,
            DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = false,
                hasCompletedDownload = false,
                hasLiveDownload = true,
            ),
        )
    }

    @Test
    fun completedDownloadWinsOverLiveDownload() {
        // Both a Done row and a live row carry the URL: the Done
        // reason is reported, preserving the existing behaviour
        // (and log line) for already-downloaded URLs.
        assertEquals(
            DownloadHandoff.HandoffSuppression.AlreadyDownloaded,
            DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = false,
                hasCompletedDownload = true,
                hasLiveDownload = true,
            ),
        )
    }

    @Test
    fun restoredReloadWinsOverLiveDownload() {
        // Both signals true: the reload reason is reported (the
        // suppression itself is the same either way).
        assertEquals(
            DownloadHandoff.HandoffSuppression.RestoredTabReload,
            DownloadHandoff.shouldSuppressHandoff(
                isRestoredTabReload = true,
                hasCompletedDownload = false,
                hasLiveDownload = true,
            ),
        )
    }

    // ---- B22: suppression feedback (no silent hand-off) ----

    @Test
    fun suppressionToastNamesAlreadyDownloadedAndAlreadyInDownloads() {
        assertEquals(
            "Already downloaded",
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyDownloaded,
                onlyFailedDownload = false,
                lastToastAtMs = null,
                nowMs = 100_000L,
            ),
        )
        assertEquals(
            "Already in downloads",
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyRunning,
                onlyFailedDownload = false,
                lastToastAtMs = null,
                nowMs = 100_000L,
            ),
        )
    }

    @Test
    fun suppressionToastNamesTheFailedRowWhenItIsTheOnlyMatch() {
        // A failed row still suppresses (B14 duplicate guard; B21
        // resumes it from its own Play button) — the toast must say
        // so instead of implying the download is progressing.
        assertEquals(
            "This download failed — resume it from Downloads",
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyRunning,
                onlyFailedDownload = true,
                lastToastAtMs = null,
                nowMs = 100_000L,
            ),
        )
        // A Done row wins the suppression, so its toast wins too —
        // the failed flag must not leak into that branch.
        assertEquals(
            "Already downloaded",
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyDownloaded,
                onlyFailedDownload = true,
                lastToastAtMs = null,
                nowMs = 100_000L,
            ),
        )
    }

    @Test
    fun suppressionToastStaysSilentForRestoreReloadAndNone() {
        // A restore reload is not a user action — toasting it would
        // ambush the home screen on launch.
        assertNull(
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.RestoredTabReload,
                onlyFailedDownload = false,
                lastToastAtMs = null,
                nowMs = 100_000L,
            ),
        )
        assertNull(
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.None,
                onlyFailedDownload = false,
                lastToastAtMs = null,
                nowMs = 100_000L,
            ),
        )
    }

    @Test
    fun suppressionToastCooldownDropsBurstRefiresButNotAFreshTap() {
        val cooldown = DownloadHandoff.SUPPRESSION_TOAST_COOLDOWN_MS
        // Inside the window (a listener re-fire burst): silent.
        assertNull(
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyRunning,
                onlyFailedDownload = false,
                lastToastAtMs = 100_000L,
                nowMs = 100_000L + cooldown - 1,
            ),
        )
        // At the boundary (a fresh tap later): the toast returns.
        assertEquals(
            "Already in downloads",
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyRunning,
                onlyFailedDownload = false,
                lastToastAtMs = 100_000L,
                nowMs = 100_000L + cooldown,
            ),
        )
        // A clock that moved backwards never suppresses feedback.
        assertEquals(
            "Already in downloads",
            DownloadHandoff.suppressionToast(
                DownloadHandoff.HandoffSuppression.AlreadyRunning,
                onlyFailedDownload = false,
                lastToastAtMs = 100_000L,
                nowMs = 50_000L,
            ),
        )
    }
}
