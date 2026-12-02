package com.dreamsofts.neodm.data

import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * Phase 3.2 (T020): the Downloads list's branch / sort / filter
 * query. The list never filters in memory (FR-3.2-01) — the branch
 * is a status-set predicate and the sort is an `ORDER BY`, both in
 * the SQL. The SQL is built from enums only, never from user input:
 * the status names ride as bound args and the sort is one of four
 * fixed `ORDER BY` fragments, so there is nothing to inject.
 */
enum class DownloadSort {
    NAME,
    SIZE,
    DATE,
    STATUS,
    /**
     * Spec 025 UX-13: the manual queue order — the promotion
     * order (`priority DESC, createdAt ASC`), so a row moved up /
     * down in the list stays where the user put it. The promotion
     * query already orders this way; the list shows it only under
     * this sort (the other sorts are the SQL's own ORDER BY).
     */
    MANUAL,
}

object BranchQueryBuilder {

    /**
     * Builds the branch query. [statuses] null or empty = all rows.
     * [groupByQueue] (the Queues branch) orders by queue first so
     * the screen can group consecutive rows under section headers.
     * Sort: NAME is `fileName COLLATE NOCASE ASC`; SIZE is largest
     * first with unknown totals last (`COALESCE(totalBytes, -1)`);
     * DATE is newest first; STATUS is status name then newest first.
     */
    fun build(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        /** Spec 025 UX-13: reverse the sort's default order
         *  (NAME → Z–A, SIZE → smallest first, DATE → oldest first,
         *  STATUS → status name descending, MANUAL → lowest priority
         *  first). Default false = the long-standing order. */
        reversed: Boolean = false,
    ): SimpleSQLiteQuery {
        val ordered = statuses?.sortedBy { it.name }.orEmpty()
        val sql = StringBuilder("SELECT * FROM downloads")
        if (ordered.isNotEmpty()) {
            sql.append(" WHERE status IN (")
            sql.append(ordered.joinToString(", ") { "?" })
            sql.append(")")
        }
        sql.append(" ORDER BY ")
        if (groupByQueue) sql.append("queueId ASC, ")
        when (sort) {
            DownloadSort.NAME -> sql.append(if (reversed) "fileName COLLATE NOCASE DESC" else "fileName COLLATE NOCASE ASC")
            DownloadSort.SIZE -> sql.append(if (reversed) "COALESCE(totalBytes, -1) ASC" else "COALESCE(totalBytes, -1) DESC")
            DownloadSort.DATE -> sql.append(if (reversed) "createdAt ASC" else "createdAt DESC")
            DownloadSort.STATUS -> sql.append(if (reversed) "status DESC, createdAt ASC" else "status ASC, createdAt DESC")
            DownloadSort.MANUAL -> sql.append(if (reversed) "priority ASC, createdAt ASC" else "priority DESC, createdAt ASC")
        }
        val args = ordered.map { it.name }.toTypedArray<Any?>()
        return SimpleSQLiteQuery(sql.toString(), args)
    }

    /**
     * The same branch / sort / grouping, applied to an in-memory list
     * — the test fakes' implementation of the repository methods
     * (`InMemoryRepository`, `FakeDownloadRepository`, the detail
     * test's object). The SQL above is the source of truth (the Room
     * leg of `DownloadsListTest` pins it); this mirrors its ordering
     * so ViewModel tests see the same rows Room would return.
     */
    fun applyInMemory(
        rows: List<DownloadEntity>,
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
        reversed: Boolean = false,
    ): List<DownloadEntity> {
        val filtered = if (statuses.isNullOrEmpty()) rows
        else rows.filter { it.status in statuses }
        val comparator: Comparator<DownloadEntity> = when (sort) {
            DownloadSort.NAME -> if (reversed) compareByDescending { it.fileName.lowercase() } else compareBy { it.fileName.lowercase() }
            DownloadSort.SIZE -> if (reversed) compareBy { it.totalBytes ?: -1L } else compareByDescending { it.totalBytes ?: -1L }
            DownloadSort.DATE -> if (reversed) compareBy { it.createdAt } else compareByDescending { it.createdAt }
            DownloadSort.STATUS -> if (reversed) compareByDescending<DownloadEntity> { it.status.name }.thenBy { it.createdAt }
                else compareBy<DownloadEntity> { it.status.name }.thenByDescending { it.createdAt }
            DownloadSort.MANUAL -> if (reversed) compareBy<DownloadEntity> { it.priority }.thenBy { it.createdAt }
                else compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt }
        }
        val sorted = filtered.sortedWith(comparator)
        if (!groupByQueue) return sorted
        return sorted.sortedWith(compareBy<DownloadEntity> { it.queueId }.then(comparator))
    }
}
