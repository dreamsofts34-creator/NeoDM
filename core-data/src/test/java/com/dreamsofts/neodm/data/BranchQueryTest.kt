package com.dreamsofts.neodm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Branch-query tests (spec 025 Batch G1, UX-13): the MANUAL sort
 * + the reversed direction — SQL text and the in-memory mirror
 * agree. Pure JVM.
 */
class BranchQueryTest {

    private fun row(id: Long, name: String, priority: Int, createdAt: Long, totalBytes: Long? = null) =
        DownloadEntity(
            id = id,
            url = "https://example.com/$name",
            fileName = name,
            partPath = "/tmp/$name.part",
            createdAt = createdAt,
            updatedAt = createdAt,
            priority = priority,
            totalBytes = totalBytes,
        )

    @Test
    fun manualSortOrdersByPriorityThenOldestFirst() {
        val rows = listOf(
            row(1, "a.zip", priority = 0, createdAt = 300L),
            row(2, "b.zip", priority = 5, createdAt = 100L),
            row(3, "c.zip", priority = 5, createdAt = 200L),
        )
        val ordered = BranchQueryBuilder.applyInMemory(rows, null, DownloadSort.MANUAL, false)
        assertEquals(listOf(2L, 3L, 1L), ordered.map { it.id })
    }

    @Test
    fun manualSortReversedOrdersByLowestPriorityFirst() {
        val rows = listOf(
            row(1, "a.zip", priority = 0, createdAt = 300L),
            row(2, "b.zip", priority = 5, createdAt = 100L),
        )
        val ordered = BranchQueryBuilder.applyInMemory(rows, null, DownloadSort.MANUAL, false, reversed = true)
        assertEquals(listOf(1L, 2L), ordered.map { it.id })
    }

    @Test
    fun sqlCarriesManualOrderBy() {
        val query = BranchQueryBuilder.build(null, DownloadSort.MANUAL, false)
        assertTrue(query.sql.contains("priority DESC, createdAt ASC"))
        val reversed = BranchQueryBuilder.build(null, DownloadSort.MANUAL, false, reversed = true)
        assertTrue(reversed.sql.contains("priority ASC, createdAt ASC"))
    }

    @Test
    fun sqlReversedFlipsEachSort() {
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.NAME, false, reversed = true).sql.contains("fileName COLLATE NOCASE DESC"))
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.SIZE, false, reversed = true).sql.contains("COALESCE(totalBytes, -1) ASC"))
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.DATE, false, reversed = true).sql.contains("createdAt ASC"))
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.STATUS, false, reversed = true).sql.contains("status DESC, createdAt ASC"))
    }

    @Test
    fun sqlDefaultsUnchanged() {
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.NAME, false).sql.contains("fileName COLLATE NOCASE ASC"))
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.DATE, false).sql.contains("createdAt DESC"))
        assertTrue(BranchQueryBuilder.build(null, DownloadSort.STATUS, false).sql.contains("status ASC, createdAt DESC"))
    }

    @Test
    fun inMemoryReversedMatchesSqlDirection() {
        val rows = listOf(
            row(1, "a.zip", priority = 0, createdAt = 100L),
            row(2, "b.zip", priority = 0, createdAt = 300L),
            row(3, "c.zip", priority = 0, createdAt = 200L),
        )
        val newestFirst = BranchQueryBuilder.applyInMemory(rows, null, DownloadSort.DATE, false)
        assertEquals(listOf(2L, 3L, 1L), newestFirst.map { it.id })
        val oldestFirst = BranchQueryBuilder.applyInMemory(rows, null, DownloadSort.DATE, false, reversed = true)
        assertEquals(listOf(1L, 3L, 2L), oldestFirst.map { it.id })
    }
}
