package com.dreamsofts.neodm.downloads

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Post-process tests (Phase 3.11, SC-3.11.1, T074).
 *
 * Plain-JVM tests over [ArchiveExtractor] with real archives built
 * in the module's build dir (real disk — never /tmp, which is a
 * 512 MB tmpfs, and never the 500 MB test's output). The 500 MB leg
 * writes 500 MB of zeros (compresses to ~500 KB in the zip) and
 * asserts progress fires while it extracts.
 */
class PostProcessTest {

    private fun workDir(): File {
        val dir = File(
            System.getProperty("user.dir"),
            "build/postprocess-test-${System.nanoTime()}",
        )
        dir.mkdirs()
        return dir
    }

    private fun writeZeros(file: File, sizeBytes: Long) {
        val buffer = ByteArray(1024 * 1024)
        FileOutputStream(file).use { out ->
            var left = sizeBytes
            while (left > 0) {
                val n = minOf(buffer.size.toLong(), left).toInt()
                out.write(buffer, 0, n)
                left -= n
            }
        }
    }

    private fun zipOf(source: File, zip: File) {
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            zos.putNextEntry(ZipEntry(source.name))
            source.inputStream().use { it.copyTo(zos) }
            zos.closeEntry()
        }
    }

    @Test
    fun `500 MB zip extracts with progress to the target folder`() = runBlocking {
        val dir = workDir()
        try {
            val big = File(dir, "big.bin")
            writeZeros(big, 500L * 1024 * 1024)
            val zip = File(dir, "big.zip")
            zipOf(big, zip)
            assertTrue("the zipped 500 MB must compress small", zip.length() < 2L * 1024 * 1024)
            val target = File(dir, "out")
            val progress = mutableListOf<Long>()
            val result = ArchiveExtractor.extract(zip, target) { extracted, _ ->
                progress += extracted
            }
            assertTrue(result is ExtractResult.Success)
            val out = File(target, "big.bin")
            assertTrue(out.exists())
            assertEquals(500L * 1024 * 1024, out.length())
            assertTrue("progress must fire while extracting", progress.isNotEmpty())
            assertTrue("progress must rise", progress.zipWithNext().all { (a, b) -> b >= a })
            assertEquals(500L * 1024 * 1024, progress.last())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `corrupt zip errors clearly with the original intact`() = runBlocking {
        val dir = workDir()
        try {
            val zip = File(dir, "corrupt.zip")
            val garbage = "this is not a zip at all".toByteArray()
            zip.writeBytes(garbage)
            val result = ArchiveExtractor.extract(zip, File(dir, "out"))
            assertTrue(result is ExtractResult.Failure)
            assertEquals(ArchiveExtractor.REASON_CORRUPT, (result as ExtractResult.Failure).reason)
            // The original is intact (only ever read, never written).
            assertTrue(zip.exists())
            assertEquals(garbage.toList(), zip.readBytes().toList())
            // No half-extracted folder left behind.
            assertFalse(File(dir, "out").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `password zip without a password asks once then errors`() = runBlocking {
        val dir = workDir()
        try {
            val plain = File(dir, "secret.txt")
            plain.writeText("top secret")
            val zip = File(dir, "secret.zip")
            val params = ZipParameters().apply {
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.AES
                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            }
            ZipFile(zip, "correct-horse".toCharArray()).addFile(plain, params)
            // No password: asked once.
            val asked = ArchiveExtractor.extract(zip, File(dir, "out"))
            assertTrue(asked is ExtractResult.PasswordRequired)
            assertEquals(zip.absolutePath, (asked as ExtractResult.PasswordRequired).archivePath)
            // Wrong password: a clear error.
            val wrong = ArchiveExtractor.extract(zip, File(dir, "out2"), "wrong".toCharArray())
            assertTrue(wrong is ExtractResult.Failure)
            assertEquals(ArchiveExtractor.REASON_WRONG_PASSWORD, (wrong as ExtractResult.Failure).reason)
            // Right password: extracts.
            val right = ArchiveExtractor.extract(zip, File(dir, "out3"), "correct-horse".toCharArray())
            assertTrue(right is ExtractResult.Success)
            assertEquals("top secret", File(dir, "out3/secret.txt").readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `rar offers open with`() = runBlocking {
        val dir = workDir()
        try {
            val rar = File(dir, "archive.rar")
            rar.writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21))
            val result = ArchiveExtractor.extract(rar, File(dir, "out"))
            assertTrue(result is ExtractResult.Unsupported)
            assertEquals(rar.absolutePath, (result as ExtractResult.Unsupported).archivePath)
            // The screen maps Unsupported to the "open with" state.
            assertTrue(
                com.dreamsofts.neodm.downloads.ui.postProcessStateOf(result)
                    is com.dreamsofts.neodm.downloads.ui.PostProcessState.UnsupportedRar,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `path traversal entry is refused`() = runBlocking {
        val dir = workDir()
        try {
            val zip = File(dir, "evil.zip")
            ZipOutputStream(FileOutputStream(zip)).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.txt"))
                zos.write("evil".toByteArray())
                zos.closeEntry()
            }
            val target = File(dir, "out")
            val result = ArchiveExtractor.extract(zip, target)
            assertTrue(result is ExtractResult.Failure)
            assertEquals(ArchiveExtractor.REASON_TRAVERSAL, (result as ExtractResult.Failure).reason)
            assertFalse("nothing escapes the target folder", File(dir, "evil.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `checksum verify matches the engine hash`() = runBlocking {
        val dir = workDir()
        try {
            val file = File(dir, "file.bin")
            file.writeText("hello neodm")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val expected = digest.digest("hello neodm".toByteArray())
                .joinToString("") { "%02x".format(it) }
            assertTrue(ChecksumVerifier.verify(file, expected))
            assertFalse(ChecksumVerifier.verify(file, "0".repeat(64)))
        } finally {
            dir.deleteRecursively()
        }
    }
}
