package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.PlaylistSegmentDao
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.Source
import okio.buffer
import okio.source

/**
 * The playlist row encoding (Phase 5.3, data-model §1.2): the v4
 * schema is frozen — no migration in Phase 5 — so the two values a
 * segment needs beyond the entity's columns ride inside the two
 * TEXT reference columns, newline-separated. A URI never contains a
 * literal newline, so the split is unambiguous.
 *
 * - `keyRef`: `"<keyUri>\n<keyIvHex>"` when the segment is encrypted
 *   (the IV hex is always present when a key URI is — the parser
 *   derives the sequence IV when the manifest states none), null
 *   when clear. The VALUE is never the key bytes: the key is fetched
 *   per segment and held in memory only (G-9).
 * - `initSegmentRef`: `"<initUrl>"` normally, `"<initUrl>\n<start>-<end>"`
 *   when the manifest serves the init segment as a byte range
 *   (HLS `EXT-X-MAP` `BYTERANGE`).
 *
 * The alternative (a v4→v5 migration adding `keyIvHex` /
 * `initSegmentByteRange` columns) is recorded in `logs/compile-5-3.md`:
 * it would collide with spec 011's planned v4→v5 migration, and the
 * spec's own wording calls `keyRef` an "opaque reference". If a later
 * phase takes the v5 slot for other reasons, this encoding can move
 * into real columns without changing the downloader's behaviour.
 */
internal object PlaylistSegmentCodec {

    /**
     * B8 (CP-AUDIO, P0-ENG-3): the audio-leg index base. The
     * `playlist_segments` schema is v4-frozen (no migration in
     * Phase 5), so the leg a segment belongs to rides in the index
     * itself — the same precedent as `keyRef` / `initSegmentRef`,
     * which carry extra values inside frozen TEXT columns. Video
     * segments keep indices `0..n-1`; audio segments are stored at
     * `AUDIO_INDEX_BASE + i`. The composite PK (`downloadId`,
     * `segmentIndex`) stays unique, `getSegments` still returns
     * video-first-then-audio in index order (the old flat order),
     * and every leg-agnostic reader (retry, watchdog, progress,
     * preflight floor) works unchanged — only the join and the
     * remux split on the base. A playlist with over a million
     * segments per leg does not exist; the base is far above any
     * real count and far below `Int.MAX_VALUE`.
     */
    const val AUDIO_INDEX_BASE: Int = 1_000_000

    /** True when [index] names an audio-leg segment. */
    fun isAudioIndex(index: Int): Boolean = index >= AUDIO_INDEX_BASE

    /** The stored index for the audio segment at position [index]. */
    fun audioSegmentIndex(index: Int): Int = AUDIO_INDEX_BASE + index

    fun encodeKey(keyUri: String, keyIvHex: String): String = "$keyUri\n$keyIvHex"

    /** Returns (keyUri, keyIvHex?) — the IV is null only for a bare legacy value. */
    fun decodeKey(keyRef: String?): Pair<String, String?>? {
        if (keyRef == null) return null
        val parts = keyRef.split("\n", limit = 2)
        return parts[0] to parts.getOrNull(1)
    }

    fun encodeInit(url: String, range: LongRange?): String =
        if (range == null) url else "$url\n${range.first}-${range.last}"

    /** Returns (initUrl, range?) — the range is null for a plain URL. */
    fun decodeInit(initRef: String?): Pair<String, LongRange?>? {
        if (initRef == null) return null
        val parts = initRef.split("\n", limit = 2)
        val range = parts.getOrNull(1)?.let { spec ->
            val bounds = spec.split("-", limit = 2)
            val start = bounds.getOrNull(0)?.toLongOrNull() ?: return null
            val end = bounds.getOrNull(1)?.toLongOrNull() ?: return null
            if (start > end) return null
            LongRange(start, end)
        }
        return parts[0] to range
    }

    /** Parses the entity's `byteRange` column (`"start-end"`) to a range. */
    fun decodeByteRange(byteRange: String?): LongRange? {
        if (byteRange == null) return null
        val bounds = byteRange.split("-", limit = 2)
        val start = bounds.getOrNull(0)?.toLongOrNull() ?: return null
        val end = bounds.getOrNull(1)?.toLongOrNull() ?: return null
        if (start > end) return null
        return LongRange(start, end)
    }

    fun encodeByteRange(range: LongRange): String = "${range.first}-${range.last}"
}

/** The engine side of the playlist seam (implemented by `EngineImpl`). */
interface PlaylistHost {

    /** Wraps a segment body in the engine's throttled read path (2.5). */
    fun throttled(source: Source, downloadId: Long): okio.BufferedSource

    /** The row's headers for a segment fetch (Referer / UA / Cookie / auth). */
    suspend fun headersFor(row: DownloadEntity): Map<String, String>

    /** True once a pause was requested for this download. */
    fun isPaused(downloadId: Long): Boolean

    /** True once a cancel was requested for this download. */
    fun isCancelled(downloadId: Long): Boolean

    /** True once the network policy asked this run to park. */
    fun isNetworkWait(downloadId: Long): Boolean

    /** The park reason the policy attached, if any. */
    fun networkWaitReason(downloadId: Long): NetworkWaitReason?

    /** Records bytes flowing, for the stall watchdog's liveness clock. */
    fun noteBytes(downloadId: Long)

    /** Emits a [DownloadEvent] for this download. */
    suspend fun emit(downloadId: Long, event: DownloadEvent)

    /**
     * B16 (CP-ENG-3): the non-suspending Progress emit for the
     * remux copy loop — the step's copy runs on the worker thread
     * with no suspension point, so its progress hook cannot call
     * the suspending [emit]. The default no-op keeps every existing
     * host compiling (the B4/B9/B10 precedent); the engine
     * overrides it with its non-suspending Progress emit.
     */
    fun emitProgressNow(downloadId: Long, event: DownloadEvent.Progress) {}

    /** Records one host-limit evidence event (−1 connection, floor 1). */
    suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String)

    /**
     * B9 (CP-ENG-1): records a raw `Retry-After` header for the host
     * of [url] (FR-013/T044) — the same bind the RANGE path applies
     * in `segmentAttempt`/`downloadAttempt` before classifying the
     * failure, so a Retry-After binds every worker to that host, not
     * just the one segment that saw it. Unparseable/missing →
     * absent. The default no-op keeps existing hosts compiling (the
     * B4 precedent); the engine overrides it, test fakes override
     * it to record the call.
     */
    suspend fun recordRetryAfterHeader(url: String, header: String?) {}

    /**
     * B9 (CP-ENG-1): the host gate (FR-013/T043) — suspends until
     * the host's not-before passes. A host with no recorded wait
     * starts at once. The default no-op keeps existing hosts
     * compiling (the B4 precedent); the engine overrides it.
     */
    suspend fun awaitHostGate(url: String) {}

    /**
     * B4 (CP-403, P0-ENG-1): records that this row's Referer is poison
     * for its host — later [headersFor] calls strip Referer+Cookie
     * (the probe rule). The engine records the row in its
     * `refererStrippedRowIds`; the default no-op keeps existing hosts
     * compiling (the test fakes override it to record the call).
     */
    fun noteRefererStripped(downloadId: Long) {}

    /**
     * CI-fix-38 (Fix 1c): registers (or clears, with null) an
     * in-flight segment open attempt — the run-5 `pendingCall` for
     * the playlist path, which previously never registered one, so a
     * segment stalled in its blocking open could not be woken by a
     * pause. The engine holds it on the worker handle, where
     * `pause()` cancels it alongside the single-stream attempt.
     */
    fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?)

    /**
     * B10 (CP-ENG-2): the run's shared set of in-flight playlist
     * transfer cancels — every open-attempt cancel and every open
     * connection's body cancel, registered here as the transfer
     * starts and removed when it ends. The stall watchdog cancels
     * this set on a stall (Batch 0); `pause()` / `cancel()` cancel
     * it too, so a pause during N parallel opens wakes all N — the
     * single `pendingCall` slot above can only ever hold the latest
     * open (P1-ENG-3). The default is a fresh per-run set (the
     * hermetic tests' hosts never share it with a pause caller);
     * the engine returns its worker handle's set, so the pause path
     * and the run share the same instance.
     */
    fun playlistCancels(): MutableSet<() -> Unit> = ConcurrentHashMap.newKeySet()

    /**
     * B10 (CP-ENG-2): persists the playlist row's `downloadedBytes`
     * at a segment-DONE commit — the exact sum of the DONE segment
     * temp lengths (see `PlaylistProgress.doneBytes`), never an
     * increment. The call lands AFTER the DAO DONE commit (the
     * segment is DONE in the table before the row claims its bytes).
     * The default no-op keeps existing hosts compiling (the B4/B9
     * precedent); the engine writes the targeted single-column
     * `setDownloadedBytes`, never a whole-row update.
     */
    suspend fun persistPlaylistProgress(downloadId: Long, downloadedBytes: Long) {}
}

/** The outcome of one playlist run, mapped by the engine to its finalizers. */
sealed interface PlaylistOutcome {
    /**
     * Every segment is DONE and the `.part` is joined — publish may run.
     * [remuxed] is true when the `.part` is the remuxed MP4 (Phase 5.4);
     * false keeps the original container, with [remuxReason] naming why.
     * [audioLegPending] (B8, CP-AUDIO) is true when the pair remux
     * was refused (or no remux step was wired) with an audio leg on
     * disk — the video leg publishes as-is and the engine marks the
     * row `conversionNeeded` for the FFmpeg pass, exactly like the
     * direct-download A/V refusal. False for video-only downloads
     * (no audio leg exists) and when the pair muxed.
     * [keptExtension] (B23, 2026-12-12) is the sniffed honest
     * extension of a kept original (`.ts` / `.mp4`), so the engine
     * publishes it under a name that does not lie and marks the
     * row `conversionNeeded` on ANY kept original — conversion
     * failure is never silent again.
     */
    data class AllDone(
        val remuxed: Boolean = false,
        val remuxReason: String? = null,
        val audioLegPending: Boolean = false,
        val keptExtension: String? = null,
    ) : PlaylistOutcome

    /**
     * Paused (user, or disk-full with [reason] `OUT_OF_SPACE`).
     * [detail] is human-readable context for the pause — the
     * preflight floor that refused the run (B7) — never a machine
     * key: the reason string stays exactly `OUT_OF_SPACE` for the
     * 2.12 auto-resume match and the UI mapping (both pinned).
     */
    data class Paused(val reason: String? = null, val detail: String? = null) : PlaylistOutcome

    /** Cancelled by the user. */
    data object Cancelled : PlaylistOutcome

    /** The network policy parked this run. */
    data class NetworkWait(val reason: NetworkWaitReason?) : PlaylistOutcome

    /** Terminal failure with the engine's reason string. */
    data class Failed(val reason: String) : PlaylistOutcome

    /** The retry episode is exhausted — queue end, not FAILED (2.4). */
    data class EpisodeExhausted(val reason: String) : PlaylistOutcome

    /** A segment URL expired (410) — the refresh flow owns the link now. */
    data object LinkExpired : PlaylistOutcome
}

/**
 * Playlist download coordinator (Phase 5.3, FR-518–FR-526,
 * contracts §10, T115/T116/T118/T119/T120). One download = one
 * segment list from `playlist_segments` (the single source of truth,
 * §10.2); finished segments are never re-fetched; resume is
 * segment-level.
 *
 * - Parallelism is capped by `DeviceProfile.hlsParallelSegments`
 *   (LOW 3 / MID 6 / HIGH 8, §10.3) via a semaphore.
 * - Segment reads go through the engine's throttled read path
 *   (§10.5, T118) and the run happens inside the worker, so the 2.8
 *   execution ladder governs when playlist work runs.
 * - Preflight (T119, FR-524, G-8): the run-time check is the
 *   estimate-scaled floor (B7: `max(64 MiB, estimate)` from the DONE
 *   segments, 512 MiB only when the size is genuinely unknown; the
 *   estimate-based ~3× check runs at enqueue, where the picker
 *   estimate exists); free space is re-checked before every segment,
 *   and a low-water mark (max(64 MiB, 10% of the floor)) pauses with
 *   `OUT_OF_SPACE` — the 2.12 auto-resume watches for space returning.
 * - Segment retry follows the 2.4 taxonomy (T120): retryable vs
 *   fatal, `Retry-After` honoured, a fatally failed segment fails the
 *   download with the reason.
 * - Durability follows the 2.3 rule (G-12): bytes → `force()` (fsync)
 *   → only then the DAO `DONE` commit. A segment is fetched whole
 *   (no partial resume inside a segment): a partial temp file is
 *   simply re-fetched on the next attempt.
 * - Live recording (FR-511): the row's `liveRecording` flag is set at
 *   enqueue and never changed here. This chunk downloads the window
 *   listed at enqueue; continuous re-extraction (new segments as the
 *   playlist grows) rides the 5.5 refresh mechanism — see
 *   `logs/compile-5-3.md`. The flag is honoured as "record the listed
 *   window", never silently extended.
 *
 * The downloader never touches the engine's private state: every
 * engine capability arrives through [PlaylistHost] / [PlaylistSegmentSource].
 */
class PlaylistDownloader(
    private val playlistDao: PlaylistSegmentDao,
    private val partDir: File,
    private val deviceProfile: DeviceProfile,
    private val spacePreflight: SpacePreflight,
    private val bufferPool: BufferPool,
    private val source: PlaylistSegmentSource,
    private val host: PlaylistHost,
    /**
     * Phase 5.4 (T124–T127): the remux step, run after the join.
     * Null = no remux wired (tests that do not construct one): the
     * joined `.part` publishes as-is. Production wires the
     * `MediaExtractor` → `MediaMuxer` step via the engine.
     */
    private val remuxStep: RemuxStep? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    private val random: () -> Double = Math::random,
    // Build-15 phone verdict (Bug A): the no-byte stall rule for the
    // playlist path. The download client runs with `readTimeout = 0`
    // by design — the 20 s rule is owned entirely by StallWatchdog,
    // and the RANGE / single-stream paths start one per attempt, but
    // this path never did: a segment open that never returned headers
    // (or a body that never delivered bytes) blocked forever at 0
    // bytes RUNNING. The run now watches
    // [PlaylistProgress.lastByteAtMs] and cancels every in-flight
    // open when the threshold passes; the cancelled open surfaces as
    // a retryable IOException, so the run backs off and eventually
    // fails with a reason instead of stalling silently.
    private val stallWatchdogThresholdMs: Long = StallWatchdog.DEFAULT_THRESHOLD_MS,
    // Diagnostic sink for the playlist path's transfer lines
    // ("Playlist segment open / retry / stall"), mirroring the RANGE
    // path's `NeoDM/transfer` lines. Production wires
    // `healLog::logDiagnostic`; the default no-op keeps unit tests
    // quiet unless they pass a collector.
    private val logDiagnostic: (tag: String, message: String) -> Unit = { _, _ -> },
) {

    companion object {
        /** Run-time preflight floor (G-8): 512 MiB when no estimate exists. */
        const val PREFLIGHT_FLOOR_BYTES: Long = 512L * 1024 * 1024

        /** Low-water pause margin: max(64 MiB, 10% of the floor). */
        const val LOW_WATER_MIN_BYTES: Long = 64L * 1024 * 1024

        /**
         * B7 (CP-ENG-6): the run-time size estimate for a playlist,
         * derived from the segments already on disk — the average DONE
         * segment size × the segment count (HLS segments are
         * near-uniform, so the average is a sound estimate for a
         * floor heuristic). Null when no segment is DONE yet: the
         * size is then genuinely unknown and the flat floor applies.
         * The picker estimate exists only at enqueue (it is not
         * persisted on the row), so this is the only estimate the
         * run-time path can ever see.
         */
        fun estimateTotalBytes(segments: List<PlaylistSegmentEntity>): Long? {
            val done = segments.filter { it.state == SegmentState.DONE }
            if (done.isEmpty()) return null
            val doneBytes = done.sumOf { File(it.tempFile).length() }
            val average = doneBytes / done.size
            return average.timesSaturating(segments.size.toLong())
        }

        /**
         * B7 (CP-ENG-6): the run-time preflight floor — the estimate
         * when one exists (`max(64 MiB, estimate)`), else the flat
         * 512 MiB floor. The engine's 2.12 auto-resume uses this same
         * function for its margin, so a playlist the auto-resume
         * restarts always passes the floor check it is about to meet
         * (no resume → pause flip-flop).
         */
        fun runTimeFloorBytes(segments: List<PlaylistSegmentEntity>): Long =
            estimateTotalBytes(segments)?.let { maxOf(LOW_WATER_MIN_BYTES, it) }
                ?: PREFLIGHT_FLOOR_BYTES

        private fun Long.timesSaturating(factor: Long): Long =
            if (factor <= 0L) 0L
            else if (this > Long.MAX_VALUE / factor) Long.MAX_VALUE
            else this * factor
    }

    /**
     * Runs one playlist download to completion (or its outcome).
     * The row must already be RUNNING; the caller (the engine's
     * worker) owns the status transitions around this call.
     */
    suspend fun run(row: DownloadEntity): PlaylistOutcome {
        val id = row.id
        val segments = playlistDao.getSegments(id)
        if (segments.isEmpty()) return PlaylistOutcome.Failed("SEGMENT_MISSING")

        // Crash reconcile: a RUNNING segment was mid-flight when the
        // process died — its temp file may be partial, so it re-fetches
        // whole. A DONE segment whose temp file is gone re-fetches too
        // (its bytes are not on disk any more).
        for (segment in segments) {
            val temp = File(segment.tempFile)
            if (segment.state == SegmentState.RUNNING ||
                (segment.state == SegmentState.DONE && !temp.exists())
            ) {
                playlistDao.update(segment.copy(state = SegmentState.PENDING))
                // CI-fix-38 (Fix 1c): a RUNNING segment may belong to
                // a still-live worker (a pause zombie) writing that
                // temp right now — deleting it under that worker
                // corrupts its join (its copy reads a deleted file).
                // The temp is deleted anyway by streamToTemp when
                // THIS run fetches the segment, so only delete when
                // the segment was DONE (its temp is already gone, so
                // the delete is a no-op there).
                if (segment.state == SegmentState.DONE) {
                    runCatching { temp.delete() }
                }
            }
        }
        val reconciled = playlistDao.getSegments(id)

        // Preflight (T119): the floor check at run start — space may
        // have shrunk between enqueue and this run. B7 (CP-ENG-6):
        // the floor scales to the estimate when one exists (the
        // average DONE segment size × the segment count); the flat
        // 512 MiB floor applies only when no segment is DONE yet and
        // the size is genuinely unknown. The pause names the floor —
        // in the outcome detail and on the diagnostic sink — so the
        // phone log shows why a 5 MB clip was refused on a phone
        // with 400 MB free. The reason string itself stays exactly
        // "OUT_OF_SPACE": it is the machine key the 2.12 auto-resume
        // matches on and the UI maps to "Not enough space" (both
        // pinned by tests).
        val floorBytes = runTimeFloorBytes(reconciled)
        val freeBytes = spacePreflight.availableBytes(partDir)
        if (freeBytes < floorBytes) {
            val floorMiB = floorBytes / (1024 * 1024)
            val estimate = estimateTotalBytes(reconciled)
            val detail = if (estimate != null) {
                "needs $floorMiB MiB free (playlist ~${estimate / (1024 * 1024)} MiB)"
            } else {
                "needs $floorMiB MiB free (playlist size unknown)"
            }
            logDiagnostic(
                "NeoDM/transfer",
                "Playlist preflight pause id=$id free=${freeBytes}B floor=${floorBytes}B $detail",
            )
            return PlaylistOutcome.Paused("OUT_OF_SPACE", detail = detail)
        }

        val progress = PlaylistProgress(
            intervalMs = deviceProfile.progressTickIntervalMs,
            totalSegments = reconciled.size,
            doneBytesAtStart = reconciled
                .filter { it.state == SegmentState.DONE }
                .sumOf { File(it.tempFile).length() },
            nowMs = nowMs,
        )
        val pending = reconciled.filter { it.state != SegmentState.DONE }
        val semaphore = Semaphore(deviceProfile.hlsParallelSegments)
        // Build-15 phone verdict (Bug A): the download client runs
        // with readTimeout = 0 by design, so the stall watchdog owns
        // the 20 s rule — and this path never started one. A segment
        // open that never returned headers, or a body that never
        // delivered bytes, blocked forever at 0 bytes RUNNING. The
        // loop below watches the whole segment phase and RE-ARMS
        // after every fire (unlike the RANGE path's per-attempt
        // watchdog): each fire cancels every in-flight open and
        // resets the liveness clock, so a retried attempt that hangs
        // again gets its own full threshold instead of stalling the
        // run a second time. A cancelled open surfaces as a retryable
        // IOException, so the run backs off and eventually fails with
        // a reason.
        // B10 (CP-ENG-2): the SHARED cancel set — the same instance
        // pause() cancels (see [PlaylistHost.playlistCancels]), so a
        // pause during N parallel opens wakes all N. The old local
        // set was invisible to the engine (P1-ENG-3 precondition:
        // Batch 0's inFlightCancels covered only the watchdog).
        val inFlightCancels = host.playlistCancels()
        // B9 (CP-ENG-1): one host-limit evidence event per (run,
        // host) — eight parallel segments 429ing together are ONE
        // episode, not eight (FR-603: one event costs exactly one
        // connection). The set is created per run, so a resume
        // starts a fresh episode; the 5 s headerless bind rides on
        // the same call (see EnginePlaylistHost).
        val hostLimitEvidenceRecorded = ConcurrentHashMap.newKeySet<String>()
        val outcomes = try {
            coroutineScope {
                val stallChecker = StallWatchdog(stallWatchdogThresholdMs, clockMs = nowMs)
                val watchdogJob = launch {
                    while (isActive) {
                        delay(1_000)
                        if (stallChecker.isStalled(progress.lastByteAtMs)) {
                            val stalled = inFlightCancels.toList()
                            stalled.forEach { runCatching { it() } }
                            // B10 (CP-ENG-2, the B9-flagged cosmetic):
                            // during a retry backoff or a host-gate wait
                            // nothing is in flight, so the old line logged
                            // "cancelled 0 in-flight opens" every 20 s —
                            // noise that reads as a stall handled when
                            // nothing was. The backoff / retry lines
                            // already narrate the wait; log only when an
                            // open was actually cancelled.
                            if (stalled.isNotEmpty()) {
                                logDiagnostic(
                                    "NeoDM/transfer",
                                    "Playlist stall id=$id no bytes for ${stallWatchdogThresholdMs}ms, " +
                                        "cancelled ${stalled.size} in-flight opens",
                                )
                            }
                            progress.markStallHandled(nowMs())
                        }
                    }
                }
                try {
                    if (pending.isEmpty()) {
                        emptyList()
                    } else {
                        // B21 (build-16 phone verdict): collect segment
                        // outcomes in COMPLETION order, not segment
                        // order. The first decisive terminal outcome
                        // (Failed / LinkExpired) cancels the remaining
                        // workers at once — the old segment-order await
                        // let every sibling finish first, so a failure
                        // decided in the first seconds surfaced only
                        // after the whole playlist had transferred.
                        // EpisodeExhausted deliberately does not stop
                        // siblings: the run requeues either way, and
                        // more DONE segments help that next run.
                        val earlyTerminating = AtomicBoolean(false)
                        val deferreds = pending.map { segment ->
                            async {
                                semaphore.withPermit {
                                    fetchSegmentWithRetry(
                                        row, segment, progress, inFlightCancels,
                                        hostLimitEvidenceRecorded,
                                    )
                                }
                            }
                        }
                        // Completion notifications, not outcome sends:
                        // a worker cancelled before its body ever runs
                        // still completes its Deferred, so the
                        // supervisor can never wait for an outcome
                        // that will not be sent.
                        val completions = Channel<Int>(pending.size)
                        deferreds.forEachIndexed { index, deferred ->
                            deferred.invokeOnCompletion { completions.trySend(index) }
                        }
                        val collected = mutableListOf<SegmentRunOutcome>()
                        var decisive: SegmentRunOutcome? = null
                        repeat(pending.size) {
                            val index = completions.receive()
                            val outcome = try {
                                deferreds[index].await()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                // A worker cancelled while waiting for
                                // a semaphore permit (or before it
                                // started) has no outcome of its own.
                                // Name it from the host flags; when no
                                // user/policy flag is set this is our
                                // own early-termination cancel, and
                                // the precedence below ignores the
                                // synthetic Paused label in favour of
                                // the decisive outcome.
                                when {
                                    host.isCancelled(id) -> SegmentRunOutcome.Cancelled
                                    host.isPaused(id) -> SegmentRunOutcome.Paused()
                                    host.isNetworkWait(id) -> SegmentRunOutcome.NetworkWait
                                    earlyTerminating.get() -> SegmentRunOutcome.Paused()
                                    else -> throw e
                                }
                            }
                            collected += outcome
                            if (decisive == null &&
                                (outcome is SegmentRunOutcome.Failed ||
                                    outcome is SegmentRunOutcome.LinkExpired)
                            ) {
                                decisive = outcome
                                earlyTerminating.set(true)
                                logDiagnostic(
                                    "NeoDM/transfer",
                                    "Playlist early termination id=$id outcome=$outcome, " +
                                        "cancelling ${deferreds.count { it.isActive }} segment workers",
                                )
                                // Wake blocking opens/bodies first (a
                                // coroutine cancel cannot interrupt a
                                // blocking read), then cancel the jobs,
                                // then sweep the cancel set again for
                                // any open registered in between — only
                                // the NEW entries, so each cancel fires
                                // exactly once (B21 gate: the blind
                                // second sweep double-fired every
                                // cancel). DONE temps and DONE table
                                // states are untouched — a resume
                                // reuses them.
                                val firstSweep = inFlightCancels.toList()
                                firstSweep.forEach { runCatching { it() } }
                                deferreds.forEach { it.cancel() }
                                inFlightCancels.toList()
                                    .filter { it !in firstSweep }
                                    .forEach { runCatching { it() } }
                            }
                        }
                        // Structured completion: no segment worker
                        // outlives the supervisor, even one whose
                        // outcome was already collected.
                        deferreds.forEach { it.join() }
                        collected
                    }
                } finally {
                    watchdogJob.cancel()
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // B10 (CP-ENG-2): the job was cancelled while a segment
            // waited for a permit or while awaiting a child — the
            // flag outcome is the run's answer, exactly like the
            // retry-delay catch in fetchSegmentWithRetry (a user
            // decision beats every failure, so the precedence below
            // never needs to run). No flag set means no user or
            // policy decision cancelled this run (engine shutdown):
            // rethrow, so runWorker's catch leaves the row for
            // startup reconcile, exactly as before.
            if (host.isCancelled(id)) return PlaylistOutcome.Cancelled
            if (host.isPaused(id)) return PlaylistOutcome.Paused()
            if (host.isNetworkWait(id)) return PlaylistOutcome.NetworkWait(host.networkWaitReason(id))
            throw e
        }
        // The first decisive outcome wins, in this precedence: a user
        // decision (cancel / pause / network park) beats a failure;
        // a link expiry beats a plain failure (the refresh flow owns
        // it); a plain failure beats an exhausted episode.
        //
        // B21: user/policy decisions are read from the HOST FLAGS,
        // not from sibling outcome labels alone. Early termination
        // cancels siblings, and a sibling cancelled by us surfaces
        // as Paused (the fetch loop's no-flag default) — that label
        // must never override the Failed / LinkExpired outcome that
        // caused the cancellation. A Paused outcome carrying a
        // reason (OUT_OF_SPACE) is a genuine gate decision, not a
        // cancellation artifact, so it keeps its precedence. The
        // label-only fallbacks after the decisive outcomes cover a
        // run where every worker stopped without a decisive outcome
        // and without a flag (defensive; the flag checks above are
        // the normal path).
        if (host.isCancelled(id) ||
            (outcomes.any { it is SegmentRunOutcome.Cancelled } &&
                outcomes.none {
                    it is SegmentRunOutcome.Failed || it is SegmentRunOutcome.LinkExpired
                })
        ) {
            return PlaylistOutcome.Cancelled
        }
        val pausedReason = outcomes.filterIsInstance<SegmentRunOutcome.Paused>()
            .firstNotNullOfOrNull { it.reason }
        if (host.isPaused(id) || pausedReason != null) {
            return PlaylistOutcome.Paused(pausedReason)
        }
        if (host.isNetworkWait(id)) {
            return PlaylistOutcome.NetworkWait(host.networkWaitReason(id))
        }
        if (outcomes.any { it is SegmentRunOutcome.LinkExpired }) {
            return PlaylistOutcome.LinkExpired
        }
        val terminal = outcomes.filterIsInstance<SegmentRunOutcome.Failed>().firstOrNull()
        if (terminal != null) return PlaylistOutcome.Failed(terminal.reason)
        if (outcomes.any { it is SegmentRunOutcome.Paused }) {
            return PlaylistOutcome.Paused(pausedReason)
        }
        if (outcomes.any { it is SegmentRunOutcome.NetworkWait }) {
            return PlaylistOutcome.NetworkWait(host.networkWaitReason(id))
        }
        if (outcomes.any { it is SegmentRunOutcome.EpisodeExhausted }) {
            val reason = outcomes.filterIsInstance<SegmentRunOutcome.EpisodeExhausted>()
                .first().reason
            return PlaylistOutcome.EpisodeExhausted(reason)
        }

        // All segments DONE — join each leg into its own file (B8,
        // CP-AUDIO): the video leg into the `.part`, the audio leg
        // (when one exists) into `<part>.audio` — then mux the pair
        // (see [remuxJoined]). The old flat join wrote both legs
        // into a single `.part`: for fMP4 two `moov` boxes at the
        // head of one file, audio silently lost. The video-only call
        // is byte-identical to the old whole-list join (same
        // segments, same inits, same order, same file).
        val joined = try {
            joinLegs(row)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // B10 (CP-ENG-2): the job was cancelled during the join —
            // its suspension points are the init gate wait, the init
            // fetch and the temp waits in copySegmentTemp (the file
            // copies themselves are blocking and finish). Same flag
            // rule as the segment phase; no flag set rethrows. A
            // half-joined `.part` is harmless: a resume re-joins
            // from scratch (fresh file per join).
            if (host.isCancelled(row.id)) return PlaylistOutcome.Cancelled
            if (host.isPaused(row.id)) return PlaylistOutcome.Paused()
            if (host.isNetworkWait(row.id)) return PlaylistOutcome.NetworkWait(host.networkWaitReason(row.id))
            throw e
        }
        return when (joined) {
            // B16 (CP-ENG-3, P2-ENG-3): the remux emitter needs the
            // DONE sum (the row's `downloadedBytes` at run start is
            // stale — the segment phase persisted it since) and the
            // segment count, both read here from the run's progress
            // and reconciled list.
            is JoinOutcome.Ok -> remuxJoined(row, progress.doneBytes(), reconciled.size)
            is JoinOutcome.Paused -> PlaylistOutcome.Paused(joined.reason)
            is JoinOutcome.Cancelled -> PlaylistOutcome.Cancelled
            is JoinOutcome.NetworkWait -> PlaylistOutcome.NetworkWait(joined.reason)
            is JoinOutcome.Failed -> PlaylistOutcome.Failed(joined.reason)
        }
    }

    /**
     * Phase 5.4 (FR-527–FR-531, T124–T127): the remux after the join.
     * The `Remuxing` event is emitted first, so the UI shows the
     * "remuxing…" state; the step's outcome decides the run's
     * outcome — a remuxed file or a kept original both complete
     * (publish runs either way); `NeedsSpace` pauses with
     * `OUT_OF_SPACE` (a resume re-runs the join, idempotent, + the
     * remux).
     *
     * B8 (CP-AUDIO): when an audio leg was joined, the pair is
     * muxed (`RemuxStep.remuxPair` — the same function the
     * direct-download A/V split uses in `publishStep`, §26), not
     * the single-file remux: the single remux reads the video leg
     * with ONE `MediaExtractor` and would publish video-only. A
     * successful pair deletes the audio leg (its samples are inside
     * the MP4 now — the remuxPair contract: the caller deletes on
     * success); a refusal keeps both legs and reports
     * `audioLegPending` so the engine marks the row for the FFmpeg
     * pass. No remux wired at all keeps the video leg as-is and
     * still reports the pending audio leg — the audio must never
     * vanish silently because the step is absent.
     *
     * B16 (CP-ENG-3, P2-ENG-3): the step's `onProgress` hook is
     * bound here (see [remuxProgressEmitter]) — the remux used to
     * run silent after the single `Remuxing` event, and a pause
     * tapped during it was honoured only after it finished. A
     * Paused/Cancelled step outcome maps straight to the run's
     * outcome (the `.part` is intact, a resume re-runs the join +
     * remux idempotently).
     */
    private suspend fun remuxJoined(
        row: DownloadEntity,
        doneBytes: Long,
        totalSegments: Int,
    ): PlaylistOutcome {
        val partFile = File(row.partPath)
        val audioFile = File(ResumeStore.audioLegPath(row.partPath))
        val hasAudioLeg = audioFile.exists() && audioFile.length() > 0L
        // B23 (2026-12-12): conversion start/finish are logged with
        // the row id — the build-17 verdict was a conversion that
        // silently never happened, with no line anywhere.
        logDiagnostic(
            "NeoDM/remux",
            "Playlist remux start id=${row.id} audioLeg=$hasAudioLeg" +
                " bytes=${if (partFile.exists()) partFile.length() else -1}",
        )
        val step = remuxStep ?: return PlaylistOutcome.AllDone(
            remuxed = false,
            remuxReason = "REMUX_UNAVAILABLE",
            audioLegPending = hasAudioLeg,
        )
        step.onProgress = remuxProgressEmitter(row, doneBytes, totalSegments)
        host.emit(row.id, DownloadEvent.Remuxing)
        if (!hasAudioLeg) {
            return when (val remuxed = step.remux(partFile)) {
                is RemuxResult.Remuxed -> PlaylistOutcome.AllDone(remuxed = true)
                is RemuxResult.KeptOriginal -> PlaylistOutcome.AllDone(
                    remuxed = false,
                    remuxReason = remuxed.reason,
                    keptExtension = remuxed.keptExtension,
                )
                is RemuxResult.NeedsSpace -> PlaylistOutcome.Paused("OUT_OF_SPACE")
                is RemuxResult.Paused -> PlaylistOutcome.Paused()
                is RemuxResult.Cancelled -> PlaylistOutcome.Cancelled
            }
        }
        return when (val remuxed = step.remuxPair(partFile, audioFile)) {
            is RemuxResult.Remuxed -> {
                runCatching { audioFile.delete() }
                PlaylistOutcome.AllDone(remuxed = true)
            }
            is RemuxResult.KeptOriginal -> PlaylistOutcome.AllDone(
                remuxed = false,
                remuxReason = remuxed.reason,
                audioLegPending = true,
                keptExtension = remuxed.keptExtension,
            )
            is RemuxResult.NeedsSpace -> PlaylistOutcome.Paused("OUT_OF_SPACE")
            is RemuxResult.Paused -> PlaylistOutcome.Paused()
            is RemuxResult.Cancelled -> PlaylistOutcome.Cancelled
        }
    }

    /**
     * B16 (CP-ENG-3, P2-ENG-3): the remux progress emitter — the
     * step reports copied bytes (1 MiB granularity); this tick emits
     * them on the normal tick interval via the host's non-suspending
     * Progress emit. `downloadedBytes` stays the DONE sum — the
     * remux adds no new download bytes, so the bar never regresses;
     * the live rate is the remux copy rate.
     */
    private fun remuxProgressEmitter(
        row: DownloadEntity,
        doneBytes: Long,
        totalSegments: Int,
    ): (Long) -> Unit {
        val startMs = nowMs()
        var lastEmitMs = startMs
        var lastBytes = 0L
        return { copied ->
            val now = nowMs()
            if (now - lastEmitMs >= deviceProfile.progressTickIntervalMs) {
                val elapsed = (now - lastEmitMs).coerceAtLeast(1)
                val bps = (copied - lastBytes) * 1_000 / elapsed
                host.emitProgressNow(
                    row.id,
                    DownloadEvent.Progress(
                        downloadedBytes = doneBytes,
                        totalBytes = null,
                        bytesPerSecond = bps,
                        segmentCount = totalSegments,
                    ),
                )
                lastBytes = copied
                lastEmitMs = now
            }
        }
    }

    /**
     * Deletes a download's segment temp files + DAO rows (cancel /
     * publish success). The engine calls this only once the download
     * no longer needs its segments — never on pause or failure, where
     * a resume reuses the DONE temps.
     */
    suspend fun deleteAll(downloadId: Long) {
        for (segment in playlistDao.getSegments(downloadId)) {
            runCatching { File(segment.tempFile).delete() }
        }
        playlistDao.deleteForDownload(downloadId)
    }

    // ---- Segment fetching ----

    private sealed interface SegmentRunOutcome {
        data object Done : SegmentRunOutcome
        data class Paused(val reason: String? = null) : SegmentRunOutcome
        data object Cancelled : SegmentRunOutcome
        data object NetworkWait : SegmentRunOutcome
        data class Failed(val reason: String) : SegmentRunOutcome
        data class EpisodeExhausted(val reason: String) : SegmentRunOutcome
        data object LinkExpired : SegmentRunOutcome

        /** Retryable: back off (per [retryAfterHeader] when present), then try again. */
        data class Retryable(
            val reason: String,
            val status: Int?,
            val retryAfterHeader: String?,
        ) : SegmentRunOutcome
    }

    private suspend fun fetchSegmentWithRetry(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        progress: PlaylistProgress,
        inFlightCancels: MutableSet<() -> Unit>,
        // B9 (CP-ENG-1): the run's coalescing set — one evidence
        // event per (run, host). Threaded to fetchSegmentOnce.
        hostLimitEvidenceRecorded: MutableSet<String>,
    ): SegmentRunOutcome {
        var attempts = 0
        while (true) {
            if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
            if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
            if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
            // Low-water check before every attempt (G-8).
            if (spacePreflight.availableBytes(partDir) < lowWaterBytes()) {
                return SegmentRunOutcome.Paused("OUT_OF_SPACE")
            }
            // B10 (CP-ENG-2): a job-cancelled suspension inside the
            // attempt — the host-gate wait, a DAO commit, the
            // progress emit — lands as the flag outcome instead of
            // escaping (the RANGE paths do this; the retry-delay
            // catch below already does). Same flag precedence, same
            // Paused default. A DAO DONE commit that already landed
            // is unaffected: the segment stays DONE for the resume.
            val outcome = try {
                fetchSegmentOnce(row, segment, progress, inFlightCancels, hostLimitEvidenceRecorded)
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
                if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
                if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
                return SegmentRunOutcome.Paused()
            }
            when (outcome) {
                is SegmentRunOutcome.Done -> return outcome
                is SegmentRunOutcome.Paused,
                is SegmentRunOutcome.Cancelled,
                is SegmentRunOutcome.NetworkWait,
                is SegmentRunOutcome.Failed,
                is SegmentRunOutcome.LinkExpired,
                -> return outcome
                is SegmentRunOutcome.Retryable -> {
                    attempts++
                    // Spec 025 G2 (§26): the episode cap is the row's
                    // `maxRetries` (default 5 = the old constant).
                    if (attempts > row.maxRetries) {
                        logDiagnostic(
                            "NeoDM/transfer",
                            "Playlist segment exhausted id=${row.id} seg=${segment.segmentIndex} " +
                                "reason=${outcome.reason} status=${outcome.status}",
                        )
                        return SegmentRunOutcome.EpisodeExhausted(outcome.reason)
                    }
                    val delay = ErrorClassifier.retryDelayMs(
                        outcome.status, outcome.retryAfterHeader, attempts - 1, nowMs(), random,
                        maxAttempts = row.maxRetries,
                    )
                    if (delay == null) {
                        logDiagnostic(
                            "NeoDM/transfer",
                            "Playlist segment exhausted id=${row.id} seg=${segment.segmentIndex} " +
                                "reason=${outcome.reason} status=${outcome.status}",
                        )
                        return SegmentRunOutcome.EpisodeExhausted(outcome.reason)
                    }
                    // Build-15 phone verdict (Bug A): the playlist
                    // path used to retry in total silence — the phone
                    // log could not tell a hang from a backoff loop.
                    // Every retryable failure now leaves a line.
                    logDiagnostic(
                        "NeoDM/transfer",
                        "Playlist segment retry id=${row.id} seg=${segment.segmentIndex} " +
                            "reason=${outcome.reason} status=${outcome.status} delayMs=$delay attempt=$attempts",
                    )
                    try {
                        delayMs(delay)
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
                        if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
                        if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
                        return SegmentRunOutcome.Paused()
                    }
                }
                is SegmentRunOutcome.EpisodeExhausted -> return outcome
            }
        }
    }

    private suspend fun fetchSegmentOnce(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        progress: PlaylistProgress,
        inFlightCancels: MutableSet<() -> Unit>,
        // B9 (CP-ENG-1): the run's coalescing set (see run()).
        hostLimitEvidenceRecorded: MutableSet<String>,
    ): SegmentRunOutcome {
        val id = row.id
        val range = PlaylistSegmentCodec.decodeByteRange(segment.byteRange)
        val (keyUri, keyIvHex) = PlaylistSegmentCodec.decodeKey(segment.keyRef)
            ?: (null to null)
        val headers = host.headersFor(row)
        // B4 (CP-403): one open with full attempt tracking — the strip
        // retry below calls it twice (first with the row's headers,
        // then without Referer/Cookie). The DAO state update is
        // idempotent, so the second call re-marks the same state.
        suspend fun openOnce(sentHeaders: Map<String, String>): TransportConnection {
            var attemptCancel: (() -> Unit)? = null
            try {
                // B9 (CP-ENG-1): the host gate (FR-013/T043) — a
                // segment never opens while the host is gated by a
                // Retry-After (or the 5 s headerless bind) another
                // segment recorded. The RANGE path awaits the same
                // gate in segmentAttempt before opening; a wait
                // already honoured by the retry backoff costs
                // (nearly) nothing extra. The segment stays PENDING
                // during the wait — it has not started.
                host.awaitHostGate(segment.url)
                playlistDao.update(segment.copy(state = SegmentState.RUNNING))
                // CI-fix-38 (Fix 1c): register the pre-open attempt with
                // the engine (the run-5 pendingCall wiring) — a segment
                // stalled in its blocking open is now cancellable by a
                // pause, like the byte-range and single-stream paths.
                // Build-15 phone verdict (Bug A): the attempt is ALSO
                // tracked in the run's in-flight set so the stall
                // watchdog can cancel a hung open (the pause path's
                // registerOpenAttempt alone cannot — nothing fires it
                // while the run is healthy).
                return source.openSegment(
                    row, segment.url, range, sentHeaders,
                    onAttemptStarted = { attempt ->
                        host.registerOpenAttempt(id, attempt)
                        val cancel: () -> Unit = { runCatching { attempt.cancel() } }
                        attemptCancel = cancel
                        inFlightCancels.add(cancel)
                    },
                )
            } finally {
                attemptCancel?.let { inFlightCancels.remove(it) }
            }
        }
        val connection = try {
            val first = openOnce(headers)
            if (first.status != 403 ||
                !headers.keys.any { it.equals("Referer", ignoreCase = true) }
            ) {
                first
            } else {
                // B4 (CP-403): the poison-Referer shape (the probe
                // rule, build-13) — one retry without Referer/Cookie;
                // a 2xx records the row stripped so every later
                // segment open (and key fetch) sends the working set
                // ([PlaylistHost.headersFor] consults the record). A
                // retry that still 403s falls through to the evidence
                // rule below on the retried connection. The open line
                // below logs the retried connection, like the RANGE
                // path's "Segment open" line; this line names the 403.
                runCatching { first.close() }
                logDiagnostic(
                    "NeoDM/transfer",
                    "Playlist Referer-strip retry id=$id seg=${segment.segmentIndex} status=403",
                )
                val stripped = headers.filterKeys {
                    !it.equals("Referer", ignoreCase = true) &&
                        !it.equals("Cookie", ignoreCase = true)
                }
                val retried = openOnce(stripped)
                if (retried.status in 200..299) host.noteRefererStripped(id)
                retried
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            host.registerOpenAttempt(id, null)
            throw e
        } catch (e: Exception) {
            host.registerOpenAttempt(id, null)
            return classifyOpenFailure(row, e)
        }
        // The open returned — the connection owns the transfer now.
        host.registerOpenAttempt(id, null)
        logDiagnostic(
            "NeoDM/transfer",
            "Playlist segment open id=$id seg=${segment.segmentIndex} status=${connection.status} " +
                "contentLength=${connection.header("Content-Length")}",
        )
        // The body phase is cancellable the same way: a stalled body
        // read is dropped by the watchdog, which surfaces as a
        // retryable IOException below.
        val bodyCancel: () -> Unit = { runCatching { connection.cancel() } }
        inFlightCancels.add(bodyCancel)
        val outcome = try {
            connection.use { conn ->
                when (conn.status) {
                    410 -> return SegmentRunOutcome.LinkExpired
                    404 -> return SegmentRunOutcome.Failed("NOT_FOUND")
                    403 -> {
                        // B4 (CP-403, P0-ENG-1): the evidence rule,
                        // mirroring the RANGE segment path — a 403
                        // while a sibling segment is transferring (or
                        // the body names `connection_limit`) is a
                        // per-connection host limit: retry after
                        // backoff. Anything else is an honest
                        // FORBIDDEN. The playlist has no segment
                        // re-resolve, so an AUTH_EXPIRED 403 fails as
                        // FORBIDDEN instead of opening a refresh tab
                        // that cannot fix the segment URLs (the 410
                        // → LinkExpired refresh path is untouched).
                        // The body is read for the explicit signal
                        // (the FR-004 gate fix): a launch-time 403
                        // arrives before any sibling has received a
                        // byte, so timing alone cannot tell a
                        // connection limit from an expired link. The
                        // attempt ends here, so consuming the error
                        // body is safe.
                        val bodyNamesLimit = readErrorBodyPrefixFrom(conn.body)
                            .contains("connection_limit")
                        return when (
                            ErrorClassifier.classifyWithEvidence(
                                status = 403,
                                exception = null,
                                isFirstRequest = false,
                                siblingTransferring = progress.siblingTransferring(segment.segmentIndex),
                                bodyNamesConnectionLimit = bodyNamesLimit,
                            )
                        ) {
                            EvidenceOutcome.HOST_LIMIT -> SegmentRunOutcome.Retryable(
                                "FORBIDDEN_403",
                                // 403 is NEVER_RETRY in the static
                                // taxonomy, so the status must not
                                // reach retryDelayMs (it would return
                                // null and exhaust at once); the
                                // evidence rule, not the status, is
                                // what makes this retryable — the
                                // Truncated precedent (status null →
                                // plain backoff).
                                null,
                                conn.header("Retry-After"),
                            )
                            else -> SegmentRunOutcome.Failed("FORBIDDEN")
                        }
                    }
                    429, 503 -> {
                        // B9 (CP-ENG-1): the RANGE treatment
                        // (segmentAttempt, T044/FR-013 + T019/FR-004)
                        // — the playlist used to call
                        // noteHostLimitEvidence on EVERY segment and
                        // return Retryable, never binding the host
                        // gate: a Retry-After: 120 was honoured only
                        // as that one segment's backoff while the
                        // other 7 parallel segments kept hammering
                        // the host, and 8 simultaneous 429s dropped
                        // the learned limit by up to 8 for one
                        // episode. Now, in RANGE order:
                        // 1. Bind the host gate from Retry-After
                        //    (every worker to this host waits).
                        // 2. The evidence rule decides: a 429 while
                        //    a sibling transfers is host-limit
                        //    evidence — recorded ONCE per (run, host)
                        //    via the coalescing set (FR-603: one
                        //    event costs one connection); a lone 429
                        //    is plain retryable, no evidence.
                        // The per-segment Retryable shape and the
                        // episode cap are unchanged.
                        val retryAfter = conn.header("Retry-After")
                        host.recordRetryAfterHeader(segment.url, retryAfter)
                        val signal = "HTTP_${conn.status}"
                        if (
                            ErrorClassifier.classifyWithEvidence(
                                status = conn.status,
                                exception = null,
                                isFirstRequest = false,
                                siblingTransferring = progress.siblingTransferring(segment.segmentIndex),
                            ) == EvidenceOutcome.HOST_LIMIT
                        ) {
                            val hostName = HostWaitRegistry.hostOf(segment.url)
                            if (hostName != null && hostLimitEvidenceRecorded.add(hostName)) {
                                host.noteHostLimitEvidence(id, hostName, signal)
                            }
                        }
                        return SegmentRunOutcome.Retryable(
                            reasonForStatus(conn.status),
                            conn.status,
                            retryAfter,
                        )
                    }
                    in 400..499 -> return SegmentRunOutcome.Failed(reasonForStatus(conn.status))
                    in 500..599 -> {
                        // B9 (CP-ENG-1): the RANGE branch covers
                        // 429/503 AND every other retryable status
                        // in one arm — a 500 carrying a Retry-After
                        // binds the host gate the same way.
                        host.recordRetryAfterHeader(segment.url, conn.header("Retry-After"))
                        return SegmentRunOutcome.Retryable(
                            reasonForStatus(conn.status),
                            conn.status,
                            conn.header("Retry-After"),
                        )
                    }
                    200, 206 -> Unit
                    else -> return SegmentRunOutcome.Failed("HTTP_${conn.status}")
                }
                // A 200 for a ranged request means the server ignored
                // the range — slice the requested range out of the
                // whole body instead of failing (the byterange
                // fallback: the body IS the file the range names).
                val slice = if (conn.status == 200 && range != null) {
                    Slice(range.first, range.last - range.first + 1)
                } else {
                    null
                }
                val plain = decryptStream(conn, keyUri, keyIvHex, row, inFlightCancels)
                    ?: return when {
                        // B-6: a key fetch cancelled by a pause (or a
                        // cancel / network park) lands as that user
                        // decision — the same precedence classifyOpenFailure
                        // gives a cancelled segment open — never as a
                        // DECRYPT_FAILED on a download the user paused.
                        host.isCancelled(row.id) -> SegmentRunOutcome.Cancelled
                        host.isPaused(row.id) -> SegmentRunOutcome.Paused()
                        host.isNetworkWait(row.id) -> SegmentRunOutcome.NetworkWait
                        else -> SegmentRunOutcome.Failed("DECRYPT_FAILED")
                    }
                // A Content-Length, when the server sends one, is the
                // integrity check for a segment: a body that ends early
                // is a truncated segment, retried — never silently
                // joined as if complete (the playlist has no expected
                // hash to catch it at publish time).
                // Gate fix 2026-11-28: the Content-Length is the
                // CIPHERTEXT length, but streamToTemp reads the
                // DECRYPTED stream — AES-CBC + PKCS5 padding makes the
                // plaintext shorter than the ciphertext (192-byte
                // ciphertext → 188-byte plaintext in the harness AES
                // leg), so the check would fail every encrypted
                // segment as TRUNCATED forever. Skip the check when
                // decrypting; the decrypt itself (padding) + the
                // publish hash are the integrity proof there.
                val expectedLength = if (keyUri == null) {
                    conn.header("Content-Length")?.toLongOrNull()
                } else {
                    null
                }
                val written = streamToTemp(
                    row = row,
                    segment = segment,
                    input = plain,
                    slice = slice,
                    expectedLength = expectedLength,
                    progress = progress,
                )
                when (written) {
                    is WriteOutcome.Done -> {
                        // Durability (G-12): bytes → force → commit.
                        SegmentWriter(File(segment.tempFile)).apply {
                            open()
                            try { force() } finally { close() }
                        }
                        playlistDao.update(segment.copy(state = SegmentState.DONE))
                        // B10 (CP-ENG-2): persist AFTER the DAO commit
                        // (the segment is DONE in the table before the
                        // row claims its bytes — a kill between the two
                        // under-claims by one segment until the next
                        // run, never over-claims). Best-effort: a
                        // persist failure must never fail a DONE
                        // segment; the next commit (or the next run's
                        // doneBytesAtStart recompute) heals it. A job
                        // cancel rethrows so the pause converts in
                        // fetchSegmentWithRetry instead of being
                        // swallowed here.
                        progress.noteSegmentDone(File(segment.tempFile).length())
                        try {
                            host.persistPlaylistProgress(row.id, progress.doneBytes())
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logDiagnostic(
                                "NeoDM/transfer",
                                "Playlist progress persist failed id=${row.id} bytes=${progress.doneBytes()}",
                            )
                        }
                        SegmentRunOutcome.Done
                    }
                    is WriteOutcome.Paused -> SegmentRunOutcome.Paused(written.reason)
                    is WriteOutcome.Cancelled -> SegmentRunOutcome.Cancelled
                    is WriteOutcome.NetworkWait -> SegmentRunOutcome.NetworkWait
                    is WriteOutcome.OutOfSpace -> SegmentRunOutcome.Paused("OUT_OF_SPACE")
                    is WriteOutcome.Truncated -> SegmentRunOutcome.Retryable(
                        "TRUNCATED",
                        null,
                        null,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            classifyOpenFailure(row, e)
        } finally {
            inFlightCancels.remove(bodyCancel)
        }
        return outcome
    }

    private fun reasonForStatus(status: Int): String =
        ErrorClassifier.reasonForStatus(status)

    private fun classifyOpenFailure(row: DownloadEntity, e: Exception): SegmentRunOutcome {
        if (e is kotlinx.coroutines.CancellationException) throw e
        if (host.isCancelled(row.id)) return SegmentRunOutcome.Cancelled
        if (host.isPaused(row.id)) return SegmentRunOutcome.Paused()
        if (host.isNetworkWait(row.id)) return SegmentRunOutcome.NetworkWait
        return when (ErrorClassifier.classifyException(e)) {
            FailureClass.NEVER_RETRY -> SegmentRunOutcome.Failed(
                ErrorClassifier.reasonForException(e),
            )
            FailureClass.RETRYABLE -> SegmentRunOutcome.Retryable(
                ErrorClassifier.reasonForException(e),
                null,
                null,
            )
        }
    }

    /** A byte slice of a whole-body response (the 200-for-range fallback). */
    private data class Slice(val offset: Long, val length: Long)

    /**
     * Wraps a connection body in the AES-128 decryptor when the
     * segment is encrypted. Returns null when the key cannot be used
     * (fetch failed is retryable at the caller's level — this returns
     * the stream only on success; a null key fetch is reported as a
     * failed outcome by the caller via [decryptStream]'s null).
     */
    private suspend fun decryptStream(
        conn: com.dreamsofts.neodm.runtime.TransportConnection,
        keyUri: String?,
        keyIvHex: String?,
        row: DownloadEntity,
        inFlightCancels: MutableSet<() -> Unit>,
    ): java.io.InputStream? {
        if (keyUri == null) return conn.body
        // B-6: the key fetch registers its pre-open attempt with the
        // engine (the run-5 pendingCall wiring, like the segment open
        // in fetchSegmentOnce) — a pause during a stalled key fetch
        // cancels it immediately instead of waiting for the response.
        // Build-15 phone verdict (Bug A): the attempt is ALSO tracked
        // in the run's in-flight set, so the stall watchdog cancels
        // a hung key fetch the same way it cancels a hung open — the
        // key fetch is a separate blocking GET the body cancel does
        // not cover.
        var keyCancel: (() -> Unit)? = null
        val key = try {
            source.fetchKey(
                keyUri, row,
                onAttemptStarted = { attempt ->
                    host.registerOpenAttempt(row.id, attempt)
                    val cancel: () -> Unit = { runCatching { attempt.cancel() } }
                    keyCancel = cancel
                    inFlightCancels.add(cancel)
                },
            )
        } finally {
            host.registerOpenAttempt(row.id, null)
            keyCancel?.let { inFlightCancels.remove(it) }
        } ?: return null
        if (key.size != 16) return null
        // The manifest IV wins; when the manifest states none, the
        // stored IV from the HLS key list (UX-28) is the fallback —
        // without an IV the segment cannot decrypt at all.
        val iv: ByteArray? = keyIvHex?.let { hex ->
            runCatching {
                hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            }.getOrNull()?.takeIf { it.size == 16 }
        } ?: source.fetchKeyIv(keyUri, row)
        if (iv == null) return null
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                IvParameterSpec(iv),
            )
            CipherInputStream(conn.body, cipher)
        } catch (_: Exception) {
            null
        }
    }

    private sealed interface WriteOutcome {
        data object Done : WriteOutcome
        data class Paused(val reason: String? = null) : WriteOutcome
        data object Cancelled : WriteOutcome
        data object NetworkWait : WriteOutcome
        data object OutOfSpace : WriteOutcome
        /** The body ended before its declared Content-Length. */
        data object Truncated : WriteOutcome
    }

    /**
     * Streams one segment body into its temp file (fresh each attempt
     * — the previous attempt's partial temp is deleted first, so a
     * shorter retry can never leave stale tail bytes behind; a
     * partial temp is re-fetched whole, never resumed mid-file).
     * Reads go through the engine's throttled source; every chunk
     * checks pause / cancel / network-wait; ENOSPC pauses with
     * `OUT_OF_SPACE`. When [expectedLength] is known, the bytes read
     * must match it, or the segment is `Truncated`.
     */
    private suspend fun streamToTemp(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        input: java.io.InputStream,
        slice: Slice?,
        expectedLength: Long?,
        progress: PlaylistProgress,
    ): WriteOutcome {
        val id = row.id
        val tempFile = File(segment.tempFile)
        tempFile.parentFile?.mkdirs()
        // Fresh file per attempt: SegmentWriter.open() creates without
        // truncating, so a leftover partial temp would keep stale tail
        // bytes past a shorter retry's content.
        tempFile.delete()
        val writer = SegmentWriter(tempFile)
        writer.open()
        val buffer = bufferPool.acquire()
        var written = 0L
        var readTotal = 0L
        var skipped = 0L
        try {
            // Gate fix 2026-11-28: NO `.buffer()` here — `host.throttled`
            // already returns a BufferedSource, and calling the member
            // `BufferedSource.buffer()` on it returns the source's
            // internal (empty) okio.Buffer, so every segment read EOF
            // at once (readTotal 0 != Content-Length → TRUNCATED on
            // every attempt). The `.buffer()` extension only wraps a
            // plain Source; on a BufferedSource the member wins.
            val throttled = host.throttled(input.source(), id)
            while (true) {
                if (host.isCancelled(id)) return WriteOutcome.Cancelled
                if (host.isPaused(id)) return WriteOutcome.Paused()
                if (host.isNetworkWait(id)) return WriteOutcome.NetworkWait
                val read = try {
                    throttled.read(buffer, 0, buffer.size)
                } catch (e: java.io.IOException) {
                    if (isOutOfSpace(e)) return WriteOutcome.OutOfSpace
                    throw e
                }
                if (read == -1) break
                readTotal += read
                // The 200-for-range fallback: skip to the slice, then
                // write only the slice length.
                var offset = 0
                var length = read
                if (slice != null) {
                    val remaining = slice.length - written
                    if (remaining <= 0) break
                    val skip = slice.offset - skipped
                    if (skip > 0) {
                        val skipNow = minOf(skip, read.toLong()).toInt()
                        offset += skipNow
                        length -= skipNow
                        skipped += skipNow
                        if (length <= 0) continue
                    }
                    length = minOf(length, remaining.toInt())
                }
                try {
                    writer.write(buffer, offset, length, written)
                } catch (e: java.io.IOException) {
                    if (isOutOfSpace(e)) return WriteOutcome.OutOfSpace
                    throw e
                }
                written += length
                host.noteBytes(id)
                progress.addBytes(id, length.toLong(), host)
                // B4 (CP-403): the evidence rule's sibling signal —
                // this segment is transferring right now.
                progress.noteSegmentBytes(segment.segmentIndex, length.toLong())
            }
            // The integrity check: the body must deliver its declared
            // length (a slice reads the whole body and writes only the
            // slice, so the check is on the bytes read, not written).
            if (expectedLength != null && readTotal != expectedLength) {
                return WriteOutcome.Truncated
            }
            return WriteOutcome.Done
        } catch (e: java.io.IOException) {
            if (isOutOfSpace(e)) return WriteOutcome.OutOfSpace
            throw e
        } finally {
            runCatching { writer.close() }
            bufferPool.release(buffer)
        }
    }

    // ---- Join ----

    private sealed interface JoinOutcome {
        data object Ok : JoinOutcome
        data class Paused(val reason: String? = null) : JoinOutcome
        data object Cancelled : JoinOutcome
        data class NetworkWait(val reason: NetworkWaitReason?) : JoinOutcome
        data class Failed(val reason: String) : JoinOutcome
    }

    /**
     * B8 (CP-AUDIO): joins each leg into its own file — the video
     * leg into the `.part`, the audio leg (when one exists) into
     * `<part>.audio` (`ResumeStore.audioLegPath`). The split is on
     * the stored index (`PlaylistSegmentCodec.isAudioIndex`); the
     * video list is never empty here (enqueue requires video
     * segments — an empty video leg is the same `SEGMENT_MISSING`
     * the old join returned for an empty list). A failed leg join
     * fails the run honestly (a failed audio init is a real failure
     * — the user picked a variant WITH audio, so a silent video-only
     * file would be the old bug in a new shape). Both joins are
     * fresh-file (the target is deleted first), so a resume after a
     * pause mid-join re-joins cleanly, idempotent.
     */
    private suspend fun joinLegs(row: DownloadEntity): JoinOutcome {
        val done = playlistDao.getSegments(row.id)
            .filter { it.state == SegmentState.DONE }
            .sortedBy { it.segmentIndex }
        val video = done.filter { !PlaylistSegmentCodec.isAudioIndex(it.segmentIndex) }
        val audio = done.filter { PlaylistSegmentCodec.isAudioIndex(it.segmentIndex) }
        if (video.isEmpty()) return JoinOutcome.Failed("SEGMENT_MISSING")
        // B16 (CP-ENG-3, P2-ENG-4): the join progress emit needs the
        // DONE sum (the row's `downloadedBytes` at run start is
        // stale) and the segment count, read here from the DAO list.
        val doneBytes = done.sumOf { File(it.tempFile).length() }
        val totalSegments = done.size
        when (val videoJoin = joinLeg(row, video, File(row.partPath), doneBytes, totalSegments)) {
            is JoinOutcome.Ok -> Unit
            else -> return videoJoin
        }
        if (audio.isNotEmpty()) {
            when (val audioJoin = joinLeg(row, audio, File(ResumeStore.audioLegPath(row.partPath)), doneBytes, totalSegments)) {
                is JoinOutcome.Ok -> Unit
                else -> return audioJoin
            }
        }
        return JoinOutcome.Ok
    }

    /**
     * Joins one leg's finished segments into [targetFile]: each
     * distinct init segment first (fetched once, in first-use
     * order), then the segment temps in index order. For TS this is
     * the original container; for fMP4 the init + media segments
     * form the fragmented MP4. The remux step (Chunk 3) replaces
     * this join with a `MediaExtractor` → `MediaMuxer` pass when a
     * video+audio join is needed — the join stays as the honest
     * fallback. With a single (video) leg this is byte-identical to
     * the old whole-list join: same segments, same inits, same
     * order, same file.
     */
    private suspend fun joinLeg(
        row: DownloadEntity,
        segments: List<PlaylistSegmentEntity>,
        targetFile: File,
        // B16 (CP-ENG-3, P2-ENG-4): the join progress emit carries
        // the DONE sum (never regresses — the join re-lays bytes
        // already counted) and the playlist's segment count.
        doneBytes: Long,
        totalSegments: Int,
    ): JoinOutcome {
        if (segments.isEmpty()) return JoinOutcome.Failed("SEGMENT_MISSING")
        val partFile = targetFile
        partFile.parentFile?.mkdirs()
        // Fresh file per join: SegmentWriter.open() creates without
        // truncating, so a re-join shorter than the previous one (a
        // refresh restarted some segments) would leave stale tail
        // bytes past the new content. The join writes from offset 0.
        partFile.delete()
        val writer = SegmentWriter(partFile)
        writer.open()
        val buffer = bufferPool.acquire()
        var offset = 0L
        // B16 (CP-ENG-3, P2-ENG-4): the join start, for the copy
        // rate on the per-segment progress emit below.
        val joinStartMs = nowMs()
        try {
            // Distinct inits, in first-use order.
            val seenInits = linkedSetOf<String>()
            for (segment in segments) {
                val (initUrl, initRange) =
                    PlaylistSegmentCodec.decodeInit(segment.initSegmentRef) ?: continue
                if (!seenInits.add(initUrl)) continue
                // B9 (CP-ENG-1): the init fetch is a bounded retry
                // loop now (see fetchInitBytes) — a terminal failure
                // is still INIT_FETCH_FAILED (pinned by
                // PlaylistAudioLegTest test 5); a pause/cancel/park
                // lands as that decision, never as a failure.
                when (val fetched = fetchInitBytes(row, initUrl, initRange)) {
                    is InitFetchOutcome.Ok -> {
                        writer.write(fetched.bytes, fetched.bytes.size, offset)
                        offset += fetched.bytes.size
                    }
                    is InitFetchOutcome.Paused -> return JoinOutcome.Paused()
                    is InitFetchOutcome.Cancelled -> return JoinOutcome.Cancelled
                    is InitFetchOutcome.NetworkWait -> return JoinOutcome.NetworkWait(fetched.reason)
                    is InitFetchOutcome.Failed -> return JoinOutcome.Failed("INIT_FETCH_FAILED")
                    // Gate-fix 2026-12-11 (B9 gate): the `when` must
                    // be exhaustive. Unreachable by construction —
                    // the fetchInitBytes loop consumes every
                    // Retryable (retries, then converts exhaustion
                    // to Failed) — but if one ever escaped, the
                    // join's single terminal reason is the honest
                    // mapping, never a silent skip.
                    is InitFetchOutcome.Retryable -> return JoinOutcome.Failed("INIT_FETCH_FAILED")
                }
            }
            for (segment in segments) {
                if (host.isCancelled(row.id)) return JoinOutcome.Cancelled
                if (host.isPaused(row.id)) return JoinOutcome.Paused()
                if (host.isNetworkWait(row.id)) {
                    return JoinOutcome.NetworkWait(host.networkWaitReason(row.id))
                }
                offset += copySegmentTemp(row, segment, writer, offset, buffer)
                // B16 (CP-ENG-3, P2-ENG-4): one Progress emit per
                // copied segment — the join used to run silent after
                // the last segment fetch, so 324 segments looked
                // frozen at 0.0 MB/s. `downloadedBytes` is the DONE
                // sum (the join adds no new download bytes); the
                // rate is the join copy rate (inits + segments =
                // `offset` over the join's elapsed time).
                val now = nowMs()
                val elapsed = (now - joinStartMs).coerceAtLeast(1)
                host.emit(
                    row.id,
                    DownloadEvent.Progress(
                        downloadedBytes = doneBytes,
                        totalBytes = null,
                        bytesPerSecond = offset * 1_000 / elapsed,
                        segmentCount = totalSegments,
                    ),
                )
            }
            writer.force()
            return JoinOutcome.Ok
        } catch (e: java.io.IOException) {
            if (isOutOfSpace(e)) return JoinOutcome.Paused("OUT_OF_SPACE")
            return JoinOutcome.Failed("JOIN_FAILED")
        } finally {
            runCatching { writer.close() }
            bufferPool.release(buffer)
        }
    }

    /**
     * B9 (CP-ENG-1): the outcome of one init-segment fetch attempt
     * (or the bounded loop around it). The join maps [Failed] to
     * `INIT_FETCH_FAILED` — the join's single terminal reason,
     * pinned by PlaylistAudioLegTest test 5 — and carries [status]
     * only for the diagnostic line (host + status, never the URL).
     */
    private sealed interface InitFetchOutcome {
        data class Ok(val bytes: ByteArray) : InitFetchOutcome
        data object Paused : InitFetchOutcome
        data object Cancelled : InitFetchOutcome
        data class NetworkWait(val reason: NetworkWaitReason?) : InitFetchOutcome
        data class Retryable(
            val reason: String,
            val status: Int?,
            val retryAfterHeader: String?,
        ) : InitFetchOutcome

        /** Terminal failure; [status] is the HTTP status when the failure has one. */
        data class Failed(val status: Int?) : InitFetchOutcome
    }

    /**
     * B9 (CP-ENG-1, P1-ENG-2): the join's init-segment fetch with
     * the same bounded retry/episode treatment as a segment fetch —
     * the old single-shot call failed the whole download (all
     * segments DONE on disk) on one transient init failure. Bounded
     * by `row.maxRetries`, `Retry-After` honoured, one diagnostic
     * line on terminal failure. Must NOT change: the 16 MiB cap,
     * the distinct-init first-use order (joinLeg), or the join's
     * "fresh file per join" rule.
     */
    private suspend fun fetchInitBytes(
        row: DownloadEntity,
        url: String,
        range: LongRange?,
    ): InitFetchOutcome {
        var attempts = 0
        while (true) {
            if (host.isCancelled(row.id)) return InitFetchOutcome.Cancelled
            if (host.isPaused(row.id)) return InitFetchOutcome.Paused
            if (host.isNetworkWait(row.id)) return InitFetchOutcome.NetworkWait(host.networkWaitReason(row.id))
            when (val attempt = fetchInitBytesOnce(row, url, range)) {
                is InitFetchOutcome.Ok,
                is InitFetchOutcome.Paused,
                is InitFetchOutcome.Cancelled,
                is InitFetchOutcome.NetworkWait,
                -> return attempt
                is InitFetchOutcome.Failed -> {
                    // One diagnostic line on failure: host + status,
                    // never the URL. The DONE segments stay on disk
                    // — a resume re-runs the join.
                    logDiagnostic(
                        "NeoDM/transfer",
                        "Playlist init failed id=${row.id} host=${HostWaitRegistry.hostOf(url)} status=${attempt.status}",
                    )
                    return attempt
                }
                is InitFetchOutcome.Retryable -> {
                    attempts++
                    // The episode cap is the row's `maxRetries`
                    // (the same rule as fetchSegmentWithRetry).
                    if (attempts > row.maxRetries) {
                        logDiagnostic(
                            "NeoDM/transfer",
                            "Playlist init exhausted id=${row.id} host=${HostWaitRegistry.hostOf(url)} " +
                                "status=${attempt.status} reason=${attempt.reason}",
                        )
                        return InitFetchOutcome.Failed(attempt.status)
                    }
                    val delay = ErrorClassifier.retryDelayMs(
                        attempt.status, attempt.retryAfterHeader, attempts - 1, nowMs(), random,
                        maxAttempts = row.maxRetries,
                    )
                    if (delay == null) {
                        logDiagnostic(
                            "NeoDM/transfer",
                            "Playlist init exhausted id=${row.id} host=${HostWaitRegistry.hostOf(url)} " +
                                "status=${attempt.status} reason=${attempt.reason}",
                        )
                        return InitFetchOutcome.Failed(attempt.status)
                    }
                    logDiagnostic(
                        "NeoDM/transfer",
                        "Playlist init retry id=${row.id} host=${HostWaitRegistry.hostOf(url)} " +
                            "status=${attempt.status} reason=${attempt.reason} delayMs=$delay attempt=$attempts",
                    )
                    try {
                        delayMs(delay)
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        if (host.isPaused(row.id)) return InitFetchOutcome.Paused
                        if (host.isCancelled(row.id)) return InitFetchOutcome.Cancelled
                        if (host.isNetworkWait(row.id)) return InitFetchOutcome.NetworkWait(host.networkWaitReason(row.id))
                        return InitFetchOutcome.Paused
                    }
                }
            }
        }
    }

    /** One init-segment fetch attempt (no retry — the loop above owns that). */
    private suspend fun fetchInitBytesOnce(
        row: DownloadEntity,
        url: String,
        range: LongRange?,
    ): InitFetchOutcome {
        if (host.isCancelled(row.id)) return InitFetchOutcome.Cancelled
        if (host.isPaused(row.id)) return InitFetchOutcome.Paused
        if (host.isNetworkWait(row.id)) return InitFetchOutcome.NetworkWait(host.networkWaitReason(row.id))
        val headers = host.headersFor(row)
        // The host gate (FR-013/T043), like the segment open: the
        // init fetch never opens while the host is gated. Re-checked
        // after the wait — a pause that landed during it wins.
        host.awaitHostGate(url)
        if (host.isCancelled(row.id)) return InitFetchOutcome.Cancelled
        if (host.isPaused(row.id)) return InitFetchOutcome.Paused
        if (host.isNetworkWait(row.id)) return InitFetchOutcome.NetworkWait(host.networkWaitReason(row.id))
        val conn = try {
            source.openSegment(
                row, url, range, headers,
                // The open attempt is registered with the engine
                // (the run-5 pendingCall wiring, like the segment
                // open) — a pause during a stalled init open
                // cancels it instead of waiting for headers. The
                // join runs after the segment phase, so there is no
                // stall-watchdog in-flight set to track it in.
                onAttemptStarted = { attempt -> host.registerOpenAttempt(row.id, attempt) },
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            host.registerOpenAttempt(row.id, null)
            throw e
        } catch (e: Exception) {
            host.registerOpenAttempt(row.id, null)
            return classifyInitOpenFailure(row, e)
        }
        host.registerOpenAttempt(row.id, null)
        return try {
            conn.use { c ->
                when (c.status) {
                    in 200..206 -> {
                        // Gate-fix 2026-12-11 (B8 gate): hold the
                        // body stream ONCE. `TransportConnection.body`
                        // is a getter — the HTTP transport re-opens
                        // the stream per access — so reading
                        // `conn.body` inside the loop re-read the
                        // first bytes forever, the 16 MiB cap
                        // tripped, and every init join failed
                        // INIT_FETCH_FAILED (the B8 engine test proved
                        // it: vinit read 6 bytes on every iteration).
                        // Every other body consumer already holds the
                        // stream once; this one did not.
                        val body = c.body
                        val cap = 16 * 1024 * 1024
                        val out = java.io.ByteArrayOutputStream()
                        val scratch = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            // Pause/cancel/network checks inside the
                            // read loop: a pause that lands mid-read
                            // ends the fetch as that decision, never
                            // as a failed init. (The open-attempt
                            // cancel above unblocks a read stalled on
                            // headers; these checks cover a read that
                            // keeps returning data while paused.)
                            if (host.isCancelled(row.id)) return InitFetchOutcome.Cancelled
                            if (host.isPaused(row.id)) return InitFetchOutcome.Paused
                            if (host.isNetworkWait(row.id)) return InitFetchOutcome.NetworkWait(host.networkWaitReason(row.id))
                            val read = body.read(scratch, 0, scratch.size)
                            if (read == -1) break
                            total += read
                            if (total > cap) return InitFetchOutcome.Failed(c.status)
                            out.write(scratch, 0, read)
                        }
                        InitFetchOutcome.Ok(out.toByteArray())
                    }
                    429, 503 -> {
                        // The RANGE treatment for a lone 429 (no
                        // sibling can be transferring during the
                        // join): bind the host gate from Retry-After,
                        // plain retryable, never evidence.
                        val retryAfter = c.header("Retry-After")
                        host.recordRetryAfterHeader(url, retryAfter)
                        InitFetchOutcome.Retryable(reasonForStatus(c.status), c.status, retryAfter)
                    }
                    in 500..599 -> {
                        host.recordRetryAfterHeader(url, c.header("Retry-After"))
                        InitFetchOutcome.Retryable(reasonForStatus(c.status), c.status, c.header("Retry-After"))
                    }
                    // Any other status (403/404/...) is a terminal
                    // init failure — the join's contract is one
                    // reason, INIT_FETCH_FAILED. The init/key
                    // Referer-strip retry (the B4 gap) is still open;
                    // see §4 of the B9 proof note.
                    else -> InitFetchOutcome.Failed(c.status)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            classifyInitOpenFailure(row, e)
        }
    }

    /** Maps an init-fetch transport failure the way classifyOpenFailure maps a segment one. */
    private fun classifyInitOpenFailure(row: DownloadEntity, e: Exception): InitFetchOutcome {
        if (e is kotlinx.coroutines.CancellationException) throw e
        if (host.isCancelled(row.id)) return InitFetchOutcome.Cancelled
        if (host.isPaused(row.id)) return InitFetchOutcome.Paused
        if (host.isNetworkWait(row.id)) return InitFetchOutcome.NetworkWait(host.networkWaitReason(row.id))
        return when (ErrorClassifier.classifyException(e)) {
            FailureClass.NEVER_RETRY -> InitFetchOutcome.Failed(null)
            FailureClass.RETRYABLE -> InitFetchOutcome.Retryable(
                ErrorClassifier.reasonForException(e),
                null,
                null,
            )
        }
    }

    /**
     * CI-fix-38 (Fix 1c): copies one segment temp into the join,
     * tolerating a concurrent worker (a pause zombie or the fresh
     * resume worker) re-fetching the same segment: its streamToTemp
     * deletes the temp and rewrites the same bytes, so a temp that
     * is missing is waited out (bounded, 2 s) and a copy whose
     * length moved under it is retried — the join never fails on a
     * temp that is being rewritten, and never publishes a short
     * copy. The writer writes positionally, so a retry overwrites
     * any short prefix the previous attempt laid down. After three
     * attempts the join fails honestly (JOIN_FAILED).
     */
    private suspend fun copySegmentTemp(
        row: DownloadEntity,
        segment: PlaylistSegmentEntity,
        writer: SegmentWriter,
        offset: Long,
        buffer: ByteArray,
    ): Long {
        val tempFile = File(segment.tempFile)
        var attempts = 0
        while (true) {
            var waited = 0L
            while (!tempFile.exists() && waited < 2_000) {
                delayMs(50)
                waited += 50
            }
            val copied = try {
                copyFile(row.id, tempFile, writer, offset, buffer)
            } catch (_: java.io.FileNotFoundException) {
                // Deleted under us by a concurrent re-fetch — retry.
                attempts++
                if (attempts >= 3) {
                    throw java.io.IOException("segment temp vanished during join: ${segment.segmentIndex}")
                }
                delayMs(50)
                continue
            }
            if (tempFile.exists() && tempFile.length() == copied) return copied
            attempts++
            if (attempts >= 3) {
                throw java.io.IOException("segment temp changed during join: ${segment.segmentIndex}")
            }
            delayMs(50)
        }
    }

    /**
     * B16 (CP-ENG-3, P2-ENG-4): the pause/cancel/park check INSIDE
     * the copy — a big segment copy used to run to completion
     * before the per-segment loop-head check could see the pause.
     * The throw is the B10 funnel: run()'s join catch maps the
     * flag outcome (Cancelled > Paused > NetworkWait, default
     * Paused); a throw here always has its flag set, so the mapping
     * lands exactly. The retry loop in [copySegmentTemp] catches
     * only FileNotFoundException, so the throw propagates.
     */
    private fun copyFile(id: Long, file: File, writer: SegmentWriter, offset: Long, buffer: ByteArray): Long {
        var copied = 0L
        FileInputStream(file).use { input ->
            while (true) {
                if (host.isCancelled(id)) throw kotlinx.coroutines.CancellationException("join cancelled")
                if (host.isPaused(id)) throw kotlinx.coroutines.CancellationException("join paused")
                if (host.isNetworkWait(id)) throw kotlinx.coroutines.CancellationException("join parked")
                val read = input.read(buffer, 0, buffer.size)
                if (read == -1) break
                writer.write(buffer, 0, read, offset + copied)
                copied += read
            }
        }
        return copied
    }

    // ---- Helpers ----

    private fun lowWaterBytes(): Long =
        maxOf(LOW_WATER_MIN_BYTES, PREFLIGHT_FLOOR_BYTES / 10)

    private fun isOutOfSpace(e: java.io.IOException): Boolean {
        val message = e.message ?: return false
        return "ENOSPC" in message || "No space left" in message
    }

    /** The tier progress emitter: segments done/total, never a faked byte total. */
    private class PlaylistProgress(
        private val intervalMs: Long,
        private val totalSegments: Int,
        doneBytesAtStart: Long,
        private val nowMs: () -> Long = { System.currentTimeMillis() },
    ) {
        @Volatile private var lastEmitMs: Long = 0L
        @Volatile private var lastBytes: Long = doneBytesAtStart
        @Volatile private var writtenBytes: Long = doneBytesAtStart

        /**
         * Last instant any segment byte arrived — seeded at run start.
         * Build-15 phone verdict (Bug A): before this clock the
         * playlist path had no liveness signal at all, so a hung
         * segment open looked identical to a healthy run. The stall
         * watchdog reads this; [addBytes] refreshes it on every chunk.
         */
        @Volatile var lastByteAtMs: Long = nowMs()
            private set

        /** Give a retried attempt a fresh stall window after a fire. */
        fun markStallHandled(atMs: Long) {
            lastByteAtMs = atMs
        }

        /**
         * B10 (CP-ENG-2): the exact sum of the DONE segment temp
         * lengths — the persisted row value. Seeded from
         * `doneBytesAtStart` (the same recompute the run starts
         * from) and advanced ONLY at DONE commits (see
         * [noteSegmentDone]), never per chunk: [writtenBytes]
         * counts in-flight partial bytes too, and persisting those
         * would over-claim against the DONE temps reconcile trusts.
         * Monotonic inside a run (segments only go PENDING → DONE);
         * a resume recomputes the seed from disk, so a drift can
         * never survive a restart.
         */
        @Volatile private var doneBytes: Long = doneBytesAtStart

        /** The persisted row value: Σ DONE temp lengths. */
        fun doneBytes(): Long = doneBytes

        /** Advances the DONE sum by one committed segment's final temp length. */
        fun noteSegmentDone(bytes: Long) {
            doneBytes += bytes
        }

        /**
         * B4 (CP-403): bytes received by one segment in this run —
         * the evidence rule's sibling signal (see
         * [siblingTransferring]). Per-run only: the map is created
         * with the progress object, so DONE segments from a previous
         * run do not count.
         */
        private val bytesBySegment = ConcurrentHashMap<Int, AtomicLong>()

        fun noteSegmentBytes(segmentIndex: Int, bytes: Long) {
            bytesBySegment.getOrPut(segmentIndex) { AtomicLong(0) }.addAndGet(bytes)
        }

        /**
         * B4 (CP-403): true when another segment received bytes in
         * this run — the RANGE path's `siblingTransferring` twin. A
         * sibling that finished earlier in THIS run still counts
         * (the host served it moments ago, so the link is not dead).
         */
        fun siblingTransferring(excludeIndex: Int): Boolean =
            bytesBySegment.any { (index, bytes) -> index != excludeIndex && bytes.get() > 0 }

        suspend fun addBytes(id: Long, bytes: Long, host: PlaylistHost) {
            writtenBytes += bytes
            // Every chunk refreshes the stall clock — including the
            // chunks the emit throttle below skips, so a moving
            // transfer never trips the watchdog.
            lastByteAtMs = nowMs()
            val now = System.currentTimeMillis()
            if (now - lastEmitMs < intervalMs) return
            val elapsed = (now - lastEmitMs).coerceAtLeast(1)
            val bps = (writtenBytes - lastBytes) * 1_000 / elapsed
            lastEmitMs = now
            lastBytes = writtenBytes
            host.emit(
                id,
                DownloadEvent.Progress(
                    downloadedBytes = writtenBytes,
                    totalBytes = null,
                    bytesPerSecond = bps,
                    segmentCount = totalSegments,
                    segmentRanges = emptyList(),
                ),
            )
        }
    }
}
