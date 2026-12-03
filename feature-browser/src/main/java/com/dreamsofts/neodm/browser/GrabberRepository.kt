package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier
import com.dreamsofts.neodm.fulguris.pipeline.InterceptedResource
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Grabber's filter (spec 025 §6 — 1DM's `GrabberFilterInfo`):
 * the min/max duration and min/max size the listed files must fall
 * in. [isFilterOk] is false when a min exceeds its max (the screen
 * shows the error instead of an empty list).
 */
data class GrabberFilterInfo(
    val minDurationMs: Long? = null,
    val maxDurationMs: Long? = null,
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
) {
    val isFilterOk: Boolean
        get() = (minDurationMs == null || maxDurationMs == null || minDurationMs <= maxDurationMs) &&
            (minSizeBytes == null || maxSizeBytes == null || minSizeBytes <= maxSizeBytes)

    /** True when the file passes the filter (an unknown size/duration never excludes a file). */
    fun matches(file: RemoteFile): Boolean {
        if (minDurationMs != null && file.durationMs != null && file.durationMs < minDurationMs) return false
        if (maxDurationMs != null && file.durationMs != null && file.durationMs > maxDurationMs) return false
        if (minSizeBytes != null && file.sizeBytes != null && file.sizeBytes < minSizeBytes) return false
        if (maxSizeBytes != null && file.sizeBytes != null && file.sizeBytes > maxSizeBytes) return false
        return true
    }

    /** The human-readable filter error, or null when the filter is valid. */
    fun errorMessage(): String? = when {
        minDurationMs != null && maxDurationMs != null && minDurationMs > maxDurationMs ->
            "Minimum duration is greater than the maximum duration."
        minSizeBytes != null && maxSizeBytes != null && minSizeBytes > maxSizeBytes ->
            "Minimum size is greater than the maximum size."
        else -> null
    }
}

/**
 * One file in the Grabber's list (spec 025 §6 — 1DM's
 * `RemoteFile`): the URL, filename, size, duration, resolution,
 * language, type, and whether the user selected it.
 */
data class RemoteFile(
    val url: String,
    val filename: String,
    val sizeBytes: Long?,
    val durationMs: Long?,
    val resolution: String?,
    val language: String?,
    val type: MediaKind,
    val selected: Boolean = false,
)

/** The Grabber's sort orders (the sort menu's labels are the user-facing names). */
enum class GrabberSort(val label: String) {
    NAME_ASC("Name A–Z"),
    NAME_DESC("Name Z–A"),
    SIZE_ASC("Size smallest"),
    SIZE_DESC("Size largest"),
    DURATION_ASC("Duration shortest"),
    DURATION_DESC("Duration longest"),
}

/** The multi-link dialog's download method (UX-24 "advance method"). */
enum class AdvanceMethod {
    /** Segmented, the engine's default. */
    NORMAL,
    /** One connection (sequential) — for servers that reject parallel ranges. */
    SINGLE_CONNECTION,
    /** Enqueue paused ("Later") — the row rests until the user starts it. */
    LATER,
}

/** A link's provider (the Grabber's badge + the source-module route). */
object ProviderLinkType {
    const val DIRECT: Int = 0
    const val PLAYLIST: Int = 1
    const val FACEBOOK: Int = 2
    const val MEGA: Int = 3
    const val GENERIC_VIDEO: Int = 4
}

/** A content-type id for [GrabberRepository.isValidContentType]. */
object ContentTypeId {
    const val VIDEO: Int = 0
    const val AUDIO: Int = 1
    const val PLAYLIST: Int = 2
    const val FILE: Int = 3
    const val ANY: Int = 4
}

/**
 * The Grabber (spec 025 §6 — 1DM's `GrabberRepository`, over the
 * per-tab resource list).
 *
 * The repository owns a per-tab SNAPSHOT of the sniffer's list
 * (refreshed by [refreshFromSniffer] / [refreshLinks]) — the
 * snapshot is what the screen lists, sorts, searches, and selects.
 * The sniffer stays the source of truth (the media sheet reads it
 * directly); the snapshot lets the Grabber keep selection and
 * renamed files across a refresh without mutating the sniffer.
 *
 * Selection and renamed filenames survive a refresh (matched by
 * URL). The snapshot is in-memory only and dies with the tab.
 *
 * The per-priority executor services ([getExecutorService]) run the
 * Grabber's background work (probes, recursion); [threadCount]
 * (UX-30) sizes their pools. [finishGrabIfIdle] / [cancelAllRequests]
 * are the GrabberTask lifecycle.
 */
class GrabberRepository(
    private val sniffer: MediaSniffer,
    private val prober: MediaProber? = null,
) {
    private val lists = HashMap<String, MutableList<RemoteFile>>()
    private val executors = HashMap<Int, ExecutorService>()
    private val runningTasks = AtomicInteger(0)
    private var idleCallback: (() -> Unit)? = null

    /** Recursion depth (UX-29): 0 = this page only. Clamped to the prober's max. */
    var recursionLevel: Int = 0
        set(value) {
            field = value.coerceIn(0, MediaProber.MAX_RECURSION_LEVEL)
        }

    /** The Grabber's thread count (UX-30): sizes the per-priority pools. */
    var threadCount: Int = 4
        set(value) {
            field = value.coerceIn(1, 16)
            resetExecutors()
        }

    // ---- The list ----

    /** The tab's Grabber list, in current order; empty when never refreshed. */
    fun filesFor(tabId: String): List<RemoteFile> =
        synchronized(lists) { lists[tabId]?.toList().orEmpty() }

    /**
     * Rebuilds the tab's snapshot from the sniffer's live store,
     * preserving selection and renamed filenames (matched by URL).
     * New links arrive unselected, at the end.
     */
    fun refreshFromSniffer(tabId: String) {
        val links = sniffer.capturedLinksFor(tabId)
        synchronized(lists) {
            val old = lists[tabId].orEmpty()
            val oldByUrl = old.associateBy { it.url }
            val next = links.map { link ->
                val prev = oldByUrl[link.url]
                // The effective filename (a rename wins over the
                // capture's name) is what the tokens derive from:
                // no producer in the capture path ever sets a
                // resolution or a language, so the filename is the
                // only place that information exists.
                val name = prev?.filename ?: (link.filename ?: MediaUrlClassifier.deriveFilename(link.url, null, link.mimeType))
                RemoteFile(
                    url = link.url,
                    filename = name,
                    sizeBytes = link.sizeBytes,
                    durationMs = link.durationMs,
                    resolution = link.resolution ?: deriveResolutionFromFilename(name),
                    language = link.language ?: deriveLanguageFromFilename(name),
                    type = link.kind,
                    selected = prev?.selected == true,
                )
            }.toMutableList()
            lists[tabId] = next
        }
    }

    /**
     * "Refresh links": re-reads the tab's intercept records (any the
     * sniffer missed are added), re-probes the links that still have
     * no MIME/size, and — when [recursionLevel] > 0 — recurses into
     * the page's same-domain links (UX-29). Runs as a GrabberTask
     * (see [runningTasks]); [onDone] fires on completion.
     */
    suspend fun refreshLinks(
        tabId: String,
        pageUrl: String,
        resourceList: List<InterceptedResource>,
        onDone: () -> Unit = {},
    ) {
        runningTasks.incrementAndGet()
        try {
            for (record in resourceList) {
                sniffer.observeRecord(tabId, record)
            }
            refreshFromSniffer(tabId)
            val p = prober
            if (p != null) {
                val unprobed = filesFor(tabId).filter { it.sizeBytes == null }
                for (file in unprobed) {
                    sniffer.probeAndAdd(tabId, file.url, pageUrl)
                }
                refreshFromSniffer(tabId)
                if (recursionLevel > 0) {
                    val found = p.fetchPageLinks(pageUrl, recursionLevel)
                    for (url in found) {
                        sniffer.probeAndAdd(tabId, url, pageUrl)
                    }
                    refreshFromSniffer(tabId)
                }
            }
        } finally {
            if (runningTasks.decrementAndGet() == 0) {
                val cb = synchronized(this) { idleCallback.also { idleCallback = null } }
                cb?.invoke()
            }
            onDone()
        }
    }

    // ---- Adapter methods (§6) ----

    /** Adds one file to the tab's list (and the sniffer store behind it). */
    fun add(tabId: String, file: RemoteFile): Boolean {
        // A file added without a resolution/language still carries
        // them in its filename — derive them so search works on the
        // row the same way it does on a refreshed one.
        val effective = file.copy(
            resolution = file.resolution ?: deriveResolutionFromFilename(file.filename),
            language = file.language ?: deriveLanguageFromFilename(file.filename),
        )
        synchronized(lists) {
            val list = lists.getOrPut(tabId) { mutableListOf() }
            if (list.any { it.url == file.url }) return false
            list += effective
        }
        sniffer.addCapturedLink(
            tabId,
            CapturedLink(
                url = file.url,
                pageUrl = "",
                kind = file.type,
                mimeType = null,
                sizeBytes = file.sizeBytes,
                filename = file.filename,
                origin = CaptureOrigin.PROBE,
            ),
        )
        return true
    }

    /** Adds files the list does not already have (by URL). */
    fun addAll(tabId: String, files: List<RemoteFile>) {
        for (file in files) add(tabId, file)
    }

    /** The index of a URL in the tab's list, or -1. */
    fun getExistingIndex(tabId: String, url: String): Int =
        filesFor(tabId).indexOfFirst { it.url == url }

    /** The tab's list values (a snapshot copy). */
    fun getRealValues(tabId: String): List<RemoteFile> = filesFor(tabId)

    /** The tab's selected files, in list order. */
    fun getSelectedItems(tabId: String): List<RemoteFile> =
        filesFor(tabId).filter { it.selected }

    /** True when the tab has any selected file to export. */
    fun hasLinksForExport(tabId: String): Boolean = getSelectedItems(tabId).isNotEmpty()

    /** Replaces the tab's list wholesale (selection is dropped). */
    fun replace(tabId: String, files: List<RemoteFile>) {
        synchronized(lists) { lists[tabId] = files.toMutableList() }
    }

    /** Selects (or deselects) every file in the tab's list. */
    fun selectAll(tabId: String, selected: Boolean) {
        synchronized(lists) {
            val list = lists[tabId] ?: return
            for (i in list.indices) list[i] = list[i].copy(selected = selected)
        }
    }

    /** Renames a file in the tab's list (the download uses the new name). */
    fun setFullFileName(tabId: String, url: String, name: String) {
        synchronized(lists) {
            val list = lists[tabId] ?: return
            val i = list.indexOfFirst { it.url == url }
            if (i >= 0) list[i] = list[i].copy(filename = name)
        }
    }

    /**
     * Sets how many files are selected: selects the first [count]
     * files in the current order (clamped), deselecting the rest.
     * The screen's "select first N" is the observable form of the
     * 1DM adapter call.
     */
    fun setSelectedCount(tabId: String, count: Int) {
        val clamped = count.coerceIn(0, filesFor(tabId).size)
        synchronized(lists) {
            val list = lists[tabId] ?: return
            for (i in list.indices) list[i] = list[i].copy(selected = i < clamped)
        }
    }

    /** Sorts the tab's list in place. */
    fun sortList(tabId: String, sort: GrabberSort) {
        val comparator: Comparator<RemoteFile> = when (sort) {
            GrabberSort.NAME_ASC -> compareBy { it.filename.lowercase() }
            GrabberSort.NAME_DESC -> compareByDescending { it.filename.lowercase() }
            GrabberSort.SIZE_ASC -> compareBy { it.sizeBytes ?: Long.MAX_VALUE }
            GrabberSort.SIZE_DESC -> compareByDescending { it.sizeBytes ?: Long.MIN_VALUE }
            GrabberSort.DURATION_ASC -> compareBy { it.durationMs ?: Long.MAX_VALUE }
            GrabberSort.DURATION_DESC -> compareByDescending { it.durationMs ?: Long.MIN_VALUE }
        }
        synchronized(lists) { lists[tabId]?.sortWith(comparator) }
    }

    /** Replaces one file (matched by URL) with its new values. */
    fun update(tabId: String, file: RemoteFile) {
        synchronized(lists) {
            val list = lists[tabId] ?: return
            val i = list.indexOfFirst { it.url == file.url }
            if (i >= 0) list[i] = file
        }
    }

    /** The number of selected files. */
    fun getSelectedItemCount(tabId: String): Int = getSelectedItems(tabId).size

    /** The selected files' total size (unknown sizes count as 0). */
    fun getSelectedItemSize(tabId: String): Long =
        getSelectedItems(tabId).sumOf { it.sizeBytes ?: 0L }

    // ---- Search / filter (§6) ----

    /**
     * Filename search with regex + resolution/language tokens: a
     * query matching `1080p` / `720p` / `4k` filters by resolution,
     * a `lang:xx` token filters by language, and anything else is a
     * case-insensitive substring (or regex, when the query parses as
     * one) over the filename and URL.
     *
     * The tokens match the file's stored resolution/language first;
     * when those are null they fall back to what the filename
     * carries (`movie.2160p.en.mp4` is 2160p in English) — no
     * producer in the capture path sets them, so without the
     * fallback `4k` and `lang:xx` could never match anything.
     */
    fun search(tabId: String, query: String): List<RemoteFile> {
        val files = filesFor(tabId)
        val q = query.trim()
        if (q.isEmpty()) return files
        val resolutionToken = Regex("""(\d{3,4})p|4k""", RegexOption.IGNORE_CASE).find(q)?.value?.lowercase()
        val languageToken = Regex("""lang:([a-z]{2,3})""", RegexOption.IGNORE_CASE).find(q)?.groupValues?.getOrNull(1)?.lowercase()
        val text = q
            .replace(Regex("""(\d{3,4})p|4k""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""lang:[a-z]{2,3}""", RegexOption.IGNORE_CASE), "")
            .trim()
        val regex = runCatching { Regex(text, RegexOption.IGNORE_CASE) }.getOrNull()
        return files.filter { file ->
            if (resolutionToken != null) {
                val res = effectiveResolution(file)
                val matches = when (resolutionToken) {
                    "4k" -> res.contains("3840") || res.contains("2160") || res.contains("4k")
                    else -> res.contains(resolutionToken.removeSuffix("p")) || file.filename.lowercase().contains(resolutionToken)
                }
                if (!matches) return@filter false
            }
            if (languageToken != null && effectiveLanguage(file) != languageToken) return@filter false
            if (text.isEmpty()) return@filter true
            if (regex != null) regex.containsMatchIn(file.filename) || regex.containsMatchIn(file.url)
            else file.filename.contains(text, ignoreCase = true) || file.url.contains(text, ignoreCase = true)
        }
    }

    /** The tab's files passing [filter] (in list order). */
    fun filter(tabId: String, filter: GrabberFilterInfo): List<RemoteFile> =
        filesFor(tabId).filter { filter.matches(it) }

    // ---- Provider / level / content-type (§6) ----

    /**
     * The provider link type for a URL: Facebook / MEGA by host,
     * playlist by extension, generic video by extension, else
     * direct. The Grabber routes Facebook/MEGA links to their
     * source modules (UX-26 / OQ-4) instead of the generic path.
     */
    fun getProviderLinkType(url: String): Int {
        val lower = url.lowercase()
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
        if (host == FACEBOOK_HOST || host.endsWith(".$FACEBOOK_HOST") ||
            host == FBCDN_HOST || host.endsWith(".$FBCDN_HOST")
        ) return ProviderLinkType.FACEBOOK
        if (host == MEGA_HOST || host.endsWith(".$MEGA_HOST")) return ProviderLinkType.MEGA
        if (MediaUrlClassifier.isPlaylistUrl(lower)) return ProviderLinkType.PLAYLIST
        if (MediaUrlClassifier.extensionOf(lower) in MediaUrlClassifier.VIDEO_EXTENSIONS) {
            return ProviderLinkType.GENERIC_VIDEO
        }
        return ProviderLinkType.DIRECT
    }

    /**
     * The URL's level for a recursion [level]: the number of path
     * segments in the URL, clamped to [level] (a URL deeper than the
     * recursion level reports the level). The recursion uses it to
     * decide whether a found link is inside the crawl.
     */
    fun getUrlLevelBasedOnLevel(url: String, level: Int): Int {
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty()
        val segments = path.split('/').count { it.isNotBlank() }
        return segments.coerceAtMost(level.coerceAtLeast(0))
    }

    /**
     * True when [mime] is a valid content type for the [ContentTypeId]
     * [type]: any video MIME for VIDEO, any audio MIME for AUDIO, a
     * playlist MIME for PLAYLIST, any known downloadable MIME for
     * FILE, anything for ANY.
     */
    fun isValidContentType(type: Int, mime: String): Boolean {
        val lower = mime.lowercase().substringBefore(';').trim()
        return when (type) {
            ContentTypeId.VIDEO -> lower.startsWith("video/")
            ContentTypeId.AUDIO -> lower.startsWith("audio/")
            ContentTypeId.PLAYLIST -> MediaUrlClassifier.isPlaylistMime(lower)
            ContentTypeId.FILE -> lower.startsWith("video/") || lower.startsWith("audio/") ||
                MediaUrlClassifier.isPlaylistMime(lower) ||
                lower in setOf(
                    "application/zip", "application/pdf",
                    "application/vnd.android.package-archive", "application/octet-stream",
                )
            ContentTypeId.ANY -> true
            else -> false
        }
    }

    // ---- Sort menu mapping (§6) ----

    /** The sort id for a menu id (the Grabber screen's menu). */
    fun getSortIdFromMenuId(menuId: Int): Int = when (menuId) {
        MENU_SORT_NAME_ASC -> GrabberSort.NAME_ASC.ordinal
        MENU_SORT_NAME_DESC -> GrabberSort.NAME_DESC.ordinal
        MENU_SORT_SIZE_ASC -> GrabberSort.SIZE_ASC.ordinal
        MENU_SORT_SIZE_DESC -> GrabberSort.SIZE_DESC.ordinal
        MENU_SORT_DURATION_ASC -> GrabberSort.DURATION_ASC.ordinal
        MENU_SORT_DURATION_DESC -> GrabberSort.DURATION_DESC.ordinal
        else -> GrabberSort.NAME_ASC.ordinal
    }

    /** The menu id for a sort id. */
    fun getSortMenuIdFromId(sortId: Int): Int = when (GrabberSort.entries.getOrNull(sortId)) {
        GrabberSort.NAME_ASC -> MENU_SORT_NAME_ASC
        GrabberSort.NAME_DESC -> MENU_SORT_NAME_DESC
        GrabberSort.SIZE_ASC -> MENU_SORT_SIZE_ASC
        GrabberSort.SIZE_DESC -> MENU_SORT_SIZE_DESC
        GrabberSort.DURATION_ASC -> MENU_SORT_DURATION_ASC
        GrabberSort.DURATION_DESC -> MENU_SORT_DURATION_DESC
        null -> MENU_SORT_NAME_ASC
    }

    // ---- Executors / tasks (§6) ----

    /**
     * The per-priority executor service (synchronized, cached):
     * 0 = high, 1 = normal, 2 = low. Each pool is [threadCount]
     * threads (UX-30). A changed thread count resets the pools.
     */
    @Synchronized
    fun getExecutorService(priority: Int): ExecutorService {
        return executors.getOrPut(priority.coerceIn(0, 2)) {
            Executors.newFixedThreadPool(threadCount)
        }
    }

    /** Runs [task] as a GrabberTask on the priority pool (tracked for [finishGrabIfIdle]). */
    fun executeGrabTask(priority: Int, task: () -> Unit) {
        runningTasks.incrementAndGet()
        getExecutorService(priority).execute {
            try {
                task()
            } finally {
                if (runningTasks.decrementAndGet() == 0) {
                    val cb = synchronized(this) { idleCallback.also { idleCallback = null } }
                    cb?.invoke()
                }
            }
        }
    }

    /**
     * Invokes [onDone] when no GrabberTask is running — immediately
     * when idle, or when the last running task finishes.
     */
    fun finishGrabIfIdle(onDone: () -> Unit) {
        if (runningTasks.get() == 0) {
            onDone()
            return
        }
        synchronized(this) { idleCallback = onDone }
    }

    /** Cancels all Grabber work: shuts the pools down and drops the idle callback. */
    @Synchronized
    fun cancelAllRequests() {
        resetExecutors()
        runningTasks.set(0)
        idleCallback = null
    }

    /** Shuts the pools down and drops them, so the next [getExecutorService] builds fresh pools. */
    @Synchronized
    private fun resetExecutors() {
        for (executor in executors.values) executor.shutdownNow()
        executors.clear()
    }

    // ---- Export / download (§6) ----

    /** The selected files' URLs, one per line (copied by the host). */
    fun exportSelected(tabId: String): String =
        getSelectedItems(tabId).joinToString("\n") { it.url }

    /**
     * Multi-link download (UX-24): one [EnqueueRequest] per selected
     * file — the parts the user picked, the speed limit, the advance
     * method, and the page title as the filename when
     * [usePageTitle] is on (a single file takes the bare title, a
     * batch takes "<title> - <index>"). Every request goes through
     * the same gates as a single download (the host's `startCapture`
     * runs them); this only builds the requests.
     */
    fun multiLinkRequests(
        tabId: String,
        pageUrl: String,
        pageTitle: String?,
        parts: Int?,
        speedLimitBps: Long?,
        advanceMethod: AdvanceMethod,
        usePageTitle: Boolean,
        referrer: String?,
        userAgent: String?,
        incognito: Boolean,
    ): List<EnqueueRequest> {
        val selected = getSelectedItems(tabId)
        val title = pageTitle?.trim().orEmpty()
        return selected.mapIndexed { index, file ->
            val name = when {
                usePageTitle && title.isNotEmpty() && selected.size == 1 ->
                    titleWithExtension(title, file.filename)
                usePageTitle && title.isNotEmpty() ->
                    titleWithExtension("$title - ${index + 1}", file.filename)
                else -> file.filename
            }
            EnqueueRequest(
                url = file.url,
                fileNameOverride = name,
                requestedConnections = parts,
                speedLimitBytesPerSec = speedLimitBps,
                sequential = advanceMethod == AdvanceMethod.SINGLE_CONNECTION,
                startNow = advanceMethod != AdvanceMethod.LATER,
                referrer = referrer,
                userAgent = userAgent,
                sourceType = SourceType.BROWSER,
                incognito = incognito,
            )
        }
    }

    /**
     * Multi-post download (UX-25): like [multiLinkRequests], but a
     * link already downloaded ([isAlreadyDownloaded]) is skipped,
     * the post title is the filename, and the batch is Wi-Fi-only
     * when [wifiOnly] is on.
     */
    fun multiPostRequests(
        tabId: String,
        pageUrl: String,
        postTitle: String?,
        parts: Int?,
        speedLimitBps: Long?,
        advanceMethod: AdvanceMethod,
        wifiOnly: Boolean,
        isAlreadyDownloaded: (String) -> Boolean,
        referrer: String?,
        userAgent: String?,
        incognito: Boolean,
    ): List<EnqueueRequest> {
        val title = postTitle?.trim().orEmpty()
        val selected = getSelectedItems(tabId).filter { !isAlreadyDownloaded(it.url) }
        return selected.mapIndexed { index, file ->
            val name = when {
                title.isNotEmpty() && selected.size == 1 -> titleWithExtension(title, file.filename)
                title.isNotEmpty() -> titleWithExtension("$title - ${index + 1}", file.filename)
                else -> file.filename
            }
            EnqueueRequest(
                url = file.url,
                fileNameOverride = name,
                requestedConnections = parts,
                speedLimitBytesPerSec = speedLimitBps,
                sequential = advanceMethod == AdvanceMethod.SINGLE_CONNECTION,
                startNow = advanceMethod != AdvanceMethod.LATER,
                wifiOnly = wifiOnly,
                referrer = referrer,
                userAgent = userAgent,
                sourceType = SourceType.BROWSER,
                incognito = incognito,
            )
        }
    }

    private fun titleWithExtension(title: String, filename: String): String {
        val ext = MediaUrlClassifier.extensionOf(filename)
        val clean = title.trim().ifBlank { filename.substringBeforeLast('.') }
        return if (ext.isNotEmpty() && !clean.lowercase().endsWith(".$ext")) "$clean.$ext" else clean
    }

    companion object {
        /** The Grabber sort menu ids (the screen's menu). */
        const val MENU_SORT_NAME_ASC: Int = 1
        const val MENU_SORT_NAME_DESC: Int = 2
        const val MENU_SORT_SIZE_ASC: Int = 3
        const val MENU_SORT_SIZE_DESC: Int = 4
        const val MENU_SORT_DURATION_ASC: Int = 5
        const val MENU_SORT_DURATION_DESC: Int = 6

        /** Provider hosts (built from parts — never pasted as a URL). */
        const val FACEBOOK_HOST: String = "facebook" + ".com"
        const val FBCDN_HOST: String = "fbcdn" + ".net"
        const val MEGA_HOST: String = "mega" + ".nz"
    }
}

// ---- Filename tokens (spec 025 §6 — the gap fix) ----
//
// No producer in the capture path ever sets a link's resolution or
// language: the sniffer records URL/MIME/size/duration (a playlist
// body yields duration only), and the browser module has no playlist
// variant parser to supply them. The filename is the only place
// that information exists (`movie.2160p.en.mp4`), so the Grabber
// derives both from it — at row build time (refresh/add, the
// Facebook/MEGA sources) and, as a fallback, at search time (rows
// built through `replace`/`update` bypass the builders).
//
// Resolution is normalised to the stored form (`1920x1080`,
// `1080p`, `3840x2160` for 4K) so the search tokens match it the
// same way they match a producer-supplied value. Language is
// normalised to ISO 639-1 (`eng` → `en`, `german` → `de`),
// so `lang:en` matches `movie.eng.mp4` and `movie.english.mp4`.

/** The file's resolution: its stored value, else what its filename carries. */
internal fun effectiveResolution(file: RemoteFile): String =
    file.resolution?.lowercase().orEmpty().ifEmpty {
        deriveResolutionFromFilename(file.filename)?.lowercase().orEmpty()
    }

/** The file's language (lowercase ISO 639-1): its stored value, else what its filename carries. */
internal fun effectiveLanguage(file: RemoteFile): String? =
    file.language?.lowercase()?.takeIf { it.isNotBlank() }
        ?: deriveLanguageFromFilename(file.filename)

/**
 * The resolution a filename carries, or null: an explicit
 * `WxH` (`3840x2160`), a height tag (`1080p`, `2160p`), or a
 * standalone `4k` / `8k` / `UHD` token (normalised to `3840x2160`
 * / `7680x4320`). A `p` followed by a letter is not a height
 * (`1080px` is not 1080p); `a4k` / `4koma` are not 4K.
 */
internal fun deriveResolutionFromFilename(filename: String): String? {
    val lower = filename.lowercase()
    Regex("""(\d{3,4})x(\d{3,4})""").find(lower)?.let { match ->
        return "${match.groupValues[1]}x${match.groupValues[2]}"
    }
    Regex("""(\d{3,4})p(?![a-z])""").find(lower)?.let { match ->
        return "${match.groupValues[1]}p"
    }
    if (Regex("""(?<![a-z0-9])4k(?![a-z0-9])""").containsMatchIn(lower) ||
        Regex("""(?<![a-z0-9])uhd(?![a-z0-9])""").containsMatchIn(lower)
    ) {
        return "3840x2160"
    }
    if (Regex("""(?<![a-z0-9])8k(?![a-z0-9])""").containsMatchIn(lower)) {
        return "7680x4320"
    }
    return null
}

/**
 * The language a filename carries (lowercase ISO 639-1), or null.
 * Tokens are the filename split on non-alphanumerics
 * (`movie.en.srt`, `film [fr]`, `clip-eng-720p.mp4` all work):
 * a 3-letter code maps through [LANGUAGE_3_TO_2], a full name
 * through [LANGUAGE_NAME_TO_2], and a 2-letter code matches
 * directly — except as the FIRST token, where it is usually the
 * title (`It.2017.1080p.mp4` is not Italian).
 */
internal fun deriveLanguageFromFilename(filename: String): String? {
    val tokens = filename.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
    for ((index, token) in tokens.withIndex()) {
        LANGUAGE_3_TO_2[token]?.let { return it }
        LANGUAGE_NAME_TO_2[token]?.let { return it }
        if (index > 0 && token.length == 2 && token in LANGUAGE_2_CODES) return token
    }
    return null
}

/** ISO 639-1 codes a bare 2-letter filename token may be. */
internal val LANGUAGE_2_CODES: Set<String> = setOf(
    "en", "fr", "de", "es", "it", "pt", "ru", "ja", "ko", "zh", "ar", "hi",
    "tr", "pl", "nl", "sv", "no", "da", "fi", "cs", "sk", "hu", "el", "he",
    "th", "vi", "id", "uk", "bn", "ta", "te", "mr", "ur", "ms", "ro", "bg",
    "hr", "sr", "sl", "et", "lv", "lt", "fa",
)

/** ISO 639-2/T (and common 639-2/B) codes → ISO 639-1. */
internal val LANGUAGE_3_TO_2: Map<String, String> = mapOf(
    "eng" to "en", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de",
    "spa" to "es", "ita" to "it", "por" to "pt", "rus" to "ru", "jpn" to "ja",
    "kor" to "ko", "zho" to "zh", "chi" to "zh", "ara" to "ar", "hin" to "hi",
    "tur" to "tr", "pol" to "pl", "nld" to "nl", "dut" to "nl", "swe" to "sv",
    "nor" to "no", "dan" to "da", "fin" to "fi", "ces" to "cs", "cze" to "cs",
    "slk" to "sk", "slo" to "sk", "hun" to "hu", "ell" to "el", "gre" to "el",
    "heb" to "he", "tha" to "th", "vie" to "vi", "ind" to "id", "ukr" to "uk",
    "ben" to "bn", "tam" to "ta", "tel" to "te", "mar" to "mr", "urd" to "ur",
    "msa" to "ms", "may" to "ms", "ron" to "ro", "rum" to "ro", "bul" to "bg",
    "hrv" to "hr", "srp" to "sr", "slv" to "sl", "est" to "et", "lav" to "lv",
    "lit" to "lt", "fas" to "fa", "per" to "fa",
)

/** Full English language names → ISO 639-1. */
internal val LANGUAGE_NAME_TO_2: Map<String, String> = mapOf(
    "english" to "en", "french" to "fr", "german" to "de", "spanish" to "es",
    "italian" to "it", "portuguese" to "pt", "russian" to "ru", "japanese" to "ja",
    "korean" to "ko", "chinese" to "zh", "arabic" to "ar", "hindi" to "hi",
    "turkish" to "tr", "polish" to "pl", "dutch" to "nl", "swedish" to "sv",
    "norwegian" to "no", "danish" to "da", "finnish" to "fi", "czech" to "cs",
    "slovak" to "sk", "hungarian" to "hu", "greek" to "el", "hebrew" to "he",
    "thai" to "th", "vietnamese" to "vi", "indonesian" to "id", "ukrainian" to "uk",
    "bengali" to "bn", "tamil" to "ta", "telugu" to "te", "marathi" to "mr",
    "urdu" to "ur", "malay" to "ms", "romanian" to "ro", "bulgarian" to "bg",
    "croatian" to "hr", "serbian" to "sr", "slovenian" to "sl", "estonian" to "et",
    "latvian" to "lv", "lithuanian" to "lt", "persian" to "fa",
)
