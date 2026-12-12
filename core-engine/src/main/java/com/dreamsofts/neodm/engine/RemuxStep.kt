package com.dreamsofts.neodm.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * One media track as the remux planner sees it (Phase 5.4, FR-527–
 * FR-530, T123): the MIME type + whether it is video. The planner is
 * pure Kotlin — no `android.media` import — so its tests run on the
 * JVM ([RemuxTest], T123). The executor ([RemuxStep]) is the only
 * part that touches the framework, and it never runs on the JVM
 * (MediaExtractor is a stub there — the step degrades to the honest
 * fallback, never a crash).
 */
data class RemuxTrack(
    val mimeType: String,
    val isVideo: Boolean,
)

/** The planner's verdict for one joined file's track list. */
sealed interface RemuxPlan {
    /** Remux these tracks (video first, then audio) into one MP4. */
    data class Remux(val selected: List<RemuxTrack>) : RemuxPlan

    /** Keep the original container, for this reason. */
    data class KeepOriginal(val reason: String) : RemuxPlan
}

/**
 * The remux planner (Phase 5.4, FR-527–FR-530, T123/T124; widened
 * B23, 2026-12-12): the MP4-container codec rule, pure and
 * JVM-testable. The set is exactly what the platform `MediaMuxer`
 * accepts into MPEG_4 on API 29 (minSdk) per the official codec
 * table (developer.android.com/reference/android/media/MediaMuxer):
 * AVC, HEVC (API 24+), MPEG-4 video, H.263, AAC, AMR-NB, AMR-WB.
 * Deliberately NOT held, although the MP4 container itself could
 * carry them, because `MediaMuxer.addTrack` rejects them on
 * API 29: AC-3 (`audio/ac3`), E-AC-3 (`audio/eac3`), MP3
 * (`audio/mpeg`), Opus-in-MP4 (`audio/opus`, WebM/OGG only for the
 * muxer), and AV1 (`video/av01`, muxer support only from API 34 —
 * widening to it would break API 29–33). Those rows keep the
 * original container, are marked `conversionNeeded`, and wait for
 * the FFmpeg pass (Beta.7) instead of failing inside the muxer.
 * A video/audio track whose codec is not held refuses the whole
 * remux with the codec named in the reason — a partial remux
 * (video without its audio) would be a worse file than the
 * original. Non-audio/video tracks (subtitles, …) are ignored:
 * they are neither selected nor a reason to refuse.
 */
object RemuxPlanner {

    /** The MIME types `MediaMuxer` holds in MPEG_4 on API 29+ (B23). */
    val MP4_HOLDABLE_MIME_TYPES: Set<String> = setOf(
        "video/avc",
        "video/hevc",
        "video/mp4v-es",
        "video/3gpp",
        "audio/mp4a-latm",
        "audio/3gpp",
        "audio/amr-wb",
    )

    fun plan(tracks: List<RemuxTrack>): RemuxPlan {
        val media = tracks.filter { it.isVideo || it.mimeType.startsWith("audio/") }
        if (media.isEmpty()) return RemuxPlan.KeepOriginal("NO_MEDIA_TRACKS")
        for (track in media) {
            if (track.mimeType !in MP4_HOLDABLE_MIME_TYPES) {
                return RemuxPlan.KeepOriginal("CODEC_NOT_HELD: ${track.mimeType}")
            }
        }
        val video = media.filter { it.isVideo }
        val audio = media.filter { !it.isVideo }
        return RemuxPlan.Remux(video + audio)
    }
}

/**
 * B23 (2026-12-12): the pure interleaving choice — given each
 * track's head-sample timestamp (null = track exhausted), the next
 * sample to write is the one with the smallest timestamp; ties go
 * to the lowest track index (video before audio, the muxer order).
 * Writing whole tracks sequentially (the pre-B23 copy) makes
 * MPEG4Writer buffer or reject a long file's second track; samples
 * must reach the muxer interleaved in timestamp order. Pure so the
 * ordering is JVM-testable with synthetic sample streams.
 */
object RemuxInterleaver {
    fun nextTrack(headTimesUs: List<Long?>): Int? {
        var best: Int? = null
        var bestTime = Long.MAX_VALUE
        for ((index, time) in headTimesUs.withIndex()) {
            if (time != null && time < bestTime) {
                best = index
                bestTime = time
            }
        }
        return best
    }
}

/**
 * B23 (2026-12-12): timestamp normalization for TS → MP4. Raw TS
 * PTS values start at an arbitrary base (often seconds or hours
 * into the broadcast clock) and the audio/video bases differ;
 * writing them raw gives the MP4 a huge start offset and can make
 * players show a frozen first frame or reject the file. The
 * normalizer subtracts ONE base — the minimum first-sample PTS
 * across all tracks — from every sample, so the A/V offset the
 * source carries is preserved exactly while the earliest sample
 * lands at 0. Per track, output is clamped strictly increasing:
 * a sample at or before the track's previous output is bumped to
 * previous + 1 µs. The bump is the documented trade: TS gives PTS
 * only (no DTS), B-frame PTS in decode order is non-monotonic, and
 * a non-increasing timestamp is what makes MPEG4Writer refuse the
 * sample outright — a 1 µs nudge keeps the file writable at the
 * cost of a sub-frame presentation shift on reordered frames.
 * Pure and JVM-testable.
 */
class RemuxTimestampNormalizer(private val baseUs: Long) {
    private val lastWrittenUs = HashMap<Int, Long>()

    fun normalize(trackIndex: Int, ptsUs: Long): Long {
        var out = ptsUs - baseUs
        if (out < 0) out = 0
        val last = lastWrittenUs[trackIndex]
        if (last != null && out <= last) out = last + 1
        lastWrittenUs[trackIndex] = out
        return out
    }
}

/**
 * B23 (2026-12-12): AAC `csd-0` (AudioSpecificConfig) synthesis for
 * the case where the extractor format carries no codec-specific
 * data — `MediaMuxer.addTrack` requires it for AAC. Stagefright's
 * TS parser normally synthesizes it from the ADTS header, but when
 * it does not, the config is rebuilt from the format's profile,
 * sample rate, and channel count: 5 bits audioObjectType, 4 bits
 * samplingFrequencyIndex, 4 bits channelConfiguration, 3 zero bits
 * (GASpecificConfig), packed into 2 bytes (ISO/IEC 14496-3).
 * Only plain AAC object types 1–4 (Main/LC/SSR/LTP) are
 * synthesized — HE-AAC (5/29) needs an extension config this
 * 2-byte form cannot express, so it returns null and the remux
 * keeps the original rather than writing a wrong config. A missing
 * profile also returns null: the profile is never guessed. Pure
 * and JVM-testable.
 */
object AacSpecificConfig {

    private val SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000,
        24000, 22050, 16000, 12000, 11025, 8000, 7350,
    )

    fun synthesize(profile: Int?, sampleRate: Int, channelCount: Int): ByteArray? {
        if (profile == null || profile !in 1..4) return null
        val rateIndex = SAMPLE_RATES.indexOf(sampleRate)
        if (rateIndex < 0) return null
        // channelConfiguration: 1–6 map to themselves (6 = 5.1);
        // 8 channels is configuration 7 (7.1). 7 channels has no
        // single configuration value — refuse rather than guess.
        val channelConfig = when (channelCount) {
            in 1..6 -> channelCount
            8 -> 7
            else -> return null
        }
        val byte0 = (profile shl 3) or (rateIndex shr 1)
        val byte1 = ((rateIndex and 1) shl 7) or (channelConfig shl 3)
        return byteArrayOf(byte0.toByte(), byte1.toByte())
    }
}

/**
 * B23 (2026-12-12): container sniffing for the honest-extension
 * rule — when the remux keeps the original, the published file
 * must not lie about what it is (a raw TS join published as `.mp4`
 * is what the owner reported: "file convert ni hoti"). The first
 * bytes decide: an ISO-BMFF `ftyp` box at offset 4 is MP4-family;
 * MPEG-TS sync bytes (0x47 at offset 0 and at the 188-byte packet
 * boundary) are TS. Anything else is unknown (null) and the name
 * is left alone. Pure and JVM-testable.
 */
object RemuxContainerSniff {

    fun extensionFor(header: ByteArray): String? {
        if (header.size >= 8 &&
            header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) {
            return ".mp4"
        }
        if (header.isNotEmpty() && header[0] == 0x47.toByte() &&
            (header.size <= 188 || header[188] == 0x47.toByte())
        ) {
            return ".ts"
        }
        return null
    }

    /** [fileName] with its extension replaced by [extension] (with dot). */
    fun honestFileName(fileName: String, extension: String): String {
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        return base + extension
    }
}

/** The outcome of one remux attempt. */
sealed interface RemuxResult {
    /** The `.part` is now the remuxed MP4. */
    data object Remuxed : RemuxResult

    /**
     * The `.part` is the original join, for this reason.
     * [keptExtension] (B23) is the sniffed honest extension of the
     * kept container (`.ts` / `.mp4`), or null when unknown — the
     * caller publishes under it instead of a lying `.mp4`.
     */
    data class KeptOriginal(
        val reason: String,
        val keptExtension: String? = null,
    ) : RemuxResult

    /** Not enough free space for the remux temp — pause, do not fail. */
    data object NeedsSpace : RemuxResult

    /**
     * B16 (CP-ENG-3, P2-ENG-3): the remux was interrupted by a
     * pause — the temp is deleted, the `.part` is untouched, and a
     * resume re-runs the remux idempotently.
     */
    data object Paused : RemuxResult

    /**
     * B16 (CP-ENG-3, P2-ENG-3): the remux was interrupted by a
     * cancel — the temp is deleted, the `.part` is untouched.
     */
    data object Cancelled : RemuxResult
}

/**
 * B16 (CP-ENG-3, P2-ENG-3): thrown from the copy loop when a pause
 * or cancel is seen mid-remux — caught in
 * [RemuxStep.remux]/[RemuxStep.remuxPair] BEFORE the generic
 * failure catch, so an interruption deletes the temp and returns
 * Paused/Cancelled instead of being misread as a remux failure
 * (KeptOriginal).
 */
private class RemuxInterruptedException(val cancelled: Boolean) : Exception(
    if (cancelled) "remux cancelled" else "remux paused",
)

/** B16 (CP-ENG-3): the remux progress-hook granularity (see [RemuxStep.onProgress]). */
private const val REMUX_PROGRESS_REPORT_BYTES: Long = 1024 * 1024

/** B23: the sample-buffer floor — `KEY_MAX_INPUT_SIZE` is only a hint. */
private const val REMUX_MIN_BUFFER_BYTES: Int = 1024 * 1024

/** B23: a sample larger than this is corrupt input, not a buffer problem. */
private const val REMUX_MAX_SAMPLE_BYTES: Long = 64L * 1024 * 1024

/**
 * The remux step (Phase 5.4, FR-527–FR-533, T124–T127; executor
 * rebuilt B23, 2026-12-12): `MediaExtractor` → `MediaMuxer`,
 * framework APIs only — no ffmpeg, no yt-dlp, no native remux
 * library (FR-533, size + licence). `MediaMuxer` alone is never
 * asked to read TS: the extractor reads the joined file (TS or
 * fMP4), the muxer writes MP4.
 *
 * B23 executor rules, from the build-17 phone verdict (file
 * downloaded fully, conversion silently did nothing):
 * - Samples are copied INTERLEAVED by timestamp across tracks
 *   ([RemuxInterleaver]), one extractor per track so every track's
 *   head timestamp is peekable — the old whole-track-sequential
 *   copy is what MPEG4Writer buffers/rejects on long files.
 * - Timestamps are normalized ([RemuxTimestampNormalizer]): one
 *   base PTS subtracted, per-track strictly increasing.
 * - The sample buffer floor is 1 MiB and grows to the actual
 *   sample size — `KEY_MAX_INPUT_SIZE` from a TS extractor is an
 *   optional hint, not a bound.
 * - AAC without `csd-0` gets a synthesized AudioSpecificConfig
 *   ([AacSpecificConfig]) before `addTrack`.
 * - Nothing is silent: start, finish (remuxed vs kept-original +
 *   reason) are logged through [logDiagnostic], and a kept
 *   original carries its sniffed honest extension.
 *
 * Safety rules (FR-530): the output is written to a temp file beside
 * the `.part` (`.part.remux`) and moved over it only on success — a
 * failure (codec, timestamp, B-frame, unsupported container) deletes
 * the temp and keeps the original `.part` untouched, so the download
 * never ends with an empty or corrupt file. On the JVM the framework
 * is a stub — `setDataSource` throws — and the step degrades to
 * `KeptOriginal("UNSUPPORTED_CONTAINER: …")`, so the playlist tests
 * prove the fallback path without a device.
 *
 * Space (FR-531, T127): the remux is one more full pass — the output
 * temp holds a second copy of the file. The preflight (T119, ~3×)
 * accounts for it at enqueue; this step re-checks free space before
 * starting (space may have shrunk since) and returns `NeedsSpace`
 * instead of failing — the download pauses with `OUT_OF_SPACE` and a
 * resume re-runs the join (idempotent) + the remux.
 *
 * Open for tests only (B8, CP-AUDIO): the playlist A/V guard test
 * records which entry point the downloader takes (`remux` vs
 * `remuxPair`) with a subclass — the class has no subclasses in
 * production, and the two methods' behaviour is unchanged.
 */
open class RemuxStep(
    /** Free bytes under a directory (the engine passes the preflight). */
    private val availableBytes: (File) -> Long,
    /**
     * B16 (CP-ENG-3, P2-ENG-3): the pause hook, read before every
     * sample in the copy loop — the engine binds the run's worker
     * handle (`pauseRequested`); a test fake binds its own flag.
     * Null (the old single-arg construction) never interrupts.
     */
    private val isPaused: (() -> Boolean)? = null,
    /**
     * B16 (CP-ENG-3, P2-ENG-3): the cancel hook, read before every
     * sample in the copy loop — checked before the pause hook, the
     * same Cancelled > Paused order as the B10 join mapping.
     */
    private val isCancelled: (() -> Boolean)? = null,
    /**
     * B23 (2026-12-12): the diagnostic sink — production wires
     * `healLog::logDiagnostic` (the NeoLog export), so the phone log
     * answers "did conversion run, and if not, why" from these lines
     * alone. The default no-op keeps unit tests quiet.
     */
    private val logDiagnostic: (tag: String, message: String) -> Unit = { _, _ -> },
) {

    /**
     * B16 (CP-ENG-3, P2-ENG-3): the remux progress hook — invoked
     * with the total bytes copied so far (1 MiB granularity). Set
     * by the caller before each remux call: the row id the hook
     * needs is known only at the call site, and a shared mutable
     * callback would race across concurrent workers, so the
     * direct path constructs a fresh step per run (see
     * EngineImpl.publishStep) and the playlist path sets it per
     * remux (see PlaylistDownloader.remuxJoined). Null = silent
     * (the old behaviour).
     */
    var onProgress: ((bytesCopied: Long) -> Unit)? = null

    /**
     * B16 (CP-ENG-3, P2-ENG-3): the per-remux progress accumulator
     * — the copy loop reports each sample's bytes; this folds them
     * into the running total and invokes [onProgress] at most once
     * per MiB copied. One accumulator per remux call (never shared
     * across concurrent workers — the step is constructed per run).
     */
    private fun progressReporter(): (Long) -> Unit {
        var copiedTotal = 0L
        var nextReportAt = REMUX_PROGRESS_REPORT_BYTES
        return { bytes ->
            copiedTotal += bytes
            if (copiedTotal >= nextReportAt) {
                onProgress?.invoke(copiedTotal)
                nextReportAt = copiedTotal + REMUX_PROGRESS_REPORT_BYTES
            }
        }
    }

    /** One selected track: its source file, extractor index, format. */
    private data class SourceSpec(
        val file: File,
        val index: Int,
        val format: MediaFormat,
        val track: RemuxTrack,
    )

    /** B23: a kept-original verdict with the sniffed honest extension. */
    private fun keptOriginal(file: File, reason: String): RemuxResult.KeptOriginal =
        RemuxResult.KeptOriginal(reason, sniffExtension(file))

    private fun sniffExtension(file: File): String? = runCatching {
        if (!file.exists()) return@runCatching null
        val header = ByteArray(376)
        val read = FileInputStream(file).use { input ->
            var total = 0
            while (total < header.size) {
                val n = input.read(header, total, header.size - total)
                if (n < 0) break
                total += n
            }
            total
        }
        RemuxContainerSniff.extensionFor(header.copyOf(read))
    }.getOrNull()

    /** B23: the finish line — conversion is never silent again. */
    private fun finish(kind: String, result: RemuxResult): RemuxResult {
        val detail = when (result) {
            is RemuxResult.Remuxed -> "remuxed"
            is RemuxResult.KeptOriginal ->
                "kept-original reason=${result.reason} keptExtension=${result.keptExtension ?: "unknown"}"
            is RemuxResult.NeedsSpace -> "needs-space"
            is RemuxResult.Paused -> "paused"
            is RemuxResult.Cancelled -> "cancelled"
        }
        logDiagnostic("NeoDM/remux", "Remux finish kind=$kind result=$detail")
        return result
    }

    /** Remuxes [partFile] in place, or keeps it with a reason. */
    open fun remux(partFile: File): RemuxResult {
        logDiagnostic(
            "NeoDM/remux",
            "Remux start kind=single bytes=${if (partFile.exists()) partFile.length() else -1}",
        )
        if (!partFile.exists() || partFile.length() == 0L) {
            return finish("single", keptOriginal(partFile, "REMUX_INPUT_MISSING"))
        }
        val dir = partFile.parentFile
            ?: return finish("single", keptOriginal(partFile, "REMUX_INPUT_MISSING"))
        if (availableBytes(dir) < partFile.length()) {
            return finish("single", RemuxResult.NeedsSpace)
        }
        val probe = MediaExtractor()
        try {
            try {
                probe.setDataSource(partFile.absolutePath)
            } catch (e: Exception) {
                return finish(
                    "single",
                    keptOriginal(
                        partFile,
                        "UNSUPPORTED_CONTAINER: ${e.message ?: e.javaClass.simpleName}",
                    ),
                )
            }
            val candidates = mediaCandidates(probe, partFile)
            val plan = RemuxPlanner.plan(candidates.map { it.track })
            if (plan is RemuxPlan.KeepOriginal) {
                return finish("single", keptOriginal(partFile, plan.reason))
            }
            val ordered = orderSelected(candidates, (plan as RemuxPlan.Remux).selected)
                ?: return finish("single", keptOriginal(partFile, "REMUX_TRACK_MISMATCH"))
            return finish("single", execute(ordered, partFile))
        } finally {
            runCatching { probe.release() }
        }
    }

    /**
     * Spec 025 G2 (§26): remuxes a split video + audio pair (the A/V
     * split — the video leg in [videoFile], the audio leg in
     * [audioFile]) into one MP4, in place over the video file. Same
     * safety rules as [remux]: the output goes to a temp file beside
     * the video part and moves over it only on success; a refusal or
     * a failure keeps both legs untouched (the caller marks
     * `conversionNeeded` and publishes the video leg as-is — the
     * audio leg stays at `<part>.audio` for the FFmpeg pass). On the
     * JVM the framework is a stub — `setDataSource` throws — and the
     * step degrades to the honest fallback, never a crash.
     *
     * The audio leg is deleted by the caller after a successful
     * remux (its samples are inside the MP4 now), never here — this
     * function only ever touches the video file + the temp.
     */
    open fun remuxPair(videoFile: File, audioFile: File): RemuxResult {
        logDiagnostic(
            "NeoDM/remux",
            "Remux start kind=pair videoBytes=${if (videoFile.exists()) videoFile.length() else -1}" +
                " audioBytes=${if (audioFile.exists()) audioFile.length() else -1}",
        )
        if (!videoFile.exists() || videoFile.length() == 0L) {
            return finish("pair", keptOriginal(videoFile, "REMUX_INPUT_MISSING"))
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            return finish("pair", keptOriginal(videoFile, "REMUX_AUDIO_MISSING"))
        }
        val dir = videoFile.parentFile
            ?: return finish("pair", keptOriginal(videoFile, "REMUX_INPUT_MISSING"))
        if (availableBytes(dir) < videoFile.length() + audioFile.length()) {
            return finish("pair", RemuxResult.NeedsSpace)
        }
        val videoProbe = MediaExtractor()
        val audioProbe = MediaExtractor()
        try {
            try {
                videoProbe.setDataSource(videoFile.absolutePath)
            } catch (e: Exception) {
                return finish(
                    "pair",
                    keptOriginal(
                        videoFile,
                        "UNSUPPORTED_CONTAINER: ${e.message ?: e.javaClass.simpleName}",
                    ),
                )
            }
            try {
                audioProbe.setDataSource(audioFile.absolutePath)
            } catch (e: Exception) {
                return finish(
                    "pair",
                    keptOriginal(
                        videoFile,
                        "UNSUPPORTED_CONTAINER: ${e.message ?: e.javaClass.simpleName}",
                    ),
                )
            }
            // One candidate list, video leg first then audio leg — a
            // MIME binds to its own leg (video and audio MIMEs never
            // overlap), so the planner's order (video first, then
            // audio) is also the muxer order.
            val candidates = mediaCandidates(videoProbe, videoFile) +
                mediaCandidates(audioProbe, audioFile)
            val plan = RemuxPlanner.plan(candidates.map { it.track })
            if (plan is RemuxPlan.KeepOriginal) {
                return finish("pair", keptOriginal(videoFile, plan.reason))
            }
            val ordered = orderSelected(candidates, (plan as RemuxPlan.Remux).selected)
                ?: return finish("pair", keptOriginal(videoFile, "REMUX_TRACK_MISMATCH"))
            return finish("pair", execute(ordered, videoFile))
        } finally {
            runCatching { videoProbe.release() }
            runCatching { audioProbe.release() }
        }
    }

    /** The audio/video tracks of one probed file, in extractor order. */
    private fun mediaCandidates(extractor: MediaExtractor, file: File): List<SourceSpec> =
        (0 until extractor.trackCount).mapNotNull { index ->
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return@mapNotNull null
            if (!mime.startsWith("video/") && !mime.startsWith("audio/")) {
                return@mapNotNull null
            }
            SourceSpec(file, index, format, RemuxTrack(mime, mime.startsWith("video/")))
        }

    /**
     * Binds the planner's selected tracks to candidates in muxer
     * order (video first, then audio). Matching consumes each
     * candidate once, in order — two tracks sharing one MIME (two
     * video renditions) never collapse onto the same extractor
     * index. Null when a selected track has no candidate left.
     */
    private fun orderSelected(
        candidates: List<SourceSpec>,
        selected: List<RemuxTrack>,
    ): List<SourceSpec>? {
        val pool = candidates.toMutableList()
        val ordered = selected.mapNotNull { track ->
            val found = pool.indexOfFirst { it.track == track }
            if (found == -1) null else pool.removeAt(found)
        }
        return if (ordered.size == selected.size) ordered else null
    }

    /**
     * B23: the shared executor — mux [ordered] tracks into a temp
     * beside [targetFile] and move it over the target only on
     * success. An interruption deletes the temp and returns
     * Paused/Cancelled; any other failure deletes the temp and
     * keeps the original with the reason (FR-530).
     */
    private fun execute(ordered: List<SourceSpec>, targetFile: File): RemuxResult {
        val dir = targetFile.parentFile
            ?: return keptOriginal(targetFile, "REMUX_INPUT_MISSING")
        val tempFile = File(dir, "${targetFile.name}.remux")
        logDiagnostic(
            "NeoDM/remux",
            "Remux tracks=${ordered.joinToString(",") { it.track.mimeType }}",
        )
        try {
            val muxer = MediaMuxer(
                tempFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            try {
                val muxerIndices = ordered.map { spec ->
                    muxer.addTrack(prepareFormat(spec))
                }
                muxer.start()
                // B16 (CP-ENG-3, P2-ENG-3): the sample bytes ride the
                // progress reporter — the remux no longer runs silent.
                copyInterleaved(ordered, muxer, muxerIndices, progressReporter())
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
            }
            // Atomic move (same directory, same filesystem): the .part
            // becomes the remuxed file only on success.
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            return RemuxResult.Remuxed
        } catch (e: RemuxInterruptedException) {
            // B16 (CP-ENG-3, P2-ENG-3): a pause/cancel mid-remux is
            // an interruption, not a failure — the temp is deleted,
            // the `.part` was never touched, and a resume re-runs
            // the remux idempotently.
            runCatching { tempFile.delete() }
            return if (e.cancelled) RemuxResult.Cancelled else RemuxResult.Paused
        } catch (e: Exception) {
            // A remux failure (codec, timestamp, B-frame, …) keeps the
            // original container with the reason — never an empty or
            // corrupt file (FR-530). The temp is deleted; the .part
            // was never touched.
            runCatching { tempFile.delete() }
            return keptOriginal(
                targetFile,
                "REMUX_FAILED: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    /**
     * B23: the format handed to `addTrack`. AAC must carry `csd-0`;
     * when the extractor did not synthesize one, rebuild it from
     * profile / sample rate / channel count ([AacSpecificConfig]).
     * A format that still has no `csd-0` goes to the muxer as-is —
     * its refusal then surfaces as a logged kept-original, never a
     * silent drop.
     */
    private fun prepareFormat(spec: SourceSpec): MediaFormat {
        val format = spec.format
        if (spec.track.mimeType == "audio/mp4a-latm" && !format.containsKey("csd-0")) {
            val profile = runCatching {
                format.getInteger(MediaFormat.KEY_AAC_PROFILE)
            }.getOrNull()
            val sampleRate = runCatching {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }.getOrNull()
            val channelCount = runCatching {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }.getOrNull()
            val csd = if (sampleRate != null && channelCount != null) {
                AacSpecificConfig.synthesize(profile, sampleRate, channelCount)
            } else {
                null
            }
            if (csd != null) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                logDiagnostic(
                    "NeoDM/remux",
                    "Remux synthesized AAC csd-0 profile=$profile" +
                        " sampleRate=$sampleRate channels=$channelCount",
                )
            } else {
                logDiagnostic(
                    "NeoDM/remux",
                    "Remux AAC csd-0 missing and not synthesizable" +
                        " profile=$profile sampleRate=$sampleRate channels=$channelCount",
                )
            }
        }
        return format
    }

    /**
     * B23: the interleaved sample copy. One extractor per track
     * (same file opened once per track for the single-file remux;
     * each leg's file for the pair), each selecting only its track,
     * so every track's head timestamp is peekable and the earliest
     * sample is always written next ([RemuxInterleaver]) with a
     * normalized timestamp ([RemuxTimestampNormalizer]). No seek:
     * a fresh extractor starts at the beginning, and TS is not
     * reliably seekable. The pause/cancel check runs before every
     * sample (B16), and copied bytes ride the progress reporter.
     */
    private fun copyInterleaved(
        ordered: List<SourceSpec>,
        muxer: MediaMuxer,
        muxerIndices: List<Int>,
        onSampleBytes: (Long) -> Unit,
    ) {
        val extractors = ArrayList<MediaExtractor>(ordered.size)
        try {
            for (spec in ordered) {
                val extractor = MediaExtractor()
                extractors += extractor
                extractor.setDataSource(spec.file.absolutePath)
                extractor.selectTrack(spec.index)
            }
            val buffers = ordered.map { spec ->
                val hinted = runCatching {
                    spec.format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                }.getOrNull() ?: 0
                ByteBuffer.allocate(maxOf(REMUX_MIN_BUFFER_BYTES, hinted))
            }.toMutableList()
            fun headTimeUs(extractor: MediaExtractor): Long? =
                if (extractor.sampleTrackIndex < 0 || extractor.sampleSize < 0) {
                    null
                } else {
                    extractor.sampleTime
                }
            val heads = extractors.map { headTimeUs(it) }.toMutableList()
            for ((index, head) in heads.withIndex()) {
                if (head == null) {
                    throw IllegalStateException(
                        "REMUX_EMPTY_TRACK: ${ordered[index].track.mimeType}",
                    )
                }
            }
            val baseUs = heads.filterNotNull().min()
            val normalizer = RemuxTimestampNormalizer(baseUs)
            logDiagnostic(
                "NeoDM/remux",
                "Remux basePtsUs=$baseUs headsUs=${heads.joinToString(",")}",
            )
            val info = MediaCodec.BufferInfo()
            while (true) {
                // B16 (CP-ENG-3, P2-ENG-3): the pause/cancel check
                // INSIDE the sample loop — a pause tapped during a
                // long remux used to be honoured only after the
                // whole remux finished. The check is before every
                // sample read, so the interruption lands within one
                // sample.
                if (isCancelled?.invoke() == true) {
                    throw RemuxInterruptedException(cancelled = true)
                }
                if (isPaused?.invoke() == true) {
                    throw RemuxInterruptedException(cancelled = false)
                }
                val trackIndex = RemuxInterleaver.nextTrack(heads) ?: break
                val extractor = extractors[trackIndex]
                // B23: grow to the real sample — the format hint is
                // not a bound, and a too-small buffer must never
                // fail the remux.
                val declaredSize = extractor.sampleSize
                if (declaredSize > REMUX_MAX_SAMPLE_BYTES) {
                    throw IllegalStateException(
                        "REMUX_SAMPLE_TOO_LARGE: $declaredSize",
                    )
                }
                if (declaredSize > buffers[trackIndex].capacity()) {
                    buffers[trackIndex] = ByteBuffer.allocate(declaredSize.toInt())
                }
                val buffer = buffers[trackIndex]
                val sampleTimeUs = extractor.sampleTime
                val sampleFlags = extractor.sampleFlags
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) {
                    heads[trackIndex] = null
                    continue
                }
                info.set(
                    0,
                    sampleSize,
                    normalizer.normalize(trackIndex, sampleTimeUs),
                    sampleFlags,
                )
                muxer.writeSampleData(muxerIndices[trackIndex], buffer, info)
                onSampleBytes(sampleSize.toLong())
                heads[trackIndex] = if (extractor.advance()) {
                    headTimeUs(extractor)
                } else {
                    null
                }
            }
        } finally {
            for (extractor in extractors) {
                runCatching { extractor.release() }
            }
        }
    }
}
