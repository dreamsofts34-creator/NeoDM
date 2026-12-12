package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PromotionSnapshot
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.DownloadEvent
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.ProxyOverride
import com.dreamsofts.neodm.engine.PublishedFileOps
import com.dreamsofts.neodm.engine.PublishedInfo
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3 (T006, contracts §8): `DownloadCommands` is the single write
 * path — the tests pin its contract, not the engine's: no settings
 * access (there is no settings object here at all — the test would not
 * compile if one were added), unknown ids no-op, `remove` pauses first
 * and deletes files only on explicit instruction, `startQueue` resumes
 * the snapshot's QUEUED rows in order, `stopQueue` pauses only the
 * active rows of that queue.
 */
class DownloadCommandsTest {

    private fun row(id: Long, status: DownloadStatus, queueId: Long? = null) =
        DownloadEntity(
            id = id,
            url = "https://127.0.0.1/$id.bin",
            fileName = "$id.bin",
            partPath = "/tmp/$id.part",
            status = status,
            queueId = queueId,
            createdAt = 1000,
            updatedAt = 1000,
        )

    @Test
    fun `probe delegates to the engine and creates no row`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val result = commands.probe("https://127.0.0.1/file.bin")
        assertEquals("https://127.0.0.1/file.bin", result.finalUrl)
        assertEquals(1024L, result.totalBytes)
        assertTrue(engine.probed.isNotEmpty())
        assertTrue(repo.rows.isEmpty())
    }

    @Test
    fun `add enqueues the request and returns the engine id`() = runTest {
        val engine = FakeDownloadEngine()
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        val id = commands.add(EnqueueRequest(url = "https://127.0.0.1/a.bin", startNow = false))
        assertEquals(1L, id)
        assertEquals(1, engine.enqueued.size)
        assertEquals(false, engine.enqueued[0].startNow)
    }

    @Test
    fun `remove on an unknown id is a no-op`() = runTest {
        val engine = FakeDownloadEngine()
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        commands.remove(999L)
        commands.remove(999L, deleteFiles = true)
        assertTrue(engine.paused.isEmpty())
        assertTrue(engine.cancelled.isEmpty())
    }

    @Test
    fun `remove pauses first, cancels, deletes the row, and keeps files by default`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val deletedUris = mutableListOf<String>()
        val commands = DefaultDownloadCommands(engine, repo, deletePublishedFile = { uri -> deletedUris += uri })
        val id = repo.insert(
            row(0, DownloadStatus.RUNNING).copy(publishedUri = "content://media/1"),
        )
        commands.remove(id)
        assertEquals(listOf(id), engine.paused)
        assertEquals(listOf(id), engine.cancelled)
        assertNull(repo.get(id))
        assertTrue(deletedUris.isEmpty())
    }

    @Test
    fun `remove with deleteFiles deletes the published file`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val deletedUris = mutableListOf<String>()
        val commands = DefaultDownloadCommands(engine, repo, deletePublishedFile = { uri -> deletedUris += uri })
        val id = repo.insert(
            row(0, DownloadStatus.COMPLETED).copy(publishedUri = "content://media/7"),
        )
        commands.remove(id, deleteFiles = true)
        assertEquals(listOf("content://media/7"), deletedUris)
        assertNull(repo.get(id))
    }

    @Test
    fun `remove deletes the row's session-cookie alias from the credential store`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val store = InMemoryCredentialStore()
        val alias = "browser-cookie-00000000-0000-0000-0000-000000000001"
        store.store(CredentialRef(alias), "session=abc123".toCharArray())
        val commands = DefaultDownloadCommands(engine, repo, credentialStore = store)
        val id = repo.insert(row(0, DownloadStatus.COMPLETED).copy(cookieRef = alias))
        assertArrayEquals(
            "the alias resolves before the remove",
            "session=abc123".toCharArray(),
            store.resolve(CredentialRef(alias)),
        )
        commands.remove(id)
        assertNull(repo.get(id))
        assertNull("the alias must die with the row", store.resolve(CredentialRef(alias)))
    }

    @Test
    fun `remove with no cookie alias leaves other aliases alone`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val store = InMemoryCredentialStore()
        val otherAlias = "browser-cookie-00000000-0000-0000-0000-000000000002"
        store.store(CredentialRef(otherAlias), "session=other".toCharArray())
        val commands = DefaultDownloadCommands(engine, repo, credentialStore = store)
        val id = repo.insert(row(0, DownloadStatus.COMPLETED))
        commands.remove(id)
        assertNull(repo.get(id))
        assertArrayEquals(
            "an unrelated row's alias survives",
            "session=other".toCharArray(),
            store.resolve(CredentialRef(otherAlias)),
        )
    }

    @Test
    fun `remove without a store still deletes the row`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val id = repo.insert(
            row(0, DownloadStatus.COMPLETED)
                .copy(cookieRef = "browser-cookie-00000000-0000-0000-0000-000000000003"),
        )
        commands.remove(id)
        assertNull(repo.get(id))
    }

    @Test
    fun `removeFinished deletes the cookie aliases of the finished rows`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val store = InMemoryCredentialStore()
        val finishedAlias = "browser-cookie-00000000-0000-0000-0000-000000000004"
        val runningAlias = "browser-cookie-00000000-0000-0000-0000-000000000005"
        store.store(CredentialRef(finishedAlias), "session=done".toCharArray())
        store.store(CredentialRef(runningAlias), "session=live".toCharArray())
        val commands = DefaultDownloadCommands(engine, repo, credentialStore = store)
        repo.insert(row(0, DownloadStatus.COMPLETED).copy(cookieRef = finishedAlias))
        repo.insert(row(0, DownloadStatus.RUNNING).copy(cookieRef = runningAlias))
        commands.removeFinished()
        assertNull("the finished row's alias is gone", store.resolve(CredentialRef(finishedAlias)))
        assertArrayEquals(
            "the running row (and its alias) survives",
            "session=live".toCharArray(),
            store.resolve(CredentialRef(runningAlias)),
        )
    }

    @Test
    fun `startQueue resumes the snapshot QUEUED rows in order`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.RUNNING, queueId = 5L))
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 6L))
        val commands = DefaultDownloadCommands(engine, repo)
        commands.startQueue(5L)
        // Only queue 5's QUEUED rows, in id order; the RUNNING row and
        // queue 6's row are untouched.
        assertEquals(listOf(1L, 2L), engine.resumed)
    }

    @Test
    fun `stopQueue pauses only the active rows of that queue`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        repo.insert(row(0, DownloadStatus.RUNNING, queueId = 5L))
        repo.insert(row(0, DownloadStatus.RETRY_WAIT, queueId = 5L))
        repo.insert(row(0, DownloadStatus.WAITING_NETWORK, queueId = 5L))
        repo.insert(row(0, DownloadStatus.PAUSED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.QUEUED, queueId = 5L))
        repo.insert(row(0, DownloadStatus.RUNNING, queueId = 6L))
        val commands = DefaultDownloadCommands(engine, repo)
        commands.stopQueue(5L)
        assertEquals(listOf(1L, 2L, 3L), engine.paused)
    }

    @Test
    fun `list returns the engine summaries`() = runTest {
        val engine = FakeDownloadEngine()
        engine.summaries.value = listOf(
            DownloadSummary(1L, "a.bin", DownloadStatus.RUNNING, 10, 100),
        )
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        val listed = commands.list().first()
        assertEquals(1, listed.size)
        assertEquals("a.bin", listed[0].fileName)
    }

    // ---- Spec 025 UX-15: the per-download scheduler ----

    @Test
    fun `schedule set get and clear round-trip through the repository`() = runTest {
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), FakeDownloadRepository())
        val schedule = DownloadScheduleEntity(
            downloadId = 7,
            enabled = true,
            startMinutes = 60,
            stopMinutes = 120,
            wifi = true,
        )
        assertNull(commands.getSchedule(7))
        commands.setSchedule(schedule)
        val stored = commands.getSchedule(7)
        assertNotNull(stored)
        assertEquals(schedule.downloadId, stored!!.downloadId)
        assertEquals(schedule.enabled, stored.enabled)
        assertEquals(schedule.startMinutes, stored.startMinutes)
        assertEquals(schedule.stopMinutes, stored.stopMinutes)
        assertEquals(schedule.wifi, stored.wifi)
        assertTrue(stored.updatedAt > 0)
        assertEquals(listOf(7L), commands.observeSchedules().first().map { it.downloadId })
        commands.clearSchedule(7)
        assertNull(commands.getSchedule(7))
        assertTrue(commands.observeSchedules().first().isEmpty())
    }

    // ---- Spec 025 UX-16: the post-download file ops ----

    private suspend fun finishedRow(repo: FakeDownloadRepository, uri: String): Long =
        repo.insert(row(0, DownloadStatus.COMPLETED).copy(publishedUri = uri))

    private fun encrypt(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    // Spec 025 §26 (`fileMissing`): the published-file scan.

    @Test
    fun `scanMissingFiles flags deleted files and clears recovered rows`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val kept = finishedRow(repo, "content://media/1")
        ops.add("content://media/1", "one".toByteArray(), "one.bin")
        val gone = finishedRow(repo, "content://media/2")
        val recovered = repo.insert(
            row(0, DownloadStatus.COMPLETED).copy(
                publishedUri = "content://media/3",
                fileMissing = true,
            ),
        )
        ops.add("content://media/3", "three".toByteArray(), "three.bin")
        val running = repo.insert(
            row(0, DownloadStatus.RUNNING).copy(publishedUri = "content://media/4"),
        )
        val noUri = repo.insert(row(0, DownloadStatus.COMPLETED))
        assertEquals(1, commands.scanMissingFiles())
        assertEquals(false, repo.get(kept)?.fileMissing)
        assertEquals(true, repo.get(gone)?.fileMissing)
        assertEquals(false, repo.get(recovered)?.fileMissing)
        assertEquals(false, repo.get(running)?.fileMissing)
        assertEquals(false, repo.get(noUri)?.fileMissing)
        // A second scan changes nothing — the flags already match.
        assertEquals(0, commands.scanMissingFiles())
        assertEquals(true, repo.get(gone)?.fileMissing)
    }

    @Test
    fun `scanMissingFiles without file ops is a no-op returning 0`() = runTest {
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo)
        val id = finishedRow(repo, "content://media/1")
        assertEquals(0, commands.scanMissingFiles())
        assertEquals(false, repo.get(id)?.fileMissing)
    }

    @Test
    fun `decrypt without file ops is Unavailable and unknown rows are NotFound`() = runTest {
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo)
        assertEquals(FileOpResult.Unavailable, commands.decryptFile(1, "AAAA", "BBBB"))
        assertEquals(FileOpResult.Unavailable, commands.mergeSplitFiles(1))
        val ops = FakePublishedFileOps()
        val withOps = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        assertEquals(FileOpResult.NotFound, withOps.decryptFile(999, "AAAA", "BBBB"))
        assertEquals(FileOpResult.NotFound, withOps.mergeSplitFiles(999))
        val id = repo.insert(row(0, DownloadStatus.COMPLETED))
        assertEquals(FileOpResult.NotFound, withOps.decryptFile(id, "AAAA", "BBBB"))
        assertEquals(FileOpResult.NotFound, withOps.mergeSplitFiles(id))
    }

    @Test
    fun `decrypt rejects a bad key and a bad IV before touching the file`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val id = finishedRow(repo, "content://media/1")
        ops.add("content://media/1", "secret".toByteArray(), "secret.bin")
        val badKey = commands.decryptFile(id, "not base64!!!", Base64.getEncoder().encodeToString(ByteArray(16)))
        assertTrue(badKey is FileOpResult.Failed)
        assertEquals("Invalid key — enter the base64 AES key (16, 24 or 32 bytes)", (badKey as FileOpResult.Failed).reason)
        val badIv = commands.decryptFile(id, Base64.getEncoder().encodeToString(ByteArray(16)), "AAAA")
        assertTrue(badIv is FileOpResult.Failed)
        assertEquals("Invalid IV — enter the base64 IV (16 bytes)", (badIv as FileOpResult.Failed).reason)
    }

    @Test
    fun `decrypt writes the plaintext as name-decrypted and keeps the original`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16) { (it + 7).toByte() }
        val plain = "decrypted content here".toByteArray()
        ops.add("content://media/1", encrypt(plain, key, iv), "secret.bin")
        val id = finishedRow(repo, "content://media/1")
        val result = commands.decryptFile(
            id,
            Base64.getEncoder().encodeToString(key),
            Base64.getEncoder().encodeToString(iv),
        )
        assertTrue(result is FileOpResult.Done)
        val done = result as FileOpResult.Done
        assertEquals("secret.bin.decrypted", done.fileName)
        assertArrayEquals(plain, ops.files[done.uri]!!.bytes)
        // The original is untouched.
        assertEquals("secret.bin", ops.files["content://media/1"]!!.displayName)
    }

    @Test
    fun `decrypt with the wrong key reports a wrong key, not a crash`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16) { (it + 7).toByte() }
        ops.add("content://media/1", encrypt("x".toByteArray(), key, iv), "secret.bin")
        val id = finishedRow(repo, "content://media/1")
        val wrongKey = ByteArray(16) { (it + 2).toByte() }
        val result = commands.decryptFile(
            id,
            Base64.getEncoder().encodeToString(wrongKey),
            Base64.getEncoder().encodeToString(iv),
        )
        assertTrue(result is FileOpResult.Failed)
        assertEquals(
            "Decryption failed — the key or IV is wrong, or the file is corrupt",
            (result as FileOpResult.Failed).reason,
        )
        // No half-written output stays behind.
        assertEquals(1, ops.files.size)
    }

    @Test
    fun `merge with no parts is NoSplitParts and a lone part is not a set`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        ops.add("content://media/1", "only".toByteArray(), "movie.mkv")
        val id = finishedRow(repo, "content://media/1")
        assertEquals(FileOpResult.NoSplitParts, commands.mergeSplitFiles(id))
        ops.add("content://media/2", "part1".toByteArray(), "movie.mkv.001")
        val id2 = finishedRow(repo, "content://media/2")
        assertEquals(FileOpResult.NoSplitParts, commands.mergeSplitFiles(id2))
    }

    @Test
    fun `merge concatenates a contiguous run into the base name`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        ops.add("content://media/1", "one-".toByteArray(), "archive.zip.001")
        ops.add("content://media/2", "two-".toByteArray(), "archive.zip.002")
        ops.add("content://media/3", "three".toByteArray(), "archive.zip.003")
        val id = finishedRow(repo, "content://media/1")
        val result = commands.mergeSplitFiles(id)
        assertTrue(result is FileOpResult.Done)
        val done = result as FileOpResult.Done
        assertEquals("archive.zip", done.fileName)
        assertNull(done.warning)
        assertEquals("one-two-three", ops.files[done.uri]!!.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun `merge with a gap refuses without force and warns with force`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        ops.add("content://media/1", "one-".toByteArray(), "archive.zip.001")
        ops.add("content://media/2", "two-".toByteArray(), "archive.zip.002")
        ops.add("content://media/4", "four".toByteArray(), "archive.zip.004")
        val id = finishedRow(repo, "content://media/1")
        val refused = commands.mergeSplitFiles(id)
        assertTrue(refused is FileOpResult.IncompleteParts)
        assertEquals(listOf(3), (refused as FileOpResult.IncompleteParts).missing)
        val forced = commands.mergeSplitFiles(id, force = true)
        assertTrue(forced is FileOpResult.Done)
        val done = forced as FileOpResult.Done
        assertEquals("archive.zip", done.fileName)
        assertEquals("Merged without part 3", done.warning)
        assertEquals("one-two-four", ops.files[done.uri]!!.bytes.toString(Charsets.UTF_8))
    }

    // ---- Spec 025 Batch G1: the new bulk / row actions ----

    @Test
    fun `removeFinished removes only terminal rows and keeps files`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val deletedUris = mutableListOf<String>()
        val commands = DefaultDownloadCommands(engine, repo, deletePublishedFile = { uri -> deletedUris += uri })
        val done = repo.insert(row(0, DownloadStatus.COMPLETED).copy(publishedUri = "content://media/1"))
        val failed = repo.insert(row(0, DownloadStatus.FAILED))
        val running = repo.insert(row(0, DownloadStatus.RUNNING))
        val paused = repo.insert(row(0, DownloadStatus.PAUSED))
        commands.removeFinished()
        assertNull(repo.get(done))
        assertNull(repo.get(failed))
        assertNotNull(repo.get(running))
        assertNotNull(repo.get(paused))
        assertTrue(deletedUris.isEmpty())
    }

    @Test
    fun `swapPriority swaps two rows priorities and ignores unknown ids`() = runTest {
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo)
        val a = repo.insert(row(0, DownloadStatus.QUEUED).copy(priority = 5))
        val b = repo.insert(row(0, DownloadStatus.QUEUED).copy(priority = 1))
        commands.swapPriority(a, b)
        assertEquals(1, repo.get(a)?.priority)
        assertEquals(5, repo.get(b)?.priority)
        commands.swapPriority(a, 999L)
        assertEquals(1, repo.get(a)?.priority)
        commands.swapPriority(a, a)
        assertEquals(1, repo.get(a)?.priority)
    }

    @Test
    fun `forceStart delegates to the engine`() = runTest {
        val engine = FakeDownloadEngine()
        val commands = DefaultDownloadCommands(engine, FakeDownloadRepository())
        commands.forceStart(7L)
        assertEquals(listOf(7L), engine.forceStarted)
        assertTrue(engine.resumed.isEmpty())
    }

    @Test
    fun `removeLeftoverParts delegates to the engine`() = runTest {
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), FakeDownloadRepository())
        assertEquals(0, commands.removeLeftoverParts())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `recheck passes when size and hash match`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val bytes = "hello-download".toByteArray()
        ops.add("content://media/1", bytes, "hello.bin")
        val id = repo.insert(
            row(0, DownloadStatus.COMPLETED).copy(
                publishedUri = "content://media/1",
                totalBytes = bytes.size.toLong(),
                expectedHash = sha256Hex(bytes),
            ),
        )
        val result = commands.recheck(id)
        assertTrue(result is FileOpResult.Done)
        assertEquals("0.bin", (result as FileOpResult.Done).fileName)
    }

    @Test
    fun `recheck fails on size mismatch`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val bytes = "hello-download".toByteArray()
        ops.add("content://media/1", bytes, "hello.bin")
        val id = repo.insert(
            row(0, DownloadStatus.COMPLETED).copy(
                publishedUri = "content://media/1",
                totalBytes = bytes.size.toLong() + 10,
            ),
        )
        val result = commands.recheck(id)
        assertTrue(result is FileOpResult.Failed)
        assertTrue((result as FileOpResult.Failed).reason.contains("Size mismatch"))
    }

    @Test
    fun `recheck fails on hash mismatch`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        val bytes = "hello-download".toByteArray()
        ops.add("content://media/1", bytes, "hello.bin")
        val id = repo.insert(
            row(0, DownloadStatus.COMPLETED).copy(
                publishedUri = "content://media/1",
                totalBytes = bytes.size.toLong(),
                expectedHash = sha256Hex("different-bytes".toByteArray()),
            ),
        )
        val result = commands.recheck(id)
        assertTrue(result is FileOpResult.Failed)
        assertTrue((result as FileOpResult.Failed).reason.contains("Hash mismatch"))
    }

    @Test
    fun `recheck on a non-completed row fails`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        ops.add("content://media/1", "x".toByteArray(), "x.bin")
        val id = repo.insert(
            row(0, DownloadStatus.RUNNING).copy(publishedUri = "content://media/1"),
        )
        assertTrue(commands.recheck(id) is FileOpResult.Failed)
    }

    @Test
    fun `renameFile renames the published file and the row`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        ops.add("content://media/1", "data".toByteArray(), "old.bin")
        val renamed = mutableListOf<Pair<String, String>>()
        val commands = DefaultDownloadCommands(
            FakeDownloadEngine(), repo, publishedFileOps = ops,
            renamePublishedFile = { uri, name ->
                ops.files[uri]?.let { ops.files[uri] = it.copy(displayName = name) }
                renamed += uri to name
                true
            },
        )
        val id = finishedRow(repo, "content://media/1")
        val result = commands.renameFile(id, "new.bin")
        assertTrue(result is FileOpResult.Done)
        assertEquals("new.bin", (result as FileOpResult.Done).fileName)
        assertEquals("new.bin", ops.files["content://media/1"]?.displayName)
        assertEquals("new.bin", repo.get(id)?.fileName)
        assertEquals(listOf("content://media/1" to "new.bin"), renamed)
    }

    @Test
    fun `renameFile rejects an invalid name`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        ops.add("content://media/1", "data".toByteArray(), "old.bin")
        val commands = DefaultDownloadCommands(
            FakeDownloadEngine(), repo, publishedFileOps = ops,
            renamePublishedFile = { _, _ -> true },
        )
        val id = finishedRow(repo, "content://media/1")
        assertTrue(commands.renameFile(id, "  ") is FileOpResult.Failed)
        assertTrue(commands.renameFile(id, "a/b.bin") is FileOpResult.Failed)
    }

    @Test
    fun `copyFile copies into the same folder under a new name`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo, publishedFileOps = ops)
        ops.add("content://media/1", "data".toByteArray(), "file.bin")
        val id = finishedRow(repo, "content://media/1")
        val result = commands.copyFile(id)
        assertTrue(result is FileOpResult.Done)
        val done = result as FileOpResult.Done
        assertEquals("file (1).bin", done.fileName)
        assertEquals("data", ops.files[done.uri]!!.bytes.toString(Charsets.UTF_8))
        // The row still points at the original.
        assertEquals("content://media/1", repo.get(id)?.publishedUri)
    }

    @Test
    fun `moveFile moves into the destination folder and re-points the row`() = runTest {
        val repo = FakeDownloadRepository()
        val ops = FakePublishedFileOps()
        val deletedUris = mutableListOf<String>()
        val commands = DefaultDownloadCommands(
            FakeDownloadEngine(), repo,
            deletePublishedFile = { uri -> deletedUris += uri },
            publishedFileOps = ops,
        )
        ops.add("content://media/1", "data".toByteArray(), "file.bin", "Download/")
        val id = finishedRow(repo, "content://media/1")
        val result = commands.moveFile(id, "Download/Video/")
        assertTrue(result is FileOpResult.Done)
        val done = result as FileOpResult.Done
        assertEquals("file.bin", done.fileName)
        assertEquals("Download/Video/", ops.files[done.uri]?.relativePath)
        assertEquals(listOf("content://media/1"), deletedUris)
        assertEquals(done.uri, repo.get(id)?.publishedUri)
        assertEquals("Download/Video/", repo.get(id)?.destination)
    }

    @Test
    fun `exportLinks returns name-url pairs in order`() = runTest {
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(FakeDownloadEngine(), repo)
        val a = repo.insert(row(0, DownloadStatus.COMPLETED).copy(url = "https://127.0.0.1/a.bin", fileName = "a.bin"))
        val b = repo.insert(row(0, DownloadStatus.FAILED).copy(url = "https://127.0.0.1/b.bin", fileName = "b.bin"))
        assertEquals(
            listOf("a.bin" to "https://127.0.0.1/a.bin", "b.bin" to "https://127.0.0.1/b.bin"),
            commands.exportLinks(listOf(a, 999L, b)),
        )
    }

    @Test
    fun `replaceUrlAndResume replaces the URL on the same row and resumes`() = runTest {
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val id = repo.insert(
            row(0, DownloadStatus.FAILED).copy(
                url = "https://127.0.0.1/old.bin",
                fileName = "old.bin",
                etag = "\"abc\"",
                totalBytes = 4096L,
            ),
        )
        assertTrue(commands.replaceUrlAndResume(id, "https://127.0.0.1/new.bin", "old.bin", "Download/Video/"))
        val updated = repo.get(id)
        assertEquals("https://127.0.0.1/new.bin", updated?.url)
        assertEquals("old.bin", updated?.fileName)
        assertEquals("Download/Video/", updated?.destination)
        assertNull(updated?.etag)
        assertEquals(DownloadStatus.QUEUED, updated?.status)
        assertEquals(listOf(id), engine.resumed)
        assertFalse(commands.replaceUrlAndResume(999L, "https://127.0.0.1/x.bin", "x.bin", null))
    }

    @Test
    fun `replaceUrlAndResume attaches the sw drain before resuming`() = runTest {
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the manual
        // refresh confirm for a worker-served link hands the drain
        // to the engine BEFORE the resume, so the worker takes it
        // instead of fetching over HTTP.
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val id = repo.insert(
            row(0, DownloadStatus.FAILED).copy(
                url = "https://127.0.0.1/old.bin",
                fileName = "old.bin",
                totalBytes = 4096L,
            ),
        )
        val drain = FakeDrain()
        assertTrue(commands.replaceUrlAndResume(id, "https://127.0.0.1/new.bin", "old.bin", null, drain))
        assertEquals(listOf(id to drain), engine.attachedDrains)
        assertEquals(listOf(id), engine.resumed)
        assertEquals("the engine owns the drain now — never closed here", 0, drain.closes)
    }

    @Test
    fun `replaceUrlAndResume for a gone row never attaches the drain`() = runTest {
        // The row is gone: false, no attach, no resume — the drain
        // stays with the caller (NeoState closes it), never stored
        // for a row that no longer exists.
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val drain = FakeDrain()
        assertFalse(commands.replaceUrlAndResume(999L, "https://127.0.0.1/x.bin", "x.bin", null, drain))
        assertTrue(engine.attachedDrains.isEmpty())
        assertTrue(engine.resumed.isEmpty())
        assertEquals(0, drain.closes)
    }

    @Test
    fun `replaceUrlAndResume for a playlist row closes the drain instead of stranding it`() = runTest {
        // A playlist row cannot use a drain (runPlaylist runs
        // before the drain take) — the refresh still completes
        // over HTTP, and the drain is closed, never stranded in
        // the engine's map.
        val engine = FakeDownloadEngine()
        val repo = FakeDownloadRepository()
        val commands = DefaultDownloadCommands(engine, repo)
        val id = repo.insert(
            row(0, DownloadStatus.FAILED).copy(
                url = "https://127.0.0.1/old.m3u8",
                fileName = "old.m3u8",
                transferKind = TransferKind.PLAYLIST,
            ),
        )
        val drain = FakeDrain()
        assertTrue(commands.replaceUrlAndResume(id, "https://127.0.0.1/new.m3u8", "old.m3u8", null, drain))
        assertTrue(engine.attachedDrains.isEmpty())
        assertEquals(listOf(id), engine.resumed)
        assertEquals(1, drain.closes)
    }

}

/** Records engine calls; never touches a database or the network. */
private class FakeDownloadEngine : DownloadEngine {
    val probed = mutableListOf<String>()
    val enqueued = mutableListOf<EnqueueRequest>()
    val paused = mutableListOf<Long>()
    val resumed = mutableListOf<Long>()
    val cancelled = mutableListOf<Long>()
    val summaries = MutableStateFlow<List<DownloadSummary>>(emptyList())
    private var nextId = 1L

    override suspend fun enqueue(request: EnqueueRequest): Long {
        enqueued += request
        return nextId++
    }

    override suspend fun probe(
        url: String,
        proxyOverride: ProxyOverride?,
        ftpCredentialRef: CredentialRef?,
    ): ProbeResult {
        probed += url
        return ProbeResult(
            finalUrl = url,
            redirectTrail = emptyList(),
            totalBytes = 1024,
            rangeSupported = true,
            etag = null,
            etagWeak = null,
            lastModified = null,
            fileName = "file.bin",
            mimeType = "application/octet-stream",
            isTrap = false,
            failureReason = null,
        )
    }

    override suspend fun pause(id: Long) {
        paused += id
    }

    override suspend fun resume(id: Long) {
        resumed += id
    }

    override suspend fun cancel(id: Long) {
        cancelled += id
    }

    /** Drains the manual refresh confirm hands the engine. */
    val attachedDrains = mutableListOf<Pair<Long, SwPreparedDrain>>()

    override fun attachSwDrain(id: Long, drain: SwPreparedDrain) {
        attachedDrains += id to drain
    }

    val forceStarted = mutableListOf<Long>()

    override suspend fun forceStart(id: Long) {
        forceStarted += id
    }

    override suspend fun removeLeftoverParts(): Int = 0

    override suspend fun setDownloadSpeedLimit(id: Long, bytesPerSec: Long?) = Unit
    override suspend fun resumeIfSpaceAvailable() = Unit
    override suspend fun restartModule() = Unit
    override suspend fun awaitReady() = Unit
    override fun observe(id: Long): Flow<DownloadEvent> = flowOf()
    override fun observeAll(): Flow<List<DownloadSummary>> = summaries
}

/** A recording drain: never streams, counts `close()` calls. */
private class FakeDrain(override val id: String = "sw-refresh-1") : SwPreparedDrain {
    override val expectedLength: Long = 4096L
    var closes = 0
    override fun drain(out: OutputStream, isCancelled: () -> Boolean, onProgress: (Int) -> Unit): Long = 0L
    override fun close() {
        closes++
    }
}

/** In-memory [PublishedFileOps] (spec 025 UX-16): files are byte arrays keyed by URI. */
private class FakePublishedFileOps : PublishedFileOps {
    data class Entry(val bytes: ByteArray, val displayName: String, val relativePath: String)

    val files = mutableMapOf<String, Entry>()
    private var nextId = 100

    fun add(uri: String, bytes: ByteArray, displayName: String, relativePath: String = "Download/") {
        files[uri] = Entry(bytes, displayName, relativePath)
    }

    override fun queryPublished(uri: String): PublishedInfo? =
        files[uri]?.let { PublishedInfo(uri, it.displayName, it.relativePath) }

    override fun openInput(uri: String): InputStream? =
        files[uri]?.bytes?.let { ByteArrayInputStream(it) }

    override fun listPublished(relativePath: String): List<PublishedInfo> =
        files.entries.filter { it.value.relativePath == relativePath }
            .map { PublishedInfo(it.key, it.value.displayName, it.value.relativePath) }

    override suspend fun resolveCollision(fileName: String, relativePath: String): String {
        val existing = files.values
            .filter { it.relativePath == relativePath }
            .map { it.displayName }
            .toSet()
        if (fileName !in existing) return fileName
        val dot = fileName.lastIndexOf('.')
        val (base, ext) = if (dot <= 0) {
            fileName to ""
        } else {
            fileName.substring(0, dot) to fileName.substring(dot + 1)
        }
        var n = 1
        while (true) {
            val candidate = if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
            if (candidate !in existing) return candidate
            n++
        }
    }

    override suspend fun insertStream(
        relativePath: String,
        fileName: String,
        mimeType: String?,
        write: suspend (OutputStream) -> Unit,
    ): String? {
        val uri = "content://media/${nextId++}"
        val out = ByteArrayOutputStream()
        // A failed write stores nothing (the real impl deletes the
        // pending entry) and rethrows.
        write(out)
        files[uri] = Entry(out.toByteArray(), fileName, relativePath)
        return uri
    }
}

/** Minimal in-memory [DownloadRepository]: rows only, no segments. */
private class FakeDownloadRepository : DownloadRepository {
    val rows = mutableMapOf<Long, DownloadEntity>()
    private var nextId = 1L
    private val allFlow = MutableStateFlow<List<DownloadEntity>>(emptyList())

    private fun refresh() {
        allFlow.value = rows.values.sortedByDescending { it.createdAt }
    }

    override fun observe(id: Long): Flow<DownloadEntity?> =
        allFlow.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun get(id: Long): DownloadEntity? = rows[id]

    override fun observeAll(): Flow<List<DownloadEntity>> = allFlow

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
            reversed: Boolean,
    ): Flow<List<DownloadEntity>> =
        allFlow.map { BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue, reversed) }

    override suspend fun getBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
            reversed: Boolean,
    ): List<DownloadEntity> =
        BranchQueryBuilder.applyInMemory(rows.values.toList(), statuses, sort, groupByQueue, reversed)

    override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
        rows.values.filter { it.status == status }

    override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
        rows.values.filter { it.status in statuses }

    override suspend fun getPartPaths(): Set<String> =
        rows.values.map { it.partPath }.toSet()

    override suspend fun getHistoryByStatuses(
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity> = getByStatuses(statuses)

    override suspend fun getByQueueAndStatuses(
        queueId: Long?,
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity> =
        rows.values.filter { it.queueId == queueId && it.status in statuses }

    override suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot {
        val queued = rows.values
            .filter { it.status == DownloadStatus.QUEUED && it.queueId == queueId }
            .sortedWith(
                compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt },
            )
        val running = rows.values.count {
            it.status == DownloadStatus.RUNNING && it.queueId == queueId
        }
        return PromotionSnapshot(queued, running)
    }

    override suspend fun insert(download: DownloadEntity): Long {
        val id = nextId++
        rows[id] = download.copy(id = id)
        refresh()
        return id
    }

    override suspend fun update(download: DownloadEntity) {
        rows[download.id] = download
        refresh()
    }

    // Spec 025 G2 (§26): test fake — resume records are an engine
    // concern; the command layer never reads them.
    override suspend fun clearRetriedInSession() = Unit
    override suspend fun getResumeRecord(downloadId: Long): ResumeRecord? = null
    override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? = null
    override suspend fun upsertResumeRecord(record: ResumeRecord) = Unit
    override suspend fun deleteResumeRecord(downloadId: Long) = Unit

    // Spec 025 UX-15: the in-memory schedule store (one row per
    // download id); the flow replays on every write.
    private val schedules = mutableMapOf<Long, DownloadScheduleEntity>()
    private val schedulesFlow = MutableStateFlow<List<DownloadScheduleEntity>>(emptyList())

    override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
        schedules[downloadId]

    override suspend fun upsertSchedule(entity: DownloadScheduleEntity) {
        schedules[entity.downloadId] = entity
        schedulesFlow.value = schedules.values.toList()
    }

    override suspend fun deleteSchedule(downloadId: Long) {
        schedules.remove(downloadId)
        schedulesFlow.value = schedules.values.toList()
    }

    override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = schedulesFlow

    override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) = Unit

    // CI gate (2026-12-12): the B10 DONE-bytes persist added this
    // single-column write to the interface; this fake mirrors its
    // write-through siblings (setStatus/setPriority) exactly.
    override suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(downloadedBytes = downloadedBytes, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(priority = priority, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(nextRetryAt = nextRetryAt, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) {
        rows[id]?.let { rows[id] = it.copy(status = status, updatedAt = nowMs) }
        refresh()
    }

    override suspend fun insertSegment(segment: SegmentEntity): Long = 0
    override suspend fun getSegments(downloadId: Long): List<SegmentEntity> = emptyList()
    override suspend fun updateSegment(segment: SegmentEntity) = Unit
    override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) = Unit
    override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) = Unit
    override suspend fun splitSegment(
        downloadId: Long,
        victimId: Long,
        splitPoint: Long,
        newSegmentIndex: Int,
        now: Long,
    ): Long? = null

    override suspend fun completeSegment(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) = Unit

    override suspend fun replaceSegments(downloadId: Long, segments: List<SegmentEntity>, now: Long) = Unit

    override suspend fun delete(id: Long) {
        rows.remove(id)
        refresh()
    }
}
