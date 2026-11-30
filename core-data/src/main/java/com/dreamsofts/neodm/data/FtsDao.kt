package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * History filters (Phase 3.10, FR-3.10-01/03, T071): the screen's
 * filter state + the one composed query that applies them. All
 * filters apply in SQL (never in memory over a page), so paging
 * stays correct: the MATCH, the tag join, and every range filter
 * are one query with bound arguments.
 */
data class HistoryFilter(
    val query: String = "",
    /** File extension, e.g. "pdf" — matched as `%.pdf`. */
    val type: String? = null,
    /** Host substring, matched inside the URL. */
    val site: String? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val minBytes: Long? = null,
    val maxBytes: Long? = null,
    val statuses: Set<DownloadStatus>? = null,
    /** Tag (lower-cased as stored). */
    val tag: String? = null,
) {
    companion object {
        const val PAGE_SIZE: Int = 50
    }

    /** The composed search query for [page] (0-based). */
    fun toQuery(page: Int): SupportSQLiteQuery {
        val sql = StringBuilder("SELECT d.* FROM downloads d ")
        val args = mutableListOf<Any>()
        if (tag != null) {
            sql.append("JOIN download_tags t ON d.id = t.downloadId ")
        }
        sql.append("WHERE 1=1 ")
        // Phase 3.13 (T093, FR-3.13-09): incognito rows never appear
        // in history or search — every history query filters them out.
        // The live list and the engine's own queries are untouched:
        // an incognito download still downloads, it only hides here.
        sql.append("AND d.incognito = 0 ")
        val match = FtsQuery.toMatchQuery(query)
        if (match.isNotEmpty()) {
            sql.append("AND d.id IN (SELECT docid FROM downloads_fts WHERE downloads_fts MATCH ?) ")
            args += match
        }
        if (type != null) {
            sql.append("AND d.fileName LIKE ? ")
            args += "%.${type.trimStart('.')}"
        }
        if (site != null) {
            sql.append("AND d.url LIKE ? ")
            args += "%$site%"
        }
        if (fromMs != null) {
            sql.append("AND d.createdAt >= ? ")
            args += fromMs
        }
        if (toMs != null) {
            sql.append("AND d.createdAt <= ? ")
            args += toMs
        }
        if (minBytes != null) {
            sql.append("AND COALESCE(d.totalBytes, d.downloadedBytes) >= ? ")
            args += minBytes
        }
        if (maxBytes != null) {
            sql.append("AND COALESCE(d.totalBytes, d.downloadedBytes) <= ? ")
            args += maxBytes
        }
        if (!statuses.isNullOrEmpty()) {
            val placeholders = statuses.joinToString(", ") { "?" }
            sql.append("AND d.status IN ($placeholders) ")
            args.addAll(statuses.map { it.name })
        }
        if (tag != null) {
            sql.append("AND t.tag = ? ")
            args += tag.lowercase()
        }
        sql.append("ORDER BY d.updatedAt DESC LIMIT ? OFFSET ?")
        args += PAGE_SIZE
        args += page * PAGE_SIZE
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }
}

/**
 * Full-text search DAO (Phase 3.10, FR-3.10-02, contracts §10.1/10.2, T070).
 *
 * The `downloads_fts` FTS4 index (external content over `downloads`,
 * columns `fileName` + `url`) is kept in sync by Room's sync triggers
 * on every insert/update/delete. The index is never a second source of
 * truth: every search joins back to the `downloads` row before
 * display, and [rebuild] re-derives the whole index from the truth
 * on demand. Results are paged (LIMIT/OFFSET) — no full-table load
 * on a low-end device.
 */
@Dao
interface FtsDao {

    /**
     * FTS search: [matchQuery] is a MATCH expression built by
     * [FtsQuery.toMatchQuery] (prefix terms). Results are the full
     * `downloads` rows, newest first, paged.
     */
    @Query(
        "SELECT d.* FROM downloads d " +
            "JOIN downloads_fts ON d.id = downloads_fts.docid " +
            "WHERE downloads_fts MATCH :matchQuery AND d.incognito = 0 " +
            "ORDER BY d.updatedAt DESC LIMIT :limit OFFSET :offset",
    )
    suspend fun search(matchQuery: String, limit: Int, offset: Int): List<DownloadEntity>

    @Query(
        "SELECT COUNT(*) FROM downloads d " +
            "JOIN downloads_fts ON d.id = downloads_fts.docid " +
            "WHERE downloads_fts MATCH :matchQuery AND d.incognito = 0",
    )
    suspend fun searchCount(matchQuery: String): Int

    /** Tag filter (FR-3.10-03): exactly the rows carrying [tag]. */
    @Query(
        "SELECT d.* FROM downloads d " +
            "JOIN download_tags t ON d.id = t.downloadId " +
            "WHERE t.tag = :tag AND d.incognito = 0 " +
            "ORDER BY d.updatedAt DESC LIMIT :limit OFFSET :offset",
    )
    suspend fun byTag(tag: String, limit: Int, offset: Int): List<DownloadEntity>

    /** All tags in use (for the filter chips), lower-cased as stored. */
    @Query(
        "SELECT DISTINCT t.tag FROM download_tags t " +
            "JOIN downloads d ON d.id = t.downloadId " +
            "WHERE d.incognito = 0 ORDER BY t.tag ASC",
    )
    suspend fun allTags(): List<String>

    /** Rebuilds the whole index from the truth (contracts §10.1). */
    @Query("INSERT INTO downloads_fts(downloads_fts) VALUES('rebuild')")
    suspend fun rebuild()

    /** Index row count — the rebuild check compares it with the truth. */
    @Query("SELECT COUNT(*) FROM downloads_fts")
    suspend fun ftsCount(): Int

    /**
     * Filtered history search (FR-3.10-01/03): the composed query
     * from [HistoryFilter.toQuery] — FTS + tag + every range filter in
     * one paged query, joined back to the `downloads` rows.
     */
    @RawQuery(observedEntities = [DownloadEntity::class])
    suspend fun searchFiltered(query: SupportSQLiteQuery): List<DownloadEntity>
}

/**
 * Builds a safe FTS4 MATCH expression from raw user input (T070):
 * each whitespace-separated token becomes a quoted prefix term
 * (`"report"*`), joined with AND semantics. Quotes and `*` in the
 * input are stripped, so a hostile query can never break the MATCH
 * syntax or match everything. Empty input yields "" (the caller
 * lists all rows instead of searching).
 */
object FtsQuery {
    fun toMatchQuery(input: String): String {
        val tokens = input.trim().split(Regex("\\s+"))
            .map { it.replace(Regex("[\"*]"), "") }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { "\"$it\"*" }
    }
}
