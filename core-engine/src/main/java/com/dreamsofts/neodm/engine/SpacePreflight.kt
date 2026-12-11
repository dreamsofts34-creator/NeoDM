package com.dreamsofts.neodm.engine

import java.io.File

/**
 * Free-space preflight (T030, FR-018, research Decision 10).
 *
 * Before writing, the engine runs [check]: required = file size + publish
 * copy (≈ 2× the file) when the size is known; unknown-length downloads
 * skip the size-based preflight (the size cannot be computed) and a
 * disk-full mid-download pauses with `OUT_OF_SPACE` instead of failing.
 * There is deliberately NO on-disk reservation: the B-7 (2026-12-08)
 * 2× `reserve()` grew the `.part` file itself to 2× the file size, so
 * `partFile.length()` read 2× totalBytes from the first pause on
 * (build 14 phone verdict, Bug 2) — the part length must equal the
 * downloaded bytes. The publish-time re-check in publishStep is the
 * backstop for space vanishing mid-transfer.
 *
 * "Disk-full" here means local device ENOSPC only — it is distinct from a
 * server 507 Insufficient Storage response, which is a never-retry FAILED
 * per FR-031 (the harness `disk-full` scenario simulates the server side).
 */
sealed interface PreflightResult {
    data object Ok : PreflightResult
    data class Insufficient(val requiredBytes: Long, val availableBytes: Long) : PreflightResult
    /** Unknown length: size-based preflight skipped. */
    data object UnknownLength : PreflightResult
}

interface SpacePreflight {
    fun check(partDir: File, totalBytes: Long?): PreflightResult
    /**
     * Phase 2.12 (T091, contracts §8.7): free bytes under [partDir],
     * for the disk-full auto-resume margin check. A plain read of the
     * filesystem's available space — no reservation, no side effect.
     */
    fun availableBytes(partDir: File): Long
}

/** Android implementation: `StatFs` free-space reads only. */
class AndroidSpacePreflight : SpacePreflight {

    override fun check(partDir: File, totalBytes: Long?): PreflightResult {
        if (totalBytes == null) return PreflightResult.UnknownLength
        val required = totalBytes.timesTwoSaturating()
        // CI-fix-32 (F09 P0): StatFs throws IllegalArgumentException
        // when the directory does not exist — and the engine's parts/
        // dir is only created by SegmentWriter.open(), which runs AFTER
        // this preflight. A fresh install therefore failed every worker
        // with WORKER_FAILED before any byte moved (E2E run 6: probe
        // 206, no Started: line, no transfer log). Create the dir
        // first; if stat still fails, fail OPEN — the writer surfaces
        // real I/O errors as PART_OPEN_FAILED.
        val available = availableBytesOrNull(partDir)
            ?: return PreflightResult.UnknownLength
        return if (available >= required) PreflightResult.Ok
        else PreflightResult.Insufficient(required, available)
    }

    override fun availableBytes(partDir: File): Long =
        availableBytesOrNull(partDir) ?: Long.MAX_VALUE

    private fun availableBytesOrNull(partDir: File): Long? {
        return try {
            partDir.mkdirs()
            android.os.StatFs(partDir.path).availableBytes
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun Long.timesTwoSaturating(): Long =
        if (this > Long.MAX_VALUE / 2) Long.MAX_VALUE else this * 2
}
