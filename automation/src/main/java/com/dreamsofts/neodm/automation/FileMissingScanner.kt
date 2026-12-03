package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus

/**
 * Spec 025 §26 (`fileMissing`): the published-file scan — pure
 * logic, no Android, no Room, no engine. The caller supplies the
 * rows and a `fileExists` check (the command layer answers it from
 * `PublishedFileOps.queryPublished`); this object only decides
 * which rows change state, so it is unit-tested without MediaStore.
 *
 * Only COMPLETED rows with a `publishedUri` are checked: a row
 * still downloading has no published file yet, and a row without a
 * URI was never published. A row whose file is gone becomes
 * `fileMissing` (the list shows "file missing" + re-download, not
 * a generic error); a flagged row whose file is back is recovered
 * (the flag clears — e.g. the file was restored, or the URI was
 * re-pointed by a move). Rows already in the right state are left
 * alone, so a scan never rewrites the row for no reason.
 */
object FileMissingScanner {

    /** The ids whose `fileMissing` flag must flip, each direction. */
    data class ScanResult(
        /** Rows whose published file is gone (flag them missing). */
        val missingIds: Set<Long>,
        /** Rows flagged missing whose file exists again (clear them). */
        val recoveredIds: Set<Long>,
    )

    fun scan(
        rows: List<DownloadEntity>,
        fileExists: (uri: String) -> Boolean,
    ): ScanResult {
        val missing = mutableSetOf<Long>()
        val recovered = mutableSetOf<Long>()
        for (row in rows) {
            if (row.status != DownloadStatus.COMPLETED) continue
            val uri = row.publishedUri ?: continue
            if (fileExists(uri)) {
                if (row.fileMissing) recovered += row.id
            } else {
                if (!row.fileMissing) missing += row.id
            }
        }
        return ScanResult(missingIds = missing, recoveredIds = recovered)
    }
}
