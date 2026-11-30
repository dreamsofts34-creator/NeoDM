package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HashIndexDao
import com.dreamsofts.neodm.data.HashIndexEntity
import com.dreamsofts.neodm.runtime.PartialHashFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6.3 (T028, SC-6.3): the duplicate matrix (T007) as unit tests
 * against `HashIndexDao` + the duplicate-check use case (fake DAO +
 * fake ranged fetch). The real-harness legs live in
 * `DuplicateHarnessTest` (T029).
 *
 * Matrix coverage: 1 same URL → SAME_URL; 2 same file different name
 * → PARTIAL_HASH_MATCH; 3 different file same size → NO_MATCH; 4 same
 * name+size different bytes → SAME_NAME_SIZE cheap, then NO_MATCH on
 * the partial hash; 5 range-unsupported → SAME_NAME_SIZE, the fetcher
 * is never called; 6/7 RUNNING/QUEUED same URL → SAME_URL; 8 original
 * deleted → NO_MATCH (prune is proven in `RoomDownloadRepository`
 * tests, here the row simply is not present); 9 same bytes no range
 * different name → NO_MATCH; 10 same first/last bytes, different size
 * → NO_MATCH (the lookup is keyed on partialHash + sizeBytes); 11
 * exact match at completion → `checkExact` true; 12 empty file →
 * cheap checks only, no partial hash.
 *
 * Tests first (T028 written before T030): this file does not compile
 * until `DuplicateCheck`, `DownloadLookup`, `PartialHashFetcher` and
 * the verdict enum exist. No test execution in this chunk;
 * compile-check only, the combined Phase 6–7 gate runs the suite.
 */
class DuplicateCheckTest {

    private fun row(
        id: Long,
        url: String,
        fileName: String,
        totalBytes: Long?,
        status: DownloadStatus = DownloadStatus.COMPLETED,
        createdAt: Long = 1_000L,
    ) = DownloadEntity(
        id = id,
        url = url,
        fileName = fileName,
        totalBytes = totalBytes,
        status = status,
        partPath = "/tmp/part-$id",
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private class FakeLookup(rows: List<DownloadEntity>) : DownloadLookup {
        private val byId = rows.associateBy { it.id }
        private val all = rows
        override suspend fun byId(id: Long): DownloadEntity? = byId[id]
        override suspend fun byUrl(url: String): List<DownloadEntity> =
            all.filter { it.url == url || it.finalUrl == url }
        override suspend fun byNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity> =
            all.filter { it.fileName == fileName && it.totalBytes == totalBytes }
    }

    private class FakeHashIndexDao : HashIndexDao {
        val rows = mutableMapOf<String, HashIndexEntity>()
        override suspend fun getBySha(sha256: String): HashIndexEntity? = rows[sha256]
        override suspend fun getByPartial(partialHash: String, sizeBytes: Long): HashIndexEntity? =
            rows.values.firstOrNull { it.partialHash == partialHash && it.sizeBytes == sizeBytes }
        override suspend fun upsert(entity: HashIndexEntity) {
            rows[entity.sha256] = entity
        }
        override suspend fun prune(downloadIds: List<Long>) {
            rows.entries.removeIf { it.value.downloadId in downloadIds }
        }
        override suspend fun deleteBySha(sha256: String) {
            rows.remove(sha256)
        }
    }

    private class FakeFetcher(
        var result: ByteArray? = null,
    ) : PartialHashFetcher {
        val requested = mutableListOf<Pair<String, Long>>()
        override suspend fun fetchPartialHash(url: String, totalBytes: Long): ByteArray? {
            requested += url to totalBytes
            return result
        }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun check(
        rows: List<DownloadEntity>,
        hashRows: List<HashIndexEntity> = emptyList(),
        fetcher: PartialHashFetcher? = null,
    ): DuplicateCheck {
        val dao = FakeHashIndexDao()
        hashRows.forEach { dao.rows[it.sha256] = it }
        return DuplicateCheck(FakeLookup(rows), dao, fetcher)
    }

    @Test
    fun sameUrlWarnsBeforeAnyNetwork() = runBlocking {
        val original = row(1, "https://dl.example.com/movie.mp4", "movie.mp4", 64L * 1024 * 1024)
        val duplicateCheck = check(listOf(original))
        val cheap = duplicateCheck.checkCheap(original.url, "movie.mp4", 64L * 1024 * 1024)
        assertEquals(DuplicateVerdict.SAME_URL, cheap.verdict)
        assertEquals(original.id, cheap.original?.id)
        assertEquals(1_000L, cheap.original?.createdAt)
    }

    @Test
    fun sameFileDifferentNameMatchesOnPartialHash() = runBlocking {
        val original = row(1, "https://a.example.com/Movie.2024.mp4", "Movie.2024.mp4", 64L * 1024 * 1024)
        val partial = ByteArray(32) { (it + 1).toByte() }
        val hashRow = HashIndexEntity(
            sha256 = "aa".repeat(32),
            downloadId = original.id,
            sizeBytes = 64L * 1024 * 1024,
            partialHash = hex(partial),
        )
        val fetcher = FakeFetcher(result = partial)
        val duplicateCheck = check(listOf(original), listOf(hashRow), fetcher)
        // The cheap checks find nothing (different URL, different name).
        val cheap = duplicateCheck.checkCheap(
            "https://b.example.com/Film.mp4", "Film.mp4", 64L * 1024 * 1024,
        )
        assertEquals(DuplicateVerdict.NO_MATCH, cheap.verdict)
        // After confirm, the partial hash matches.
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/Film.mp4",
            totalBytes = 64L * 1024 * 1024,
            rangesSupported = true,
        )
        assertTrue(partialResult is DuplicateCheck.PartialResult.Match)
        assertEquals(original.id, (partialResult as DuplicateCheck.PartialResult.Match).original.id)
        assertEquals(listOf("https://b.example.com/Film.mp4" to 64L * 1024 * 1024), fetcher.requested)
    }

    @Test
    fun differentFileSameSizeDoesNotWarn() = runBlocking {
        val original = row(1, "https://a.example.com/a.bin", "a.bin", 64L * 1024 * 1024)
        val partial = ByteArray(32) { (it + 1).toByte() }
        val hashRow = HashIndexEntity(
            sha256 = "bb".repeat(32),
            downloadId = original.id,
            sizeBytes = 64L * 1024 * 1024,
            partialHash = hex(partial),
        )
        // A different file yields a different partial hash.
        val fetcher = FakeFetcher(result = ByteArray(32) { (it + 9).toByte() })
        val duplicateCheck = check(listOf(original), listOf(hashRow), fetcher)
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/b.bin",
            totalBytes = 64L * 1024 * 1024,
            rangesSupported = true,
        )
        assertEquals(DuplicateCheck.PartialResult.NoMatch, partialResult)
    }

    @Test
    fun sameNameAndSizeWarnsCheapThenClearsOnPartialHash() = runBlocking {
        val original = row(1, "https://a.example.com/data.bin", "data.bin", 10L * 1024 * 1024)
        val partial = ByteArray(32) { (it + 1).toByte() }
        val hashRow = HashIndexEntity(
            sha256 = "cc".repeat(32),
            downloadId = original.id,
            sizeBytes = 10L * 1024 * 1024,
            partialHash = hex(partial),
        )
        val fetcher = FakeFetcher(result = ByteArray(32) { (it + 9).toByte() })
        val duplicateCheck = check(listOf(original), listOf(hashRow), fetcher)
        val cheap = duplicateCheck.checkCheap(
            "https://b.example.com/data.bin", "data.bin", 10L * 1024 * 1024,
        )
        assertEquals(DuplicateVerdict.SAME_NAME_SIZE, cheap.verdict)
        assertEquals(original.id, cheap.original?.id)
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/data.bin",
            totalBytes = 10L * 1024 * 1024,
            rangesSupported = true,
        )
        assertEquals(DuplicateCheck.PartialResult.NoMatch, partialResult)
    }

    @Test
    fun rangeUnsupportedFallsBackToSizeAndNameOnly() = runBlocking {
        val original = row(1, "https://a.example.com/data.bin", "data.bin", 10L * 1024 * 1024)
        val fetcher = FakeFetcher(result = ByteArray(32) { 1 })
        val duplicateCheck = check(listOf(original), fetcher = fetcher)
        val cheap = duplicateCheck.checkCheap(
            "https://b.example.com/data.bin", "data.bin", 10L * 1024 * 1024,
        )
        assertEquals(DuplicateVerdict.SAME_NAME_SIZE, cheap.verdict)
        // The probe already proved ranges unsupported: the partial stage
        // must not attempt any ranged request at all.
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/data.bin",
            totalBytes = 10L * 1024 * 1024,
            rangesSupported = false,
        )
        assertEquals(DuplicateCheck.PartialResult.NotSupported, partialResult)
        assertTrue("no ranged request attempted", fetcher.requested.isEmpty())
    }

    @Test
    fun runningAndQueuedSameUrlWarn() = runBlocking {
        val running = row(1, "https://dl.example.com/x.mp4", "x.mp4", 100L, DownloadStatus.RUNNING)
        val queued = row(2, "https://dl.example.com/y.mp4", "y.mp4", 100L, DownloadStatus.QUEUED)
        val duplicateCheck = check(listOf(running, queued))
        assertEquals(
            DuplicateVerdict.SAME_URL,
            duplicateCheck.checkCheap(running.url, "x.mp4", 100L).verdict,
        )
        assertEquals(
            DuplicateVerdict.SAME_URL,
            duplicateCheck.checkCheap(queued.url, "y.mp4", 100L).verdict,
        )
    }

    @Test
    fun deletedOriginalDoesNotWarn() = runBlocking {
        // The row (and its hash row, pruned on delete) is simply gone.
        val duplicateCheck = check(emptyList())
        val cheap = duplicateCheck.checkCheap(
            "https://dl.example.com/movie.mp4", "movie.mp4", 64L * 1024 * 1024,
        )
        assertEquals(DuplicateVerdict.NO_MATCH, cheap.verdict)
        assertNull(cheap.original)
    }

    @Test
    fun sameBytesNoRangeDifferentNameDoesNotWarn() = runBlocking {
        val original = row(1, "https://a.example.com/a.bin", "a.bin", 10L * 1024 * 1024)
        val fetcher = FakeFetcher(result = ByteArray(32) { 1 })
        val duplicateCheck = check(listOf(original), fetcher = fetcher)
        // Different name, no range support: the cheap checks find
        // nothing and the partial stage never runs.
        val cheap = duplicateCheck.checkCheap(
            "https://b.example.com/b.bin", "b.bin", 10L * 1024 * 1024,
        )
        assertEquals(DuplicateVerdict.NO_MATCH, cheap.verdict)
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/b.bin",
            totalBytes = 10L * 1024 * 1024,
            rangesSupported = false,
        )
        assertEquals(DuplicateCheck.PartialResult.NotSupported, partialResult)
        assertTrue(fetcher.requested.isEmpty())
    }

    @Test
    fun sameFirstLastBytesDifferentSizeDoesNotWarn() = runBlocking {
        val original = row(1, "https://a.example.com/a.bin", "a.bin", 10L * 1024 * 1024)
        val partial = ByteArray(32) { (it + 1).toByte() }
        val hashRow = HashIndexEntity(
            sha256 = "dd".repeat(32),
            downloadId = original.id,
            sizeBytes = 10L * 1024 * 1024,
            partialHash = hex(partial),
        )
        // Same first/last 64 KiB, but a different total size: the
        // lookup is keyed on (partialHash, sizeBytes), so no match.
        val fetcher = FakeFetcher(result = partial)
        val duplicateCheck = check(listOf(original), listOf(hashRow), fetcher)
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/b.bin",
            totalBytes = 11L * 1024 * 1024,
            rangesSupported = true,
        )
        assertEquals(DuplicateCheck.PartialResult.NoMatch, partialResult)
    }

    @Test
    fun exactMatchAtCompletion() = runBlocking {
        val original = row(1, "https://a.example.com/a.bin", "a.bin", 10L * 1024 * 1024)
        val sha = "ee".repeat(32)
        val hashRow = HashIndexEntity(
            sha256 = sha,
            downloadId = original.id,
            sizeBytes = 10L * 1024 * 1024,
            partialHash = "ff".repeat(32),
        )
        val duplicateCheck = check(listOf(original), listOf(hashRow))
        assertTrue(duplicateCheck.checkExact(sha, excludeDownloadId = 2L))
        assertFalse("the row itself is not its own duplicate", duplicateCheck.checkExact(sha, excludeDownloadId = 1L))
        assertFalse(duplicateCheck.checkExact("00".repeat(32), excludeDownloadId = 2L))
    }

    @Test
    fun emptyFileUsesCheapChecksOnly() = runBlocking {
        val original = row(1, "https://a.example.com/empty.bin", "empty.bin", 0L)
        val fetcher = FakeFetcher(result = ByteArray(32) { 1 })
        val duplicateCheck = check(listOf(original), fetcher = fetcher)
        // Same URL still warns (cheap check); a different URL does not,
        // and no partial hash is ever computed for zero bytes.
        assertEquals(
            DuplicateVerdict.SAME_URL,
            duplicateCheck.checkCheap(original.url, "empty.bin", 0L).verdict,
        )
        assertEquals(
            DuplicateVerdict.NO_MATCH,
            duplicateCheck.checkCheap("https://b.example.com/empty.bin", "empty.bin", 0L).verdict,
        )
        val partialResult = duplicateCheck.checkPartialHash(
            url = "https://b.example.com/empty.bin",
            totalBytes = 0L,
            rangesSupported = true,
        )
        assertEquals(DuplicateCheck.PartialResult.NotSupported, partialResult)
        assertTrue(fetcher.requested.isEmpty())
    }

    @Test
    fun unknownSizeUsesCheapUrlCheckOnly() = runBlocking {
        val original = row(1, "https://a.example.com/a.bin", "a.bin", null)
        val duplicateCheck = check(listOf(original))
        assertEquals(
            DuplicateVerdict.SAME_URL,
            duplicateCheck.checkCheap(original.url, "a.bin", null).verdict,
        )
        // No size, no name+size match, no partial hash.
        assertEquals(
            DuplicateVerdict.NO_MATCH,
            duplicateCheck.checkCheap("https://b.example.com/a.bin", "a.bin", null).verdict,
        )
        assertEquals(
            DuplicateCheck.PartialResult.NotSupported,
            duplicateCheck.checkPartialHash(
                url = "https://b.example.com/a.bin",
                totalBytes = null,
                rangesSupported = true,
            ),
        )
    }
}
