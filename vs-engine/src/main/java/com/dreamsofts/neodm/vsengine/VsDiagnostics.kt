package com.dreamsofts.neodm.vsengine

import java.net.URI

/**
 * B1 (CP-VS-5, P0-VS-4): the VS Engine's diagnostic sink.
 *
 * The module had zero log calls anywhere, so the build-15 phone log
 * proved nothing about a VS miss: 27 `VS videos … videos=0` lines and
 * no line saying whether any report arrived, what any probe returned,
 * or why any candidate was dropped. Every decision point logs exactly
 * one line — one per probe outcome + one per drop reason, never per
 * request (the intercept fires per resource).
 *
 * Messages carry the HOST ONLY — never the full URL, query or tokens
 * (a playlist URL can carry a session token in its query). The
 * production sink is the browser host, which writes into NeoLog under
 * the `browser` tag with the `VS ` prefix the verdict lane already
 * parses; the default is a no-op so tests and hosts without logging
 * keep compiling. Logging never throws and never changes behaviour.
 */
fun interface VsDiagnostics {
    fun log(message: String)

    companion object {
        /** No logging. Used by tests and by hosts without a log. */
        val NONE: VsDiagnostics = VsDiagnostics {}
    }
}

/**
 * Host only, for diagnostic lines — never the path or query (a
 * playlist URL can carry a session token). `"-"` when the URL has no
 * host (same fallback as `NeoLog.hostOf`, which this module cannot
 * see — it lives in `:app`).
 */
internal fun vsHostOf(url: String): String =
    runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "-"
