package com.dreamsofts.neodm.logging

import android.content.Context
import android.os.Build
import android.util.Log
import com.dreamsofts.neodm.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

/** Log levels (spec 017, §2): Verbose / Debug / Info / Warn / Error. */
enum class LogLevel(val label: String, val androidLevel: Int) {
    VERBOSE("V", Log.VERBOSE),
    DEBUG("D", Log.DEBUG),
    INFO("I", Log.INFO),
    WARN("W", Log.WARN),
    ERROR("E", Log.ERROR),
}

/** Log tags (spec 017, §2): one per area, so the screen can filter. */
object LogTags {
    const val ENGINE = "engine"
    const val BROWSER = "browser"
    const val NETWORK = "network"
    const val DOWNLOAD = "download"
    const val UI = "ui"
    const val SETTINGS = "settings"

    /**
     * Uncaught-exception crashes (phone verdict #3 §D): the
     * [CrashHandler] writes the crash stack here so the Debug logs
     * screen can filter to it and the export carries it.
     */
    const val CRASH = "crash"

    /**
     * Low-memory pressure (phone verdict #3, Bug A diagnostics,
     * Lane C): the application-level trim-memory / low-memory lines
     * land here, so a crash preceded by an LMK kill is diagnosable
     * from the export — the trim lines sit next to the last stage
     * in the replayed log.
     */
    const val MEMORY = "memory"

    /** All tags, in the order the Debug logs screen shows them. */
    val ALL = listOf(ENGINE, BROWSER, NETWORK, DOWNLOAD, UI, SETTINGS, CRASH, MEMORY)
}

/** One captured log line. */
data class LogEntry(
    val timeMillis: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
) {
    /** `07:52:11.204 I/download: Started: ubuntu-24.04-desktop.iso`. */
    fun format(): String = "${NeoLog.formatTime(timeMillis)} ${level.label}/$tag: $message"
}

/** Device + app identity, printed at the top of every export. */
data class DeviceInfo(
    val appVersion: String,
    val versionCode: Long,
    val androidVersion: String,
    val apiLevel: Int,
    val deviceModel: String,
    val abi: String,
    /**
     * System WebView version (spec 023 B-03 — the video player
     * diagnosis: MSE/HLS playback depends on the WebView build, so
     * a black player is only diagnosable with this line). Null when
     * the caller cannot query the package (unit tests, no WebView).
     */
    val webViewVersion: String? = null,
    /**
     * The current tab's WebView settings (spec 025 Batch A, §1) —
     * the mixed-content mode, the media-gesture flag, the
     * third-party-cookie flag and the UA string. Null when no tab
     * is open (unit tests, no browser). Proves the configuration a
     * bug report was taken with.
     */
    val webViewSettings: WebViewSettingsSnapshot? = null,
)

/**
 * The WebView settings snapshot (spec 025 Batch A, §1): the four
 * settings a bug report needs to prove — mixed content, media
 * gesture, third-party cookies, UA — plus (spec 025 Batch E, §4)
 * whether the service-worker download bridge is installed on the
 * current tab (an "SW site doesn't download" report is only
 * diagnosable with this line).
 */
data class WebViewSettingsSnapshot(
    val mixedContentMode: String,
    val mediaPlaybackRequiresUserGesture: Boolean,
    val thirdPartyCookies: Boolean,
    val userAgent: String,
    val serviceWorkerBridgeInstalled: Boolean = false,
) {
    /** `mixed-content=NEVER_ALLOW, gesture=true, third-party-cookies=true, UA=…, sw-bridge=true`. */
    fun format(): String =
        "WebView settings: mixed-content=$mixedContentMode, " +
            "gesture=$mediaPlaybackRequiresUserGesture, " +
            "third-party-cookies=$thirdPartyCookies, UA=$userAgent, " +
            "sw-bridge=$serviceWorkerBridgeInstalled"
}

/**
 * The debug log (spec 017, §2): the single place for debugging.
 *
 * Every call lands in three places: the in-memory ring buffer (last
 * [MAX_ENTRIES] lines, what the Debug logs screen shows and exports),
 * the rotating log file (1 MB, current + 1 backup, in
 * `filesDir/logs/`), and logcat (for developers). The buffer is
 * always on; the file starts once [init] runs (NeoDMApplication
 * calls it at cold start). [init] replays the file's last lines
 * back into the buffer, so a relaunch after a process death still
 * shows the previous session's lines — including the crash entry —
 * on the screen and in the export. A logging failure never crashes
 * the app — the file write and the logcat mirror are both guarded.
 * Logs only: no upload, no auto-send, no analytics.
 */
object NeoLog {
    const val MAX_ENTRIES = 500
    const val MAX_FILE_BYTES = 1_048_576L // 1 MB
    private const val LOG_FILE_NAME = "neodm-log.txt"
    private const val BACKUP_FILE_NAME = "neodm-log.1.txt"

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val fileNameFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>()
    private val _entriesFlow = MutableStateFlow<List<LogEntry>>(emptyList())

    /** Live snapshot of the buffer, for the Debug logs screen. */
    val entriesFlow: StateFlow<List<LogEntry>> = _entriesFlow.asStateFlow()

    @Volatile
    private var fileDir: File? = null

    /** Test hook: smaller caps for rotation tests (same module only). */
    internal var maxEntries: Int = MAX_ENTRIES
    internal var maxFileBytes: Long = MAX_FILE_BYTES

    /** Production init (NeoDMApplication.onCreate): the rotating file starts at cold start. */
    fun init(context: Context) {
        fileDir = File(context.filesDir, "logs").apply { mkdirs() }
        // The previous session's lines survive a process death in
        // the file even though the buffer died with it — replay
        // them so the screen and the export show the crash entry +
        // last stage, not just post-relaunch lines.
        replayFromFiles()
    }

    /** Test init: a temp dir (null = memory only) + small caps. Resets the buffer. */
    fun initForTest(dir: File?, maxEntries: Int = MAX_ENTRIES, maxFileBytes: Long = MAX_FILE_BYTES) {
        synchronized(lock) {
            fileDir = dir?.apply { mkdirs() }
            this.maxEntries = maxEntries
            this.maxFileBytes = maxFileBytes
            buffer.clear()
            _entriesFlow.value = emptyList()
            replayFromFiles()
        }
    }

    /**
     * The logs dir [init]/[initForTest] set, or null before init.
     * [LastStageMarker] derives its file from this dir, so
     * `record()` works after `NeoLog.init(context)` with no extra
     * init call — the marker and the rotating file always live
     * together.
     */
    internal fun logsDir(): File? = fileDir

    fun v(tag: String, message: String) = log(LogLevel.VERBOSE, tag, message)
    fun d(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun w(tag: String, message: String) = log(LogLevel.WARN, tag, message)
    fun e(tag: String, message: String) = log(LogLevel.ERROR, tag, message)

    fun log(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(System.currentTimeMillis(), level, tag, message)
        synchronized(lock) {
            buffer.addLast(entry)
            while (buffer.size > maxEntries) buffer.removeFirst()
            _entriesFlow.value = buffer.toList()
            appendToFile(entry)
        }
        // Mirror to logcat for developers. Guarded: the android.jar
        // stub throws in plain JVM unit tests.
        runCatching { Log.println(level.androidLevel, "NeoDM/$tag", message) }
    }

    /** Snapshot of the buffer, oldest first. */
    fun entries(): List<LogEntry> = synchronized(lock) { buffer.toList() }

    fun size(): Int = synchronized(lock) { buffer.size }

    /**
     * Clears the buffer and truncates the log files. The last-stage
     * marker file is deliberately NOT deleted: it records the last
     * death/stage, not the log content — a user clearing the logs
     * must not erase the one line that names where the app died.
     */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entriesFlow.value = emptyList()
            runCatching { currentLogFile()?.delete() }
            runCatching { backupLogFile()?.delete() }
        }
    }

    /** The export: device/app header + last stage + the buffered lines, oldest first. */
    fun exportText(info: DeviceInfo = deviceInfo()): String = buildString {
        append(formatHeader(info))
        // The marker names the last stage even if the buffer replay
        // missed it (e.g. the log file itself was rotated away) —
        // the owner's export always says where the tab was.
        appendLine("Last stage: ${LastStageMarker.readLast() ?: "none recorded"}")
        for (entry in entries()) appendLine(entry.format())
    }

    /** The real device + app identity (production only — Build is a stub in unit tests). */
    fun deviceInfo(
        webViewVersion: String? = null,
        webViewSettings: WebViewSettingsSnapshot? = webViewSettingsProvider?.invoke(),
    ): DeviceInfo = DeviceInfo(
        appVersion = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE.toLong(),
        androidVersion = Build.VERSION.RELEASE ?: "unknown",
        apiLevel = Build.VERSION.SDK_INT,
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown",
        webViewVersion = webViewVersion,
        webViewSettings = webViewSettings,
    )

    /**
     * The current tab's WebView settings, for the export header
     * (spec 025 Batch A, §1). Set by the browser host (it owns the
     * WebView); null until then (unit tests, no browser). Read
     * lazily by [deviceInfo] so the export always carries the live
     * settings, not a stale copy.
     */
    var webViewSettingsProvider: (() -> WebViewSettingsSnapshot?)? = null

    /** Pure header builder (tested): the export's first lines. */
    fun formatHeader(info: DeviceInfo, exportedAtMillis: Long = System.currentTimeMillis()): String = buildString {
        appendLine("NeoDM ${info.appVersion} (build ${info.versionCode})")
        appendLine("Android ${info.androidVersion} (API ${info.apiLevel})")
        appendLine("Device: ${info.deviceModel}")
        appendLine("ABI: ${info.abi}")
        info.webViewVersion?.let { appendLine("WebView: $it") }
        info.webViewSettings?.let { appendLine(it.format()) }
        appendLine("Exported: ${formatDateTime(exportedAtMillis)}")
        appendLine("---")
    }

    /** `neodm-logs-20261201-074000.txt`. */
    fun logFileName(nowMillis: Long = System.currentTimeMillis()): String =
        "neodm-logs-" + Instant.ofEpochMilli(nowMillis)
            .atZone(ZoneId.systemDefault()).format(fileNameFormatter) + ".txt"

    /** Pure filter for the screen (and its tests): null level/tag = all; blank query = all. */
    fun filterEntries(
        entries: List<LogEntry>,
        level: LogLevel?,
        tag: String?,
        query: String,
    ): List<LogEntry> {
        val q = query.trim()
        return entries.filter { entry ->
            (level == null || entry.level == level) &&
                (tag == null || entry.tag == tag) &&
                (q.isEmpty() || entry.message.contains(q, ignoreCase = true) ||
                    entry.tag.contains(q, ignoreCase = true))
        }
    }

    /** Drops a URL's query + fragment (auth tokens live there) before it is logged. */
    fun sanitizeUrl(url: String): String = runCatching {
        val uri = URI(url)
        val base = StringBuilder()
        if (uri.scheme != null) base.append(uri.scheme).append("://")
        if (uri.authority != null) base.append(uri.authority)
        if (uri.path != null) base.append(uri.path)
        val out = base.toString()
        if (out.isBlank()) url else out
    }.getOrElse { url.take(200) }

    /**
     * Host only, for tab-load lifecycle lines (phone verdict #3 §D):
     * the stage + tab id + host is all the next crash diagnosis
     * needs — never the query string (tokens), never the path
     * (page content). `"-"` when the URL has no host (home,
     * about:blank, malformed).
     */
    fun hostOf(url: String): String = runCatching { URI(url).host }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: "-"

    fun formatTime(timeMillis: Long): String =
        Instant.ofEpochMilli(timeMillis).atZone(ZoneId.systemDefault()).format(timeFormatter)

    private fun formatDateTime(timeMillis: Long): String =
        Instant.ofEpochMilli(timeMillis).atZone(ZoneId.systemDefault()).format(dateTimeFormatter)

    private fun currentLogFile(): File? = fileDir?.let { File(it, LOG_FILE_NAME) }
    private fun backupLogFile(): File? = fileDir?.let { File(it, BACKUP_FILE_NAME) }

    /** Appends one line; rotates (current → backup) when the cap is hit. Lock is held. */
    private fun appendToFile(entry: LogEntry) {
        val file = currentLogFile() ?: return
        runCatching {
            val line = entry.format() + "\n"
            val bytes = line.toByteArray(Charsets.UTF_8)
            if (file.exists() && file.length() + bytes.size > maxFileBytes) {
                val backup = backupLogFile()
                backup?.delete()
                if (backup != null) file.renameTo(backup)
            }
            file.appendBytes(bytes)
        }
    }

    /**
     * Replays the rotating log file into the buffer at init
     * (phone verdict #3, Bug A — Lane B). The buffer dies with the
     * process, but the file survives it: without this, the owner's
     * next Debug-logs export after a crash held only
     * post-relaunch lines — the crash entry + last stage were in
     * the file but never reached the export.
     *
     * The backup file holds the OLDER lines (rotation moves the
     * current file there), so it is replayed first, then the
     * current file; only the last [maxEntries] lines survive,
     * oldest first, so ordering + [entriesFlow] stay correct. A
     * missing file replays nothing; a corrupt file replays only
     * its parseable lines; this never throws out of init.
     *
     * Multi-line messages (a crash stack trace spans many file
     * lines) are re-joined: a line that does not match the entry
     * header is a continuation of the previous entry.
     */
    private fun replayFromFiles() {
        runCatching {
            val parsed = ArrayList<LogEntry>()
            var pendingTime = 0L
            var pendingLevel = LogLevel.INFO
            var pendingTag = ""
            var pendingMessage: StringBuilder? = null
            fun flush() {
                pendingMessage?.let {
                    parsed.add(LogEntry(pendingTime, pendingLevel, pendingTag, it.toString()))
                }
                pendingMessage = null
            }
            // Backup first (older), current second (newer).
            val files = listOfNotNull(backupLogFile(), currentLogFile())
            for (file in files) {
                if (!file.exists()) continue
                file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        val header = parseReplayLine(line)
                        if (header != null) {
                            flush()
                            pendingTime = header.timeMillis
                            pendingLevel = header.level
                            pendingTag = header.tag
                            pendingMessage = StringBuilder(header.message)
                        } else if (pendingMessage != null) {
                            pendingMessage!!.append('\n').append(line)
                        }
                        // A line before any header is a corrupt
                        // head: dropped, never fatal.
                    }
                }
            }
            flush()
            val tail = if (parsed.size > maxEntries) {
                parsed.subList(parsed.size - maxEntries, parsed.size)
            } else {
                parsed
            }
            synchronized(lock) {
                for (entry in tail) {
                    buffer.addLast(entry)
                    while (buffer.size > maxEntries) buffer.removeFirst()
                }
                _entriesFlow.value = buffer.toList()
            }
        }
    }

    /** One parsed file line: `HH:mm:ss.SSS L/tag: message`. Null when the line is not a header. */
    private fun parseReplayLine(line: String): ReplayHeader? {
        val match = replayLineRegex.matchEntire(line) ?: return null
        return runCatching {
            // groupValues, not destructuring: Destructured only
            // exposes a fixed small number of components.
            val g = match.groupValues
            val level = LogLevel.values().firstOrNull { it.label == g[5] } ?: return null
            ReplayHeader(
                resolveReplayTime(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt()),
                level,
                g[6],
                g[7],
            )
        }.getOrNull()
    }

    /**
     * A file line carries only the time of day — the date is
     * recovered as today, unless that lands in the future, in
     * which case the line was written yesterday (midnight rollover
     * between the write and this replay).
     */
    private fun resolveReplayTime(hour: Int, minute: Int, second: Int, millis: Int): Long {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        var instant = LocalDateTime.of(
            LocalDate.now(zone),
            LocalTime.of(hour, minute, second, millis * 1_000_000),
        ).atZone(zone).toInstant().toEpochMilli()
        if (instant > now) instant -= 24 * 60 * 60 * 1000L
        return instant
    }

    /** A parsed replay header (the first line of one log entry). */
    private data class ReplayHeader(
        val timeMillis: Long,
        val level: LogLevel,
        val tag: String,
        val message: String,
    )

    /** Matches one [LogEntry.format] line (message = rest of the line). */
    private val replayLineRegex =
        Regex("""^(\d{2}):(\d{2}):(\d{2})\.(\d{3}) ([VDIWE])/([^:\s]+): (.*)$""")
}
