package com.dreamsofts.neodm.fulguris.documentstart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the document-start script engine (spec 025
 * Batch D, §3): the 7-bit mask combiner and its 128-entry cache,
 * the constants that must match 1DM exactly, and the required
 * markers in each of NeoDM's own scripts. The scripts' behaviour
 * is also smoke-tested in Node (see proof-batch-d.md); these
 * tests pin the Kotlin side (the combiner, the cache, the
 * constants, the marker texts).
 */
class DocumentStartScriptsTest {

    @Test
    fun `computeMask all on is 127 and all off is 0`() {
        assertEquals(127, DocumentStartScripts.computeMask())
        assertEquals(
            0,
            DocumentStartScripts.computeMask(
                ajax = false, popup = false, webSocket = false, viewport = false,
                textSelection = false, resourceTypeHints = false, ddosCheck = false,
            ),
        )
    }

    @Test
    fun `computeMask sets each bit independently`() {
        assertEquals(1, DocumentStartScripts.computeMask(popup = false, webSocket = false, viewport = false, textSelection = false, resourceTypeHints = false, ddosCheck = false))
        assertEquals(2, DocumentStartScripts.computeMask(ajax = false, webSocket = false, viewport = false, textSelection = false, resourceTypeHints = false, ddosCheck = false))
        assertEquals(4, DocumentStartScripts.computeMask(ajax = false, popup = false, viewport = false, textSelection = false, resourceTypeHints = false, ddosCheck = false))
        assertEquals(8, DocumentStartScripts.computeMask(ajax = false, popup = false, webSocket = false, textSelection = false, resourceTypeHints = false, ddosCheck = false))
        assertEquals(16, DocumentStartScripts.computeMask(ajax = false, popup = false, webSocket = false, viewport = false, resourceTypeHints = false, ddosCheck = false))
        assertEquals(32, DocumentStartScripts.computeMask(ajax = false, popup = false, webSocket = false, viewport = false, textSelection = false, ddosCheck = false))
        assertEquals(64, DocumentStartScripts.computeMask(ajax = false, popup = false, webSocket = false, viewport = false, textSelection = false, resourceTypeHints = false))
    }

    @Test
    fun `the constants match 1DM exactly`() {
        assertEquals(2_097_152, DocumentStartScripts.FETCH_BODY_MAX_BYTES)
        assertEquals(32, DocumentStartScripts.RESOURCE_HINT_BATCH_SIZE)
        assertEquals(4096, DocumentStartScripts.RESOURCE_HINT_MAX_ELEMENTS)
        assertEquals(307_200, DocumentStartScripts.DDOS_NAVIGATION_MAX_BYTES)
        assertEquals(5, DocumentStartScripts.BLOB_REGISTRY_MAX_ENTRIES)
        assertEquals(50L * 1024 * 1024, DocumentStartScripts.BLOB_REGISTRY_MAX_BYTES)
    }

    @Test
    fun `mask 0 is the blob registry alone`() {
        val combined = DocumentStartScripts.getCombined(0)
        assertTrue(combined.contains("__ndm_blobs"))
        assertFalse(combined.contains("__ndm_ajax_installed"))
        assertFalse(combined.contains("__ndm_popup_installed"))
        assertFalse(combined.contains("__ndm_websocket_installed"))
        assertFalse(combined.contains("__ndm_viewport_installed"))
        assertFalse(combined.contains("__ndm_text_selection_installed"))
        assertFalse(combined.contains("__ndm_hints_installed"))
        assertFalse(combined.contains("__ndm_ddos_installed"))
    }

    @Test
    fun `mask 127 contains all seven scripts plus the blob registry`() {
        val combined = DocumentStartScripts.getCombined(127)
        assertTrue(combined.contains("__ndm_blobs"))
        assertTrue(combined.contains("__ndm_ajax_installed"))
        assertTrue(combined.contains("__ndm_popup_installed"))
        assertTrue(combined.contains("__ndm_websocket_installed"))
        assertTrue(combined.contains("__ndm_viewport_installed"))
        assertTrue(combined.contains("__ndm_text_selection_installed"))
        assertTrue(combined.contains("__ndm_hints_installed"))
        assertTrue(combined.contains("__ndm_ddos_installed"))
        // Gap fix 2026-12-03 (A3/L-5): the WebRTC leak guard rides
        // in every combined script, mask 127 included.
        assertTrue(combined.contains("__ndm_webrtc_guard_installed"))
    }

    @Test
    fun `every mask contains the webrtc guard and the blob registry`() {
        for (mask in 0..127) {
            val combined = DocumentStartScripts.getCombined(mask)
            assertTrue("mask $mask must contain the blob registry", combined.contains("__ndm_blobs"))
            assertTrue("mask $mask must contain the webrtc guard", combined.contains("__ndm_webrtc_guard_installed"))
        }
    }

    @Test
    fun `all 128 masks contain exactly the enabled bits`() {
        val markers = mapOf(
            DocumentStartScripts.BIT_AJAX to "__ndm_ajax_installed",
            DocumentStartScripts.BIT_POPUP to "__ndm_popup_installed",
            DocumentStartScripts.BIT_WEBSOCKET to "__ndm_websocket_installed",
            DocumentStartScripts.BIT_VIEWPORT to "__ndm_viewport_installed",
            DocumentStartScripts.BIT_TEXT_SELECTION to "__ndm_text_selection_installed",
            DocumentStartScripts.BIT_RESOURCE_TYPE_HINTS to "__ndm_hints_installed",
            DocumentStartScripts.BIT_DDOS_CHECK to "__ndm_ddos_installed",
        )
        for (mask in 0..127) {
            val combined = DocumentStartScripts.getCombined(mask)
            assertTrue("mask $mask must contain the blob registry", combined.contains("__ndm_blobs"))
            for ((bit, marker) in markers) {
                if (mask and bit != 0) {
                    assertTrue("mask $mask must contain $marker", combined.contains(marker))
                } else {
                    assertFalse("mask $mask must not contain $marker", combined.contains(marker))
                }
            }
        }
    }

    @Test
    fun `the cache returns the same instance for the same mask`() {
        assertSame(DocumentStartScripts.getCombined(127), DocumentStartScripts.getCombined(127))
        assertSame(DocumentStartScripts.getCombined(0), DocumentStartScripts.getCombined(0))
        assertSame(DocumentStartScripts.getCombined(42), DocumentStartScripts.getCombined(42))
    }

    @Test
    fun `the AJAX script carries the required markers`() {
        val script = DocumentStartScripts.AJAX_SCRIPT
        assertTrue(script.contains("getAjaxOverrideMode"))
        assertTrue(script.contains("getTopDocumentUrl"))
        assertTrue(script.contains("logXHR"))
        assertTrue(script.contains("isAjaxConnectionAllowed"))
        assertTrue(script.contains("isDDOSCheckQueryParam"))
        assertTrue(script.contains("handleM3u8Url"))
        assertTrue(script.contains("checkDDOSPage"))
        assertTrue(script.contains("_cf_chl_opt"))
        assertTrue(script.contains("2097152"))
        assertTrue(script.contains("Failed to fetch"))
        assertTrue(script.contains("XMLHttpRequest"))
        assertTrue(script.contains("createObjectURL"))
        // The forbidden-header list (verbatim behaviour spec).
        assertTrue(script.contains("accept-charset"))
        assertTrue(script.contains("sec-"))
        assertTrue(script.contains("proxy-"))
        // Gap fix 2026-12-03 (A6/A12/A13/D1/D2/D3): the prototype
        // patch (no factory constructor), the overrideMimeType
        // wrap, the byte-accurate cap, the per-send epoch, and the
        // original-URL reporting.
        assertTrue(script.contains("overrideMimeType"))
        assertTrue(script.contains("prototype"))
        assertTrue(script.contains("__ndm_xhr_state"))
        assertTrue(script.contains("originalUrl"))
        assertTrue(script.contains("reportedEpoch"))
        assertTrue(script.contains("TextEncoder"))
        assertTrue(script.contains("TextDecoder"))
        assertTrue(script.contains("Promise.reject"))
        assertFalse(script.contains("PatchedXHR"))
    }

    @Test
    fun `the AJAX script carries the relay transport markers`() {
        val script = DocumentStartScripts.AJAX_SCRIPT
        // Gap fix 2026-12-03 (F-RELAY): the native relay object,
        // the JS transport (detach / restore / send / abort /
        // fetch) and the XHR state save/restore.
        assertTrue(script.contains("__ndmWebResourceRelay"))
        assertTrue(script.contains("takeNdmXhrRequestState"))
        assertTrue(script.contains("restoreNdmXhrRequestState"))
        assertTrue(script.contains("detachXHR"))
        assertTrue(script.contains("restoreXHR"))
        assertTrue(script.contains("sendXHR"))
        assertTrue(script.contains("abortXHR"))
        assertTrue(script.contains("abortDetachedXHR"))
        assertTrue(script.contains("shouldRelay"))
        assertTrue(script.contains("relayShouldRelay"))
        assertTrue(script.contains("relayRegister"))
        assertTrue(script.contains("relayAbort"))
        assertTrue(script.contains("relayEligible"))
        assertTrue(script.contains("relayRequestUrl"))
        assertTrue(script.contains("relayMethod"))
        // The relay object is created only when mode bit 4 is set.
        assertTrue(script.contains("(mode & 4) !== 0"))
        // The relay is NOT the VPN relay: no VPN/DNS reference.
        assertFalse(script.contains("VPN"))
        assertFalse(script.contains("vpn"))
    }

    @Test
    fun `the WebRTC guard script carries the required markers`() {
        val script = DocumentStartScripts.WEBRTC_GUARD_SCRIPT
        assertTrue(script.contains("isWebRtcLeakProtectionEnabled"))
        assertTrue(script.contains("__ndm_webrtc_guard_installed"))
        assertTrue(script.contains("RTCPeerConnection"))
        assertTrue(script.contains("webkitRTCPeerConnection"))
        assertTrue(script.contains("SecurityError"))
        assertTrue(script.contains("RTCPeerConnection is blocked for this site."))
    }

    @Test
    fun `the popup script carries the required markers`() {
        val script = DocumentStartScripts.POPUP_SCRIPT
        assertTrue(script.contains("getPopupOverrideMode"))
        assertTrue(script.contains("prepareWindowOpen"))
        assertTrue(script.contains("clearWindowOpen"))
        // The script wraps each window's `open` (not the literal
        // `window.open` string) and guards each window once.
        assertTrue(script.contains("win.open"))
        assertTrue(script.contains("__ndm_popup_wrapped"))
        assertTrue(script.contains("contentWindow"))
    }

    @Test
    fun `the WebSocket script carries the required markers`() {
        val script = DocumentStartScripts.WEBSOCKET_SCRIPT
        assertTrue(script.contains("isWebSocketOverrideEnabled"))
        assertTrue(script.contains("isWebSocketConnectionAllowed"))
        assertTrue(script.contains("The WebSocket connection was blocked."))
        assertTrue(script.contains("SecurityError"))
        assertTrue(script.contains("Reflect.construct"))
        assertTrue(script.contains("wss:"))
    }

    @Test
    fun `the viewport script carries the required markers`() {
        val script = DocumentStartScripts.VIEWPORT_SCRIPT
        assertTrue(script.contains("getViewportMode"))
        assertTrue(script.contains("inject_ndm_viewport"))
        assertTrue(script.contains("minimum-scale=0.1, initial-scale=0.1, maximum-scale=10, user-scalable=yes"))
        assertTrue(script.contains("width=device-width, minimum-scale=0.1, maximum-scale=10, user-scalable=yes"))
    }

    @Test
    fun `the text-selection script carries the required markers`() {
        val script = DocumentStartScripts.TEXT_SELECTION_SCRIPT
        assertTrue(script.contains("getTextSelectionMode"))
        assertTrue(script.contains("inject_ndm_text_selection"))
        assertTrue(script.contains("user-select: auto !important"))
        assertTrue(script.contains("stopImmediatePropagation"))
    }

    @Test
    fun `the hints script carries the required markers`() {
        val script = DocumentStartScripts.RESOURCE_TYPE_HINTS_SCRIPT
        assertTrue(script.contains("isResourceTypeHintsEnabled"))
        assertTrue(script.contains("getDocumentGeneration"))
        assertTrue(script.contains("reportResourceUrls"))
        assertTrue(script.contains("4096"))
        assertTrue(script.contains("MutationObserver"))
    }

    @Test
    fun `the DDOS script carries the required markers`() {
        val script = DocumentStartScripts.DDOS_CHECK_SCRIPT
        assertTrue(script.contains("checkDDOSPage"))
        assertTrue(script.contains("_cf_chl_opt"))
        assertTrue(script.contains("challenge-error-text"))
        assertTrue(script.contains("/cdn-cgi/l/chk_"))
        assertTrue(script.contains("jschl_vc"))
        assertTrue(script.contains("/orchestrate/"))
        assertTrue(script.contains("307200"))
    }

    @Test
    fun `the blob registry carries the required markers`() {
        val script = DocumentStartScripts.BLOB_REGISTRY_SCRIPT
        assertTrue(script.contains("__ndm_blobs"))
        assertTrue(script.contains("52428800"))
        assertTrue(script.contains("createObjectURL"))
        assertTrue(script.contains("revokeObjectURL"))
        assertTrue(script.contains("getMetadata"))
        assertTrue(script.contains("retain"))
        assertTrue(script.contains("release"))
        // Gap fix 2026-12-03 (D4): a re-put is an LRU touch —
        // `put` deletes the existing key before setting it, so the
        // entry moves to the newest position instead of keeping
        // its original insertion order.
        val putAt = script.indexOf("put: function")
        assertTrue(putAt >= 0)
        val putBody = script.substring(putAt)
        val deleteAt = putBody.indexOf("store.delete(key);")
        val setAt = putBody.indexOf("store.set(key, entry);")
        assertTrue(deleteAt >= 0 && setAt > deleteAt)
    }

    @Test
    fun `the long-press script carries the required markers`() {
        val script = DocumentStartScripts.longPressScript("test-nonce")
        assertTrue(script.contains("__NDM_LONG_PRESS_NONCE__"))
        assertTrue(script.contains("test-nonce"))
        assertTrue(script.contains("onLongPressElement"))
        assertTrue(script.contains("contextmenu"))
    }

    @Test
    fun `isForbiddenHeader matches the verbatim list and prefixes`() {
        assertTrue(DocumentStartScripts.isForbiddenHeader("cookie"))
        assertTrue(DocumentStartScripts.isForbiddenHeader("Cookie"))
        assertTrue(DocumentStartScripts.isForbiddenHeader("referer"))
        assertTrue(DocumentStartScripts.isForbiddenHeader("host"))
        assertTrue(DocumentStartScripts.isForbiddenHeader("sec-fetch-site"))
        assertTrue(DocumentStartScripts.isForbiddenHeader("proxy-authorization"))
        assertTrue(DocumentStartScripts.isForbiddenHeader("access-control-request-method"))
        assertFalse(DocumentStartScripts.isForbiddenHeader("x-custom-header"))
        assertFalse(DocumentStartScripts.isForbiddenHeader("accept"))
        assertFalse(DocumentStartScripts.isForbiddenHeader("content-type"))
        assertFalse(DocumentStartScripts.isForbiddenHeader("authorization"))
    }
}
