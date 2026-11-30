package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HashIndexDao
import com.dreamsofts.neodm.data.HashIndexEntity
import com.dreamsofts.neodm.network.DownloadHttpClient
import com.dreamsofts.neodm.network.OkHttpPartialHashFetcher
import com.dreamsofts.neodm.network.OkHttpProbeClient
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 6.3 (T029, SC-6.3): the duplicate matrix against the REAL
 * harness — the partial-hash fetcher's real HTTP behaviour (206 vs
 * 200, byte-exactness against the deterministic file, no ranged
 * request on a range-unsupported server).
 *
 * The expected partial hash is computed INDEPENDENTLY from the
 * harness's deterministic content rule (byte at offset `i` is
 * `(i and 0xFF)` — `DeterministicBytes.byteAt`), never from the
 * fetcher's own output, so the byte-exactness leg is not circular.
 *
 * Honest limitation, recorded here: the "different file, same size →
 * NO_MATCH" matrix leg is NOT provable against this harness — the
 * only same-size different-bytes scenario (`corrupted-byte`) flips
 * one byte at `size / 2`, outside the first/last-64 KiB sampling
 * window, so its partial hash correctly EQUALS the true file's (the
 * partial hash samples only the file's ends by design). The NO_MATCH
 * logic itself is proven in `DuplicateCheckTest` with a fake fetcher.
 * This file asserts the equality, documenting the sampling window.
 *
 * Needs the real harness (`NEODM_HARNESS_BASE_URL` +
 * `NEODM_HARNESS_FILE_SIZE=67108864`); skipped otherwise. Written
 * now; executed in the combined Phase 6–7 gate.
 */
class DuplicateHarnessTest {

    private lateinit var server: ScenarioServer
    private lateinit var kit: EngineTestKit
    private lateinit var fetcher: OkHttpPartialHashFetcher

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        kit = EngineTestKit(server)
        fetcher = OkHttpPartialHashFetcher(DownloadHttpClient.create())
    }

    @After
    fun tearDown() {
        kit.close()
        server.close()
    }

    private fun requireRealHarness(): RealHarness {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    /** SHA-256(first 64 KiB ‖ last 64 KiB) of the deterministic file. */
    private fun expectedPartialHash(size: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val first = ByteArray(65_536) { i -> (i and 0xFF).toByte() }
        digest.update(first)
        val last = ByteArray(65_536) { i -> ((size - 65_536 + i) and 0xFF).toByte() }
        digest.update(last)
        return digest.digest()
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

    /** The kit's in-memory repository, read through the lookup seam. */
    private inner class RepositoryLookup : DownloadLookup {
        override suspend fun byId(id: Long): DownloadEntity? = kit.repository.get(id)
        override suspend fun byUrl(url: String): List<DownloadEntity> =
            kit.repository.observeAll().first().filter { it.url == url || it.finalUrl == url }
        override suspend fun byNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity> =
            kit.repository.observeAll().first()
                .filter { it.fileName == fileName && it.totalBytes == totalBytes }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun completedRow(id: Long, url: String, fileName: String, totalBytes: Long, createdAt: Long = 1_000L) =
        DownloadEntity(
            id = id,
            url = url,
            fileName = fileName,
            totalBytes = totalBytes,
            status = DownloadStatus.COMPLETED,
            partPath = "/tmp/part-$id",
            createdAt = createdAt,
            updatedAt = createdAt,
        )

    @Test
    fun sameFileDifferentNameMatchesOnPartialHash() = runBlocking {
        requireRealHarness()
        val size = server.fileSize()
        val rangeOkUrl = server.url("range-ok")
        val slowRangeUrl = server.url("slow-range")
        val original = completedRow(1, rangeOkUrl, "Movie.2024.mp4", size)
        kit.repository.insert(original)
        val dao = FakeHashIndexDao()
        val expected = expectedPartialHash(size)
        dao.upsert(
            HashIndexEntity(
                sha256 = "aa".repeat(32),
                downloadId = original.id,
                sizeBytes = size,
                partialHash = hex(expected),
            ),
        )
        val duplicateCheck = DuplicateCheck(RepositoryLookup(), dao, fetcher)
        withTimeout(60_000) {
            // Byte-exactness, independently expected: the fetcher's two
            // ranged reads of the deterministic file.
            val fetched = fetcher.fetchPartialHash(rangeOkUrl, size)
            assertTrue("fetcher must return bytes for a range-ok server", fetched != null)
            assertEquals(hex(expected), hex(fetched!!))
            // A different URL serving the same bytes matches, with the
            // original download's date on the warning.
            val result = duplicateCheck.checkPartialHash(
                url = slowRangeUrl,
                totalBytes = size,
                rangesSupported = true,
            )
            assertTrue(result is DuplicateCheck.PartialResult.Match)
            val match = result as DuplicateCheck.PartialResult.Match
            assertEquals(original.id, match.original.id)
            assertEquals(1_000L, match.original.createdAt)
        }
    }

    @Test
    fun sameUrlWarnsBeforeAnyNetwork() = runBlocking {
        requireRealHarness()
        val size = server.fileSize()
        val url = server.url("range-ok")
        val original = completedRow(1, url, "Movie.2024.mp4", size)
        kit.repository.insert(original)
        val duplicateCheck = DuplicateCheck(RepositoryLookup(), FakeHashIndexDao(), fetcher)
        val cheap = duplicateCheck.checkCheap(url, "Movie.2024.mp4", size)
        assertEquals(DuplicateVerdict.SAME_URL, cheap.verdict)
        assertEquals(original.id, cheap.original?.id)
    }

    @Test
    fun rangeUnsupportedServerAttemptsNoRangedRequest() = runBlocking {
        requireRealHarness()
        val size = server.fileSize()
        val noRangeUrl = server.url("no-range")
        // The original lives at a DIFFERENT URL (range-ok) with the
        // same name+size: the cheap check must exercise the name+size
        // fallback, not the URL leg (seeding the same URL made it
        // SAME_URL by construction — portal diagnostic 2b).
        val original = completedRow(1, server.url("range-ok"), "data.bin", size)
        kit.repository.insert(original)
        val dao = FakeHashIndexDao()
        val duplicateCheck = DuplicateCheck(RepositoryLookup(), dao, fetcher)
        // The real probe proves ranges unsupported (200, no 206).
        val probe = OkHttpProbeClient(DownloadHttpClient.create()).probe(noRangeUrl)
        assertFalse("no-range must not report range support", probe.rangeSupported)
        // The cheap check still warns on name+size (the fallback).
        val cheap = duplicateCheck.checkCheap(noRangeUrl, "data.bin", size)
        assertEquals(DuplicateVerdict.SAME_NAME_SIZE, cheap.verdict)
        // The partial stage must not attempt any ranged request: the
        // harness request log grows by zero entries with a Range header.
        val before = server.log().filter { it.path.contains("no-range") && it.range != null }
        val result = duplicateCheck.checkPartialHash(
            url = noRangeUrl,
            totalBytes = size,
            rangesSupported = probe.rangeSupported,
        )
        assertEquals(DuplicateCheck.PartialResult.NotSupported, result)
        val after = server.log().filter { it.path.contains("no-range") && it.range != null }
        assertEquals("no ranged request attempted after the probe", before.size, after.size)
    }

    @Test
    fun midFileByteFlipIsInvisibleToThePartialHash() = runBlocking {
        // Documents the sampling window: `corrupted-byte` flips one
        // byte at size/2 — outside the first/last 64 KiB — so its
        // partial hash equals the true file's. The partial hash is a
        // pre-add signal, never a verification hash.
        requireRealHarness()
        val size = server.fileSize()
        val expected = expectedPartialHash(size)
        withTimeout(60_000) {
            val corrupted = fetcher.fetchPartialHash(server.url("corrupted-byte"), size)
            assertTrue(corrupted != null)
            assertEquals(hex(expected), hex(corrupted!!))
        }
    }
}
