package com.dreamsofts.neodm.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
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
 * The remux planner (Phase 5.4, FR-527–FR-530, T123/T124): the
 * MP4-container codec rule, pure and JVM-testable. MP4 can hold
 * H.264 (`video/avc`), HEVC (`video/hevc`), and AAC
 * (`audio/mp4a-latm`) — nothing else in this phase. A video/audio
 * track whose codec the container cannot hold (MP3, Opus-in-TS, …)
 * refuses the whole remux with the codec named in the reason — a
 * partial remux (video without its audio) would be a worse file than
 * the original. Non-audio/video tracks (subtitles, …) are ignored:
 * they are neither selected nor a reason to refuse.
 */
object RemuxPlanner {

    /** The MIME types an MP4 container can hold (FR-527). */
    val MP4_HOLDABLE_MIME_TYPES: Set<String> = setOf(
        "video/avc",
        "video/hevc",
        "audio/mp4a-latm",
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

/** The outcome of one remux attempt. */
sealed interface RemuxResult {
    /** The `.part` is now the remuxed MP4. */
    data object Remuxed : RemuxResult

    /** The `.part` is the original join, for this reason. */
    data class KeptOriginal(val reason: String) : RemuxResult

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
 * B16 (CP-ENG-3, P2-ENG-3): thrown from [RemuxStep.copyTrack]
 * when a pause or cancel is seen mid-remux — caught in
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

/**
 * The remux step (Phase 5.4, FR-527–FR-533, T124–T127): `MediaExtractor`
 * → `MediaMuxer`, framework APIs only — no ffmpeg, no yt-dlp, no
 * native remux library (FR-533, size + licence). `MediaMuxer` alone is
 * never asked to read TS: the extractor reads the joined file (TS or
 * fMP4), the muxer writes MP4.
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
 */
/**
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
     * sample in [copyTrack] — the engine binds the run's worker
     * handle (`pauseRequested`); a test fake binds its own flag.
     * Null (the old single-arg construction) never interrupts.
     */
    private val isPaused: (() -> Boolean)? = null,
    /**
     * B16 (CP-ENG-3, P2-ENG-3): the cancel hook, read before every
     * sample in [copyTrack] — checked before the pause hook, the
     * same Cancelled > Paused order as the B10 join mapping.
     */
    private val isCancelled: (() -> Boolean)? = null,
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
     * — `copyTrack` reports each sample's bytes; this folds them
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

    /** Remuxes [partFile] in place, or keeps it with a reason. */
    open fun remux(partFile: File): RemuxResult {
        if (!partFile.exists() || partFile.length() == 0L) {
            return RemuxResult.KeptOriginal("REMUX_INPUT_MISSING")
        }
        val dir = partFile.parentFile ?: return RemuxResult.KeptOriginal("REMUX_INPUT_MISSING")
        if (availableBytes(dir) < partFile.length()) {
            return RemuxResult.NeedsSpace
        }
        val tempFile = File(dir, "${partFile.name}.remux")
        val extractor = MediaExtractor()
        try {
            try {
                extractor.setDataSource(partFile.absolutePath)
            } catch (e: Exception) {
                return RemuxResult.KeptOriginal(
                    "UNSUPPORTED_CONTAINER: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            val formats = (0 until extractor.trackCount).map { index ->
                index to extractor.getTrackFormat(index)
            }
            val tracks = formats.mapNotNull { (_, format) ->
                val mime = format.getString(MediaFormat.KEY_MIME) ?: return@mapNotNull null
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) return@mapNotNull null
                RemuxTrack(mime, mime.startsWith("video/"))
            }
            val plan = RemuxPlanner.plan(tracks)
            if (plan is RemuxPlan.KeepOriginal) {
                return RemuxResult.KeptOriginal(plan.reason)
            }
            val selected = (plan as RemuxPlan.Remux).selected
            // The selected tracks, in muxer order (video first, then
            // audio), each bound to its extractor index + format.
            // Matching consumes each candidate once, in order — two
            // tracks sharing one MIME (two video renditions) never
            // collapse onto the same extractor index.
            val candidates = formats.mapNotNull { (index, format) ->
                val mime = format.getString(MediaFormat.KEY_MIME) ?: return@mapNotNull null
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) return@mapNotNull null
                Triple(index, format, RemuxTrack(mime, mime.startsWith("video/")))
            }.toMutableList()
            val ordered = selected.mapNotNull { track ->
                val found = candidates.indexOfFirst { (_, _, candidate) -> candidate == track }
                if (found == -1) null else candidates.removeAt(found)
            }
            if (ordered.size != selected.size) {
                return RemuxResult.KeptOriginal("REMUX_TRACK_MISMATCH")
            }
            val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val muxerIndices = ordered.map { (_, format, _) -> muxer.addTrack(format) }
                muxer.start()
                // B16 (CP-ENG-3, P2-ENG-3): the sample bytes ride the
                // progress reporter — the remux no longer runs silent.
                val report = progressReporter()
                ordered.forEachIndexed { i, (extractorIndex, format, _) ->
                    copyTrack(
                        extractor = extractor,
                        extractorIndex = extractorIndex,
                        format = format,
                        muxer = muxer,
                        muxerIndex = muxerIndices[i],
                        onSampleBytes = report,
                    )
                }
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
            }
            // Atomic move (same directory, same filesystem): the .part
            // becomes the remuxed file only on success.
            if (!tempFile.renameTo(partFile)) {
                tempFile.copyTo(partFile, overwrite = true)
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
            return RemuxResult.KeptOriginal(
                "REMUX_FAILED: ${e.message ?: e.javaClass.simpleName}",
            )
        } finally {
            runCatching { extractor.release() }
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
        if (!videoFile.exists() || videoFile.length() == 0L) {
            return RemuxResult.KeptOriginal("REMUX_INPUT_MISSING")
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            return RemuxResult.KeptOriginal("REMUX_AUDIO_MISSING")
        }
        val dir = videoFile.parentFile ?: return RemuxResult.KeptOriginal("REMUX_INPUT_MISSING")
        if (availableBytes(dir) < videoFile.length() + audioFile.length()) {
            return RemuxResult.NeedsSpace
        }
        val tempFile = File(dir, "${videoFile.name}.remux")
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        try {
            try {
                videoExtractor.setDataSource(videoFile.absolutePath)
            } catch (e: Exception) {
                return RemuxResult.KeptOriginal(
                    "UNSUPPORTED_CONTAINER: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            try {
                audioExtractor.setDataSource(audioFile.absolutePath)
            } catch (e: Exception) {
                return RemuxResult.KeptOriginal(
                    "UNSUPPORTED_CONTAINER: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            // One candidate list, video first then audio — a MIME binds
            // to its own leg (video/* and audio/* never overlap), so
            // the planner's order (video first, then audio) is also
            // the muxer order.
            val candidates = mutableListOf<TrackBinding>()
            for ((extractor, isVideoFile) in listOf(videoExtractor to true, audioExtractor to false)) {
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                    candidates += TrackBinding(extractor, index, format, RemuxTrack(mime, mime.startsWith("video/")))
                }
            }
            val plan = RemuxPlanner.plan(candidates.map { it.track })
            if (plan is RemuxPlan.KeepOriginal) {
                return RemuxResult.KeptOriginal(plan.reason)
            }
            val selected = (plan as RemuxPlan.Remux).selected
            val ordered = selected.mapNotNull { track ->
                val found = candidates.indexOfFirst { it.track == track }
                if (found == -1) null else candidates.removeAt(found)
            }
            if (ordered.size != selected.size) {
                return RemuxResult.KeptOriginal("REMUX_TRACK_MISMATCH")
            }
            val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val muxerIndices = ordered.map { (_, _, format, _) -> muxer.addTrack(format) }
                muxer.start()
                // B16 (CP-ENG-3, P2-ENG-3): the sample bytes ride the
                // progress reporter — the remux no longer runs silent.
                val report = progressReporter()
                ordered.forEachIndexed { i, (extractor, extractorIndex, format, _) ->
                    copyTrack(
                        extractor = extractor,
                        extractorIndex = extractorIndex,
                        format = format,
                        muxer = muxer,
                        muxerIndex = muxerIndices[i],
                        onSampleBytes = report,
                    )
                }
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
            }
            // Atomic move (same directory, same filesystem): the video
            // part becomes the remuxed file only on success.
            if (!tempFile.renameTo(videoFile)) {
                tempFile.copyTo(videoFile, overwrite = true)
                tempFile.delete()
            }
            return RemuxResult.Remuxed
        } catch (e: RemuxInterruptedException) {
            // B16 (CP-ENG-3, P2-ENG-3): a pause/cancel mid-remux is
            // an interruption, not a failure — the temp is deleted,
            // both legs were never touched, and a resume re-runs the
            // remux idempotently.
            runCatching { tempFile.delete() }
            return if (e.cancelled) RemuxResult.Cancelled else RemuxResult.Paused
        } catch (e: Exception) {
            // A remux failure keeps both legs untouched, never an
            // empty or corrupt file (FR-530). The temp is deleted;
            // the video part was never touched.
            runCatching { tempFile.delete() }
            return RemuxResult.KeptOriginal(
                "REMUX_FAILED: ${e.message ?: e.javaClass.simpleName}",
            )
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    /** One candidate track, bound to its extractor + format. */
    private data class TrackBinding(
        val extractor: MediaExtractor,
        val index: Int,
        val format: MediaFormat,
        val track: RemuxTrack,
    )

    /** Copies one track's samples from the extractor to the muxer. */
    private fun copyTrack(
        extractor: MediaExtractor,
        extractorIndex: Int,
        format: MediaFormat,
        muxer: MediaMuxer,
        muxerIndex: Int,
        // B16 (CP-ENG-3, P2-ENG-3): the per-sample byte reporter —
        // the caller folds the bytes into its progress accumulator.
        onSampleBytes: (Long) -> Unit,
    ) {
        val maxInputSize = try {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } catch (_: Exception) {
            1024 * 1024
        }
        val buffer = ByteBuffer.allocate(maxInputSize.coerceAtLeast(1024))
        extractor.selectTrack(extractorIndex)
        try {
            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val info = MediaCodec.BufferInfo()
            while (true) {
                // B16 (CP-ENG-3, P2-ENG-3): the pause/cancel check
                // INSIDE the sample loop — a pause tapped during a
                // long remux used to be honoured only after the
                // whole remux finished. The check is before every
                // sample read, so the interruption lands within one
                // sample.
                if (isCancelled?.invoke() == true) throw RemuxInterruptedException(cancelled = true)
                if (isPaused?.invoke() == true) throw RemuxInterruptedException(cancelled = false)
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.set(0, sampleSize, extractor.sampleTime, extractor.sampleFlags)
                muxer.writeSampleData(muxerIndex, buffer, info)
                onSampleBytes(sampleSize.toLong())
                if (!extractor.advance()) break
            }
        } finally {
            runCatching { extractor.unselectTrack(extractorIndex) }
        }
    }
}
