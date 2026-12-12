package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier

/**
 * The download hand-off (spec 025 Batch G1, §9 — 1DM's
 * `IDMDownloadListener` + `DownloadInfo` builder, re-implemented
 * clean-room in NeoDM's own code).
 *
 * This file is the PURE decision logic: no Android, no WebView, no
 * engine — the host (`FulgurisBrowserHost`) owns the async
 * orchestration (the ad-block check on a background thread, the
 * SnackBar, the editor, the direct start) and calls these functions
 * for every decision. Pure so the whole decision tree is unit-tested
 * on the JVM.
 *
 * The hand-off's shape (FEATURE_MAP §9):
 * - entry: the WebView's `DownloadListener` form, the overlay-player
 *   form, or the magnet form — all three funnel into the full form;
 * - a `DownloadInfo` already exists on the view (a refresh attachment)
 *   → run directly, ad-block check SKIPPED (pre-vetted);
 * - else the ad-block `getDownloadResponse` runs on a background
 *   thread; blocked → 3000 ms SnackBar with action, the SW Prepared
 *   (if any) is closed; an exception → close the Prepared + toast;
 * - the skip-editor decision: blob / data-URI / service-worker
 *   downloads ALWAYS show the dialog; otherwise the per-site flag
 *   (1 = skip, 0 = show, unset → the global preference) decides
 *   editor vs direct start;
 * - NO silent gate: every step logs, and a failure surfaces (toast +
 *   the row's `errorReason`), never a quiet drop.
 *
 * The warn-before-data dialog (spec 023 B-01) is a DELIBERATE
 * divergence from 1DM and stays: the direct-start path still runs
 * through `NeoState.startCapture`, which holds the capture in
 * `pendingWarnCapture` until the user confirms.
 */
object DownloadHandoff {

    /** How a download entered the hand-off. */
    enum class EntryKind {
        /** A normal http(s) (or other non-blob) link. */
        NORMAL,
        /** A `blob:` URL — read out of the page, never enqueued. */
        BLOB,
        /** A `data:` URI — decoded locally, never enqueued. */
        DATA_URI,
        /** A `magnet:` URI — funnels into the full form, then the
         *  honest "torrents not available yet" (torrent is deferred,
         *  plan only — no silent nothing, no fake enqueue). */
        MAGNET,
    }

    /** The skip-editor decision. */
    sealed interface SkipDecision {
        /** Open the editor dialog. */
        data object ShowEditor : SkipDecision
        /** Enqueue directly, no dialog. */
        data object DirectStart : SkipDecision
    }

    /** True when the URL is a `blob:` URL. */
    fun isBlobUrl(url: String): Boolean = url.startsWith("blob:", ignoreCase = true)

    /** True when the URL is a `data:` URI. */
    fun isDataUri(url: String): Boolean = url.startsWith("data:", ignoreCase = true)

    /** True when the URL is a `magnet:` URI. */
    fun isMagnetUri(url: String): Boolean = url.startsWith("magnet:", ignoreCase = true)

    /** Classifies a download URL into its entry kind. */
    fun entryKindOf(url: String): EntryKind = when {
        isBlobUrl(url) -> EntryKind.BLOB
        isDataUri(url) -> EntryKind.DATA_URI
        isMagnetUri(url) -> EntryKind.MAGNET
        else -> EntryKind.NORMAL
    }

    /**
     * Sim run 1 (S15) + sim run 2 (S01–S05/S14/S15): the
     * hand-off suppression — whether the listener's request must
     * NOT open the editor / direct-start.
     *
     * - [RestoredTabReload]: this tab was restored from a saved
     *   session and has had no user navigation since, so the
     *   request IS the restore reload of the page the tab
     *   already sits on (the saved TabModel URL is the file URL,
     *   and the restore reload re-fires the listener on launch —
     *   the editor ambushed the home screen). The caller passes
     *   the tab's [WebPageTab.restoredReloadPending] flag — a
     *   restore-only signal, set at construction from a
     *   `FreezableBundleInitializer` and cleared by the first
     *   user navigation. The run-1 signal (`referer == url`)
     *   is GONE: its premise was false — a download navigation
     *   DOES commit the page before the listener fires, so a
     *   user typing a file URL into the omnibox also arrives
     *   with `referer == url`, and the run-1 test suppressed
     *   every fresh direct download suite-wide (run 2). The
     *   referer is NOT consulted here at all anymore; it stays
     *   genuine referer metadata on the download info.
     * - [AlreadyDownloaded]: the URL already has a completed
     *   download — re-offering the editor would duplicate a Done
     *   row (re-download lives on the Downloads row's menu).
     * - [AlreadyRunning]: the URL already has a LIVE download —
     *   Running, Paused or Waiting (B14, CP-BRW-5 / P1-BRW-3) —
     *   re-offering the editor would enqueue a second row for the
     *   same file (a re-tap, or a page reload re-firing the
     *   listener, after the hand-off). The caller passes whether
     *   any live row carries the URL; Done rows do not count here
     *   (they are [AlreadyDownloaded] and keep winning).
     * - [None]: a genuine fresh navigation — offer the download.
     *
     * The refresh session (§10) is checked by the host BEFORE this
     * (an engine refresh must never starve behind the dedup), and
     * this runs before the SW prepare, so a suppressed hand-off
     * consumes no Prepared.
     */
    sealed interface HandoffSuppression {
        /** Offer the download (editor or direct start, as decided elsewhere). */
        data object None : HandoffSuppression
        /** The tab is already on this URL — a restored-tab reload. */
        data object RestoredTabReload : HandoffSuppression
        /** The URL already has a completed download. */
        data object AlreadyDownloaded : HandoffSuppression
        /** The URL already has a live download (Running / Paused / Waiting). */
        data object AlreadyRunning : HandoffSuppression
    }

    fun shouldSuppressHandoff(
        isRestoredTabReload: Boolean,
        hasCompletedDownload: Boolean,
        /** B14 (CP-BRW-5): any live row (Running / Paused / Waiting) carries the URL. */
        hasLiveDownload: Boolean = false,
    ): HandoffSuppression {
        if (isRestoredTabReload) return HandoffSuppression.RestoredTabReload
        if (hasCompletedDownload) return HandoffSuppression.AlreadyDownloaded
        if (hasLiveDownload) return HandoffSuppression.AlreadyRunning
        return HandoffSuppression.None
    }

    /**
     * B22: how long a suppression toast for one URL stays "recent".
     * The WebView `DownloadListener` callback carries no user-gesture
     * signal, so a deliberate tap and a listener re-fire (page reload,
     * a page script re-triggering the download) arrive looking
     * identical. The cooldown is the discriminator that does exist:
     * re-fires arrive in a burst right after the hand-off the user
     * already saw, while a fresh tap comes later. One toast per URL
     * per cooldown window; bursts stay quiet.
     */
    const val SUPPRESSION_TOAST_COOLDOWN_MS: Long = 15_000L

    /**
     * B22: the user feedback for a suppressed hand-off, or null to
     * stay silent. Before this, every suppression branch only logged
     * — a tap on a video already in Downloads appeared to do
     * absolutely nothing (owner symptom 2026-12-12: "fetch krta hai
     * lekin download ni").
     *
     * - [HandoffSuppression.RestoredTabReload] and
     *   [HandoffSuppression.None] never toast: a restore reload is
     *   not a user action (toasting it would ambush the home screen
     *   on launch, the S15 bug in toast form), and None is not a
     *   suppression at all.
     * - [HandoffSuppression.AlreadyDownloaded] toasts
     *   "Already downloaded".
     * - [HandoffSuppression.AlreadyRunning] toasts
     *   "Already in downloads" — except when the only matching row
     *   is a FAILED one ([onlyFailedDownload]): a failed row still
     *   suppresses (B14 — a fresh editor would enqueue a duplicate;
     *   B21 made the row's Play button resume the same row), so the
     *   toast names the failure and where to resume it instead of
     *   implying the download is progressing.
     * - A toast for the same URL inside
     *   [SUPPRESSION_TOAST_COOLDOWN_MS] of the last one is dropped
     *   ([lastToastAtMs] is the host's per-URL record; null = never
     *   toasted). A clock that moved backwards does not suppress.
     */
    fun suppressionToast(
        suppression: HandoffSuppression,
        onlyFailedDownload: Boolean,
        lastToastAtMs: Long?,
        nowMs: Long,
    ): String? {
        val message = when (suppression) {
            HandoffSuppression.None,
            HandoffSuppression.RestoredTabReload -> return null
            HandoffSuppression.AlreadyDownloaded -> "Already downloaded"
            HandoffSuppression.AlreadyRunning ->
                if (onlyFailedDownload) {
                    "This download failed — resume it from Downloads"
                } else {
                    "Already in downloads"
                }
        }
        if (lastToastAtMs != null &&
            nowMs - lastToastAtMs in 0 until SUPPRESSION_TOAST_COOLDOWN_MS
        ) {
            return null
        }
        return message
    }

    /**
     * The skip-editor decision (§9.1 `getSkipDownloadEditorOnBrowserDownload`).
     *
     * - blob / data-URI / service-worker downloads ALWAYS show the
     *   dialog (`needsSpecialHandling` — the editor is the only place
     *   their bytes are read / decoded / streamed);
     * - otherwise the per-site flag decides: `true` (1) = skip the
     *   editor, `false` (0) = show it, `null` (unset) = the global
     *   preference ([globalSkipEditor]).
     *
     * The per-site flag arrives as a tri-state here. The Room column
     * (`site_settings.skipDownloadEditor`) is a plain Boolean today,
     * so the host maps `true` → `true` and `false` → `null` (unset):
     * no site has ever set an explicit "show" in the UI, so "false"
     * today means "never set". Batch J's tri-state per-site model
     * supplies the explicit `false` then.
     */
    fun decideSkipEditor(
        isBlob: Boolean,
        isDataUri: Boolean,
        isServiceWorker: Boolean,
        perSiteSkip: Boolean?,
        globalSkipEditor: Boolean,
    ): SkipDecision {
        if (isBlob || isDataUri || isServiceWorker) return SkipDecision.ShowEditor
        val skip = perSiteSkip ?: globalSkipEditor
        return if (skip) SkipDecision.DirectStart else SkipDecision.ShowEditor
    }

    /**
     * The MIME type of a `data:` URI (`data:[mime];base64,…`).
     * Null when the URI has no MIME part or is malformed — the
     * caller falls back to the extension / `application/octet-stream`.
     */
    fun getDataUriMimeType(dataUri: String): String? {
        if (!isDataUri(dataUri)) return null
        val header = dataUri.substringAfter("data:", "").substringBefore(",", "")
        val mime = header.substringBefore(";").trim()
        return mime.takeIf { it.isNotBlank() && it.contains('/') }
    }

    /**
     * The display name of a magnet link (the `dn=` parameter,
     * URL-decoded). Display only — the torrent parse itself is plan
     * only (torrent deferred), so this never feeds an enqueue.
     */
    fun magnetDisplayName(magnetUri: String): String? {
        if (!isMagnetUri(magnetUri)) return null
        val query = magnetUri.substringAfter('?', "")
        val dn = query.split('&')
            .firstOrNull { it.startsWith("dn=") }
            ?.substringAfter("dn=")
            ?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            java.net.URLDecoder.decode(dn.replace('+', ' '), "UTF-8")
        }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }

    /**
     * The blob metadata the page's registry (`window.__ndm_blobs`,
     * Batch D §3.2) holds for a `blob:` URL — file name, extension,
     * MIME type, size, and whether it is a real `File` (not a plain
     * `Blob`). Null when the registry has no entry for the URL.
     */
    data class BlobMetadata(
        val fileName: String,
        val extension: String,
        val mimeType: String,
        val size: Long,
        val isFile: Boolean,
    )

    /**
     * The JS that reads a blob's metadata from the registry
     * (`getMetadata(url)`). The URL is JSON-encoded into the script
     * so a hostile page cannot break out of the string literal.
     */
    fun buildBlobMetadataScript(url: String): String =
        "window.__ndm_blobs ? JSON.stringify(window.__ndm_blobs.getMetadata(${jsonEncode(url)}) || null) : null"

    /**
     * Parses the registry's `getMetadata` result (the JSON the
     * script above returns). Null when the registry has no entry
     * (the JSON is `null`), the result is blank, or it does not
     * parse — the caller proceeds without metadata.
     */
    fun parseBlobMetadataResult(json: String?): BlobMetadata? {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return null
        val body = raw.removePrefix("{").removeSuffix("}").trim()
        if (body.isEmpty()) return null
        val fields = splitJsonObject(body)
        // Not an object at all (no `key: value` pair) — the registry
        // never returns that; the caller proceeds without metadata.
        if (fields.isEmpty()) return null
        fun stringField(name: String): String {
            val value = fields[name] ?: return ""
            return value.trim().removeSurrounding("\"")
        }
        fun longField(name: String): Long =
            fields[name]?.trim()?.toLongOrNull() ?: 0L
        fun booleanField(name: String): Boolean =
            fields[name]?.trim() == "true"
        return BlobMetadata(
            fileName = stringField("fileName"),
            extension = stringField("extension"),
            mimeType = stringField("mimeType"),
            size = longField("size"),
            isFile = booleanField("isFile"),
        )
    }

    /**
     * The content length of a blob download: the registry's size
     * when it knows one, else the [fallback] (the listener's
     * `contentLength`, -1 when unknown).
     */
    fun resolveBlobContentLength(metadata: BlobMetadata?, fallback: Long): Long =
        metadata?.size?.takeIf { it > 0 } ?: fallback

    /**
     * The MIME type of a blob download: the registry's type when it
     * knows one, else the [fallback] (the listener's MIME type).
     */
    fun resolveBlobMimeType(metadata: BlobMetadata?, fallback: String?): String? =
        metadata?.mimeType?.takeIf { it.isNotBlank() } ?: fallback

    /**
     * The file name of a blob download: the registry's file name
     * when it knows one (a real `File` keeps its name), else the
     * [fallback] (the listener's guessed name).
     */
    fun resolveBlobFileName(metadata: BlobMetadata?, fallback: String): String =
        metadata?.fileName?.takeIf { it.isNotBlank() } ?: fallback

    /**
     * The JS that keeps a blob alive while the editor is open
     * (`retain(url, owner)` — the registry's LRU eviction skips
     * owned entries). The owner is the editor's token.
     */
    fun buildBlobRetainScript(url: String, owner: String): String =
        "if (window.__ndm_blobs) window.__ndm_blobs.retain(${jsonEncode(url)}, ${jsonEncode(owner)})"

    /**
     * The JS that releases a blob when the editor dismisses
     * (`release(url, owner, remove)` — `remove = true` also marks
     * the entry removed, so a revoked blob is gone for good).
     */
    fun buildBlobReleaseScript(url: String, owner: String, remove: Boolean): String =
        "if (window.__ndm_blobs) window.__ndm_blobs.release(${jsonEncode(url)}, ${jsonEncode(owner)}, $remove)"

    /**
     * True when a blob's extension is safe to offer as a download.
     * The registry's extension is the page's own claim, so a blob
     * whose extension would execute on the device (an installer, a
     * script, a package) is never offered — the hand-off toasts
     * instead. NeoDM's own list (1DM's exact list was not decoded);
     * the check is about the extension, never the MIME type.
     */
    fun isSafeBlobExtension(extension: String): Boolean {
        val ext = extension.lowercase().trim()
        if (ext.isEmpty()) return true // No claim — the name decides.
        return ext !in UNSAFE_BLOB_EXTENSIONS
    }

    /** Extensions a blob download is never offered with. */
    val UNSAFE_BLOB_EXTENSIONS: Set<String> = setOf(
        "exe", "apk", "bat", "cmd", "sh", "js", "jar", "msi",
        "com", "scr", "pif", "vbs", "ps1", "dex", "so", "dylib",
    )

    /** The link type (`DownloadInfo.type`): the top-level MIME type,
     *  with an extension fallback for unknown / octet-stream types. */
    fun deriveLinkType(url: String, mimeType: String?): String {
        val top = mimeType?.substringBefore('/')?.trim()?.lowercase().orEmpty()
        if (top.isNotEmpty() && top != "application") return top
        return when (MediaUrlClassifier.extensionOf(url)) {
            in setOf("mp4", "mkv", "webm", "avi", "mov") -> "video"
            in setOf("mp3", "m4a", "flac", "ogg", "wav") -> "audio"
            in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp") -> "image"
            in setOf("pdf", "epub", "doc", "docx", "txt") -> "document"
            in setOf("zip", "rar", "7z", "tar", "gz") -> "archive"
            else -> "file"
        }
    }

    /**
     * The refresh fallback (§10 `refererAnyForRefresh`): the row's
     * `referrer` first, else its `refererOriginal` (the referer the
     * browser captured when the download started). Null when the row
     * carries neither — the refresh has nowhere to open.
     */
    fun refererAnyForRefresh(referrer: String?, refererOriginal: String?): String? =
        referrer?.takeIf { it.isNotBlank() } ?: refererOriginal?.takeIf { it.isNotBlank() }

    /**
     * Unwraps a `WebView.evaluateJavascript` callback value
     * (spec 025 §9.1, gap fix 2026-12-03, Gap 8 — blob metadata).
     * The callback hands back the result JSON-encoded: a script
     * that returns a JSON string arrives as a quoted, escaped
     * JSON string literal (`"{\"fileName\":...}"`), `null` arrives
     * as the string `"null"`, and a missing page value arrives as
     * Java `null`. This decodes the outer literal back to the raw
     * JSON the script produced (or null when there is none) — the
     * caller then parses it with [parseBlobMetadataResult]. A
     * value that is not a quoted literal passes through unchanged
     * (a script returning a bare object literal is already raw).
     */
    fun unwrapJsStringResult(value: String?): String? {
        if (value == null) return null
        val raw = value.trim()
        if (raw.isEmpty() || raw == "null" || raw == "undefined") return null
        if (!raw.startsWith("\"")) return raw
        val out = StringBuilder()
        var i = 1
        while (i < raw.length) {
            val ch = raw[i++]
            when {
                ch == '\\' && i < raw.length -> {
                    when (val esc = raw[i++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (i + 4 <= raw.length) {
                                out.append(raw.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: '?')
                                i += 4
                            }
                        }
                        else -> out.append(esc)
                    }
                }
                ch == '"' -> return out.toString()
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    /**
     * Drops credential-bearing headers from a page-header map
     * (spec 025 §9.1, gap fix 2026-12-03, Gap 2): a `Cookie` /
     * `Authorization` value must never be stored on the row
     * (`additionalHeadersJson`) — the session cookie travels only
     * via the credential-store alias, site auth only via the site
     * rule. Case-insensitive names. The engine drops them again on
     * the read side (defence in depth).
     */
    fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return headers
        return headers.filterKeys { it.lowercase() !in SENSITIVE_HEADER_NAMES }
    }

    /** Header names [stripSensitiveHeaders] drops (lower-cased). */
    val SENSITIVE_HEADER_NAMES: Set<String> = setOf(
        "cookie", "cookie2", "authorization", "proxy-authorization",
    )

    /**
     * The editor's Share / Copy text (spec 025 §9, gap fix
     * 2026-12-03, Gap 18): the FULL link info, not the bare URL —
     * the file name, the link itself, the audio leg when there is
     * one, and the page it came from (the referer — the headers
     * context). Session cookies and auth headers are deliberately
     * NOT included: they are session secrets, and sharing them
     * would hand the recipient the user's login.
     */
    fun formatLinkInfo(
        fileName: String,
        url: String,
        audioUrl: String?,
        referer: String?,
    ): String {
        val lines = ArrayList<String>()
        val name = fileName.trim().ifBlank { url.trim() }
        if (name.isNotBlank()) lines += name
        val cleanUrl = url.trim()
        if (cleanUrl.isNotBlank()) lines += cleanUrl
        val cleanAudio = audioUrl?.trim().orEmpty()
        if (cleanAudio.isNotBlank() && cleanAudio != cleanUrl) lines += "Audio: $cleanAudio"
        val cleanReferer = referer?.trim().orEmpty()
        if (cleanReferer.isNotBlank() && cleanReferer != cleanUrl) lines += "From: $cleanReferer"
        return lines.joinToString("\n")
    }

    /** JSON-encodes one string (quotes + backslashes + controls). */
    fun jsonEncode(value: String): String {
        val out = StringBuilder("\"")
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) out.append("\\u%04x".format(ch.code)) else out.append(ch)
            }
        }
        return out.append('"').toString()
    }

    /** Splits a flat JSON object's `key: value` pairs (no nesting). */
    private fun splitJsonObject(body: String): Map<String, String> {
        val fields = mutableMapOf<String, String>()
        var depth = 0
        var inString = false
        var escaped = false
        var start = 0
        fun flush(end: Int) {
            val part = body.substring(start, end).trim()
            val colon = part.indexOf(':')
            if (colon > 0) {
                val key = part.substring(0, colon).trim().removeSurrounding("\"")
                val value = part.substring(colon + 1).trim()
                if (key.isNotEmpty()) fields[key] = value
            }
            start = end + 1
        }
        for (i in body.indices) {
            val ch = body[i]
            when {
                escaped -> escaped = false
                ch == '\\' && inString -> escaped = true
                ch == '"' -> inString = !inString
                !inString && (ch == '{' || ch == '[') -> depth++
                !inString && (ch == '}' || ch == ']') -> depth--
                !inString && ch == ',' && depth == 0 -> flush(i)
            }
        }
        if (start < body.length) flush(body.length)
        return fields
    }
}

/**
 * The `DownloadInfo` the hand-off builds (1DM's `DownloadInfo`
 * builder chain: `setUri` → `setReferer` → `setContentType` →
 * `setType` → `setUserAgent` → `setLength` → `setRefererOriginal`).
 *
 * Plain data — the host converts it into the editor target (the
 * dialog) or the direct-start `EnqueueRequest`. The builder is the
 * single place a hand-off field is set, so a new source (the SW
 * Prepared, the refresh attachment, the overlay player) cannot
 * forget one.
 */
data class BrowserDownloadInfo(
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val contentLength: Long,
    val userAgent: String?,
    val referer: String?,
    val refererOriginal: String?,
    val contentDisposition: String?,
    val additionalHeaders: Map<String, String>,
    val cookies: String?,
    val isBlob: Boolean,
    val isMagnet: Boolean,
    val isOverlay: Boolean,
    val isServiceWorker: Boolean,
    val linkType: String,
    val audioUrl: String?,
    /** The SW Prepared's id (the stream the editor's download
     *  drains) — null unless [isServiceWorker]. */
    val preparedId: String?,
    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW drain):
     * the prepared service-worker stream itself (not just its id).
     * The hand-off consumed a `Prepared` for this URL; the editor /
     * direct start passes this drain into the `EnqueueRequest`, so
     * the engine drains the worker's stream instead of fetching
     * the URL over plain HTTP. Null unless [isServiceWorker].
     */
    val swPrepared: SwPreparedDrain? = null,
    /** The download row being refreshed (the editor's confirm
     *  replaces this row's URL instead of enqueuing) — null
     *  unless this info came from a refresh attachment. */
    val refreshDownloadId: Long?,
    /** The system-downloader checkbox (eligible direct files only,
     *  default OFF) — the row's `systemDownload`. */
    val systemDownload: Boolean,
    /** The hidden toggle — the row's `hidden`. */
    val hidden: Boolean,
    /**
     * Spec 025 Batch G1 (§10): the OLD folder for a refresh (the
     * editor pre-fills it) — null = the editor's default (Auto).
     * Only the refresh attachment sets it.
     */
    val folder: String? = null,
)

/**
 * The builder chain. Each `set*` returns the builder; [build]
 * derives the file name + link type when the caller did not set
 * them (the listener's guessed name, Content-Disposition first).
 */
class DownloadInfoBuilder {
    private var url: String = ""
    private var fileName: String? = null
    private var mimeType: String? = null
    private var contentLength: Long = -1L
    private var userAgent: String? = null
    private var referer: String? = null
    private var refererOriginal: String? = null
    private var contentDisposition: String? = null
    private var additionalHeaders: Map<String, String> = emptyMap()
    private var cookies: String? = null
    private var isBlob: Boolean = false
    private var isMagnet: Boolean = false
    private var isOverlay: Boolean = false
    private var isServiceWorker: Boolean = false
    private var linkType: String? = null
    private var audioUrl: String? = null
    private var preparedId: String? = null
    private var swPrepared: SwPreparedDrain? = null
    private var refreshDownloadId: Long? = null
    private var systemDownload: Boolean = false
    private var hidden: Boolean = false
    private var folder: String? = null

    fun setUri(url: String) = apply { this.url = url }
    fun setFileName(fileName: String?) = apply { this.fileName = fileName }
    fun setContentType(mimeType: String?) = apply { this.mimeType = mimeType }
    fun setLength(contentLength: Long) = apply { this.contentLength = contentLength }
    fun setUserAgent(userAgent: String?) = apply { this.userAgent = userAgent }
    fun setReferer(referer: String?) = apply { this.referer = referer }
    fun setRefererOriginal(refererOriginal: String?) = apply { this.refererOriginal = refererOriginal }
    fun setContentDisposition(contentDisposition: String?) = apply { this.contentDisposition = contentDisposition }
    fun setAdditionalHeaders(headers: Map<String, String>) = apply { this.additionalHeaders = headers }
    fun setCookies(cookies: String?) = apply { this.cookies = cookies }
    fun setBlob(isBlob: Boolean) = apply { this.isBlob = isBlob }
    fun setMagnet(isMagnet: Boolean) = apply { this.isMagnet = isMagnet }
    fun setOverlay(isOverlay: Boolean) = apply { this.isOverlay = isOverlay }
    fun setServiceWorker(isServiceWorker: Boolean) = apply { this.isServiceWorker = isServiceWorker }
    fun setType(linkType: String?) = apply { this.linkType = linkType }
    fun setAudioUrl(audioUrl: String?) = apply { this.audioUrl = audioUrl }
    fun setPreparedId(preparedId: String?) = apply { this.preparedId = preparedId }
    fun setSwPrepared(swPrepared: SwPreparedDrain?) = apply { this.swPrepared = swPrepared }
    fun setRefreshDownloadId(refreshDownloadId: Long?) = apply { this.refreshDownloadId = refreshDownloadId }
    fun setSystemDownload(systemDownload: Boolean) = apply { this.systemDownload = systemDownload }
    fun setHidden(hidden: Boolean) = apply { this.hidden = hidden }
    fun setFolder(folder: String?) = apply { this.folder = folder }

    fun build(): BrowserDownloadInfo {
        val name = fileName?.takeIf { it.isNotBlank() }
            ?: MediaUrlClassifier.deriveFilename(url, contentDisposition, mimeType)
        return BrowserDownloadInfo(
            url = url,
            fileName = name,
            mimeType = mimeType,
            contentLength = contentLength,
            userAgent = userAgent,
            referer = referer,
            refererOriginal = refererOriginal,
            contentDisposition = contentDisposition,
            additionalHeaders = additionalHeaders,
            cookies = cookies,
            isBlob = isBlob,
            isMagnet = isMagnet,
            isOverlay = isOverlay,
            isServiceWorker = isServiceWorker,
            linkType = linkType ?: DownloadHandoff.deriveLinkType(url, mimeType),
            audioUrl = audioUrl,
            preparedId = preparedId,
            swPrepared = swPrepared,
            refreshDownloadId = refreshDownloadId,
            systemDownload = systemDownload,
            hidden = hidden,
            folder = folder,
        )
    }
}
