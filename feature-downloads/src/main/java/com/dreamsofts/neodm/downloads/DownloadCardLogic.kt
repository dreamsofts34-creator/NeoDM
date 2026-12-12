package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadStatus
import java.net.URI
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * B24: the pure presentation logic behind the approved Downloads
 * card (preview round 3). Both Downloads surfaces — the live app
 * shell and the feature list — derive state, action, percentage,
 * ETA, file kind and progress bins from here, so the two rows can
 * never disagree about what a download is doing. No Compose, no
 * Android: every function is unit-tested on the JVM.
 */

/** The card's visual state — drives spine, wash, border and button. */
enum class DownloadCardState {
    Running,
    Paused,
    Failed,
    Queued,
    Waiting,
    Done,
    Cancelled,
}

/** The one primary action in the fixed rail. */
enum class DownloadCardAction {
    Pause,
    Resume,
    Retry,
    Start,
    Open,
}

/** File-type tile category (extension + kind label + tile colour). */
enum class DownloadFileKind(val label: String) {
    Video("VIDEO"),
    Audio("AUDIO"),
    Archive("ARCHIVE"),
    Doc("DOC"),
    App("APP"),
    Image("IMAGE"),
    File("FILE"),
}

/**
 * Maps the engine status onto the card state. Failed/error rows are
 * their own state (never a plain pause); queued is distinct from
 * the policy waits so the card can show a queue position; the
 * finishing stages (verifying/publishing/refreshing/probing) read
 * as Running because work is actively happening on the row.
 */
fun downloadCardState(status: DownloadStatus, isFailed: Boolean = false): DownloadCardState =
    when {
        status == DownloadStatus.COMPLETED -> DownloadCardState.Done
        status == DownloadStatus.FAILED || status == DownloadStatus.ERROR || isFailed ->
            DownloadCardState.Failed
        status == DownloadStatus.CANCELLED -> DownloadCardState.Cancelled
        status == DownloadStatus.QUEUED -> DownloadCardState.Queued
        status == DownloadStatus.PAUSED -> DownloadCardState.Paused
        status == DownloadStatus.WAITING_NETWORK ||
            status == DownloadStatus.WAITING_LIMIT ||
            status == DownloadStatus.RETRY_WAIT -> DownloadCardState.Waiting
        else -> DownloadCardState.Running
    }

/**
 * The fixed rail's primary action for a card state. Failed rows
 * Retry — which resumes the SAME row (B21), never a fresh enqueue.
 * Queued rows Start now. A cancelled row Opens its detail (resume
 * is a no-op there; redownload lives in the row menu).
 */
fun downloadCardAction(state: DownloadCardState): DownloadCardAction = when (state) {
    DownloadCardState.Running, DownloadCardState.Waiting -> DownloadCardAction.Pause
    DownloadCardState.Paused -> DownloadCardAction.Resume
    DownloadCardState.Failed -> DownloadCardAction.Retry
    DownloadCardState.Queued -> DownloadCardAction.Start
    DownloadCardState.Done, DownloadCardState.Cancelled -> DownloadCardAction.Open
}

/** Uppercase state word under the percentage. */
fun downloadCardStateWord(state: DownloadCardState): String = when (state) {
    DownloadCardState.Running -> "RUNNING"
    DownloadCardState.Paused -> "PAUSED"
    DownloadCardState.Failed -> "FAILED"
    DownloadCardState.Queued -> "QUEUED"
    DownloadCardState.Waiting -> "WAITING"
    DownloadCardState.Done -> "DONE"
    DownloadCardState.Cancelled -> "CANCELLED"
}

/**
 * Whole-number percentage, or null when the total is unknown (the
 * card shows an em dash and an indeterminate bar — never a fake %).
 * A done row always reads 100.
 */
fun downloadCardPercent(
    downloadedBytes: Long,
    totalBytes: Long?,
    state: DownloadCardState,
): Int? {
    if (state == DownloadCardState.Done) return 100
    val total = totalBytes?.takeIf { it > 0 } ?: return null
    return (downloadedBytes.toDouble() / total.toDouble() * 100.0)
        .roundToInt()
        .coerceIn(0, 100)
}

/** Aggregate fill fraction 0f..1f; 0f when the total is unknown. */
fun downloadCardFraction(downloadedBytes: Long, totalBytes: Long?): Float {
    val total = totalBytes?.takeIf { it > 0 } ?: return 0f
    return (downloadedBytes.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
}

/**
 * "1m 42s left" from remaining bytes and the live rate. Null when
 * the total is unknown or the rate is zero — the card then shows
 * size/speed only, never an invented time.
 */
fun downloadCardEtaText(
    downloadedBytes: Long,
    totalBytes: Long?,
    bytesPerSecond: Long,
): String? {
    val total = totalBytes?.takeIf { it > 0 } ?: return null
    if (bytesPerSecond <= 0) return null
    val remaining = (total - downloadedBytes).coerceAtLeast(0)
    if (remaining == 0L) return null
    val seconds = ceil(remaining.toDouble() / bytesPerSecond.toDouble()).toLong()
    return when {
        seconds < 60 -> "${seconds}s left"
        seconds < 3_600 -> "${seconds / 60}m ${seconds % 60}s left"
        else -> "${seconds / 3_600}h ${(seconds % 3_600) / 60}m left"
    }
}

/** Tile category from the real extension (never a generic guess). */
fun downloadFileKind(extension: String): DownloadFileKind =
    when (extension.lowercase(Locale.US).trim().trimStart('.')) {
        "mp4", "mkv", "webm", "mov", "avi", "ts", "m4v", "3gp", "wmv", "flv", "mpg", "mpeg" ->
            DownloadFileKind.Video
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "wma" -> DownloadFileKind.Audio
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst" -> DownloadFileKind.Archive
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub", "csv" ->
            DownloadFileKind.Doc
        "apk", "aab", "xapk", "apks" -> DownloadFileKind.App
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "avif" -> DownloadFileKind.Image
        else -> DownloadFileKind.File
    }

/**
 * The part fractions the bar draws: live worker percents win while
 * running; the durable segment-table fractions take over when held.
 * Both empty means no part data is known (the caller falls back to
 * the aggregate look for a genuinely parallel row).
 */
fun downloadCardPartFractions(
    livePerPart: Map<Int, Float>,
    durableParts: List<Float>,
): List<Float> =
    if (livePerPart.isNotEmpty()) {
        livePerPart.entries.sortedBy { it.key }.map { it.value.coerceIn(0f, 1f) }
    } else {
        durableParts.map { it.coerceIn(0f, 1f) }
    }

/**
 * Groups part fractions into at most [maxBins] visual bins. A
 * 128-connection download cannot draw 128 boxes in a phone-width
 * card; contiguous parts average into one bin so the bar stays
 * readable while the meta line still names the real part count.
 */
fun downloadCardPartBins(fractions: List<Float>, maxBins: Int = 16): List<Float> {
    if (fractions.isEmpty() || maxBins <= 0) return emptyList()
    if (fractions.size <= maxBins) return fractions
    return (0 until maxBins).map { bin ->
        val start = bin * fractions.size / maxBins
        val end = ((bin + 1) * fractions.size / maxBins).coerceAtLeast(start + 1)
        fractions.subList(start, end.coerceAtMost(fractions.size)).average().toFloat()
    }
}

/**
 * Film-strip tick fills for a playlist: [ticks] visual ticks, each
 * 0f..1f, derived from the exact done/total counts (the meta line
 * carries the exact numbers; 431 literal ticks would be noise).
 */
fun downloadCardTickFractions(done: Int, total: Int, ticks: Int = 44): List<Float> {
    if (total <= 0 || ticks <= 0) return emptyList()
    val filled = done.coerceIn(0, total).toFloat() / total.toFloat() * ticks
    return (0 until ticks).map { index -> (filled - index).coerceIn(0f, 1f) }
}

/** Display host for the card's sub-line; empty when unparseable. */
fun downloadCardHost(url: String): String =
    runCatching { URI(url.trim()).host }.getOrNull()?.lowercase(Locale.US).orEmpty()

/**
 * Done-row date: "Today, 9:41 AM", "Yesterday, 9:41 AM", else
 * "12 Dec, 9:41 AM" (with the year when it differs). Null for a
 * missing timestamp — the card omits the date instead of guessing.
 */
fun downloadCardDoneDateText(
    updatedAtMs: Long,
    nowMs: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
): String? {
    if (updatedAtMs <= 0L) return null
    val then = Calendar.getInstance(timeZone).apply { timeInMillis = updatedAtMs }
    val now = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
    val time = String.format(
        Locale.US,
        "%d:%02d %s",
        then.get(Calendar.HOUR).let { if (it == 0) 12 else it },
        then.get(Calendar.MINUTE),
        if (then.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM",
    )
    fun sameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        sameDay(then, now) -> "Today, $time"
        sameDay(then, yesterday) -> "Yesterday, $time"
        then.get(Calendar.YEAR) == now.get(Calendar.YEAR) -> String.format(
            Locale.US,
            "%d %s, %s",
            then.get(Calendar.DAY_OF_MONTH),
            MONTHS[then.get(Calendar.MONTH)],
            time,
        )
        else -> String.format(
            Locale.US,
            "%d %s %d, %s",
            then.get(Calendar.DAY_OF_MONTH),
            MONTHS[then.get(Calendar.MONTH)],
            then.get(Calendar.YEAR),
            time,
        )
    }
}

private val MONTHS = listOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)
