package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.runtime.CredentialRef
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 4.2 (T027): the `DownloadListener` handoff assembles a
 * `sourceType=BROWSER` request through the normal add-flow — cookies
 * as a reference, never a value — and no cookie value ever flows into
 * the request, the row, or a log.
 */
class DownloadCaptureTest {

    private val url = "https://files.example.com/setup.apk"
    private val ua = "Mozilla/5.0 (Linux; Android 14)"
    private val referrer = "https://example.com/downloads"

    @Test
    fun `assembleCapture maps the full capture tuple to a BROWSER request`() {
        val request = DownloadCapture.assembleCapture(
            url = url,
            userAgent = ua,
            contentDisposition = """attachment; filename="setup.apk"""",
            mimeType = "application/vnd.android.package-archive",
            contentLength = 41_943_040L,
            referrer = referrer,
            cookieRef = CredentialRef("session-alias"),
        )
        assertEquals(url, request.url)
        assertEquals("setup.apk", request.fileNameOverride)
        assertEquals(ua, request.userAgent)
        assertEquals(referrer, request.referrer)
        assertEquals("session-alias", request.cookieRef?.alias)
        assertEquals(SourceType.BROWSER, request.sourceType)
        // Gap 17 (2026-12-03): the listener's Content-Disposition
        // travels with the request (the engine's filename fallback).
        assertEquals("""attachment; filename="setup.apk"""", request.contentDisposition)
    }

    @Test
    fun `assembleCapture with no cookie ref leaves cookieRef null`() {
        val request = DownloadCapture.assembleCapture(
            url = url,
            userAgent = ua,
            contentDisposition = null,
            mimeType = null,
            contentLength = -1L,
            referrer = null,
            cookieRef = null,
        )
        assertNull(request.fileNameOverride)
        assertNull(request.cookieRef)
        assertEquals(SourceType.BROWSER, request.sourceType)
    }

    @Test
    fun `assembleCapture never embeds the cookie value in the request`() {
        // The cookie VALUE is never an input to the assembly: only the
        // opaque reference travels. The request's string form must not
        // contain a value-like token at all.
        val request = DownloadCapture.assembleCapture(
            url = url,
            userAgent = ua,
            contentDisposition = null,
            mimeType = null,
            contentLength = -1L,
            referrer = referrer,
            cookieRef = CredentialRef("session-alias"),
        )
        assertFalse(request.toString().contains("session="))
        assertFalse(request.toString().contains("secret"))
    }

    @Test
    fun `fileNameFromDisposition prefers the RFC 5987 extended form`() {
        val name = DownloadCapture.fileNameFromDisposition(
            "attachment; filename=\"fallback.apk\"; filename*=UTF-8''%E2%82%AC%20setup.apk",
        )
        assertEquals("€ setup.apk", name)
    }

    @Test
    fun `fileNameFromDisposition reads a quoted filename`() {
        val name = DownloadCapture.fileNameFromDisposition(
            "attachment; filename=\"my file (1).apk\"",
        )
        assertEquals("my file (1).apk", name)
    }

    @Test
    fun `fileNameFromDisposition reads a bare filename token`() {
        val name = DownloadCapture.fileNameFromDisposition("attachment; filename=setup.apk")
        assertEquals("setup.apk", name)
    }

    @Test
    fun `fileNameFromDisposition returns null for absent or malformed input`() {
        assertNull(DownloadCapture.fileNameFromDisposition(null))
        assertNull(DownloadCapture.fileNameFromDisposition("attachment"))
        assertNull(DownloadCapture.fileNameFromDisposition("attachment; filename="))
        assertNull(
            DownloadCapture.fileNameFromDisposition("attachment; filename*=UTF-8''%ZZ"),
        )
    }

    /**
     * Grep-backed (the `ForbiddenPermissionsTest` pattern): no code in
     * the browser capture path or the app bridge ever builds a
     * credential reference from a cookie VALUE or assigns a cookie
     * value to the request. The forbidden strings are built by
     * concatenation so this file itself contains no literal match.
     * (`cookieRef = cookieRef` — passing the reference parameter
     * through — is the legitimate shape and is NOT forbidden.)
     */
    @Test
    fun `no cookie value flows into the request row or log`() {
        val forbidden = listOf(
            "CredentialRef(" + "cookie",
            "CredentialRef(" + "cookies",
            "cookieRef = \"" + "session",
        )
        val roots = listOf(
            resolveDir("feature-browser/src/main"),
            resolveDir("app/src/main"),
        ).filterNotNull()
        val hits = mutableListOf<String>()
        for (root in roots) {
            if (!root.isDirectory) continue
            root.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".kt") }
                .forEach { file ->
                    val text = file.readText()
                    for (pattern in forbidden) {
                        if (text.contains(pattern)) {
                            hits.add("${file.path}: $pattern")
                        }
                    }
                }
        }
        assertTrue("cookie value leak: $hits", hits.isEmpty())
    }

    @Test
    fun `no cookie value is logged anywhere in the browser module`() {
        // The request log records method/path/range/status/bytes —
        // never headers — and no browser source file logs a cookie.
        val dir = resolveDir("feature-browser/src/main") ?: return
        val hits = mutableListOf<String>()
        dir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    if (line.contains("Log.") && line.contains("cookie", ignoreCase = true)) {
                        hits.add("${file.path}:${index + 1}: $line")
                    }
                }
            }
        assertTrue("cookie logged: $hits", hits.isEmpty())
    }

    /**
     * Resolves a source dir whether the test runs from the repo root
     * or from the module dir (Gradle's working dir is the module dir).
     */
    private fun resolveDir(relative: String): File? {
        return listOf(File(relative), File("../$relative"))
            .firstOrNull { it.isDirectory }
    }
}
