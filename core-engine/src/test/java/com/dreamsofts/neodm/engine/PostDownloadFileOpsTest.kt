package com.dreamsofts.neodm.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Post-download file ops tests (spec 025 UX-16). Pure JVM — no
 * Android: the AES decrypt and the split merge run on plain streams.
 */
class PostDownloadFileOpsTest {

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun encrypt(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    @Test
    fun `decode accepts 16-24-32 byte keys and a 16 byte IV only`() {
        val key16 = ByteArray(16) { it.toByte() }
        val key24 = ByteArray(24) { it.toByte() }
        val key32 = ByteArray(32) { it.toByte() }
        val short = ByteArray(8) { it.toByte() }
        assertArrayEquals(key16, PostDownloadFileOps.decodeAesKeyOrIv(b64(key16), isKey = true))
        assertArrayEquals(key24, PostDownloadFileOps.decodeAesKeyOrIv(b64(key24), isKey = true))
        assertArrayEquals(key32, PostDownloadFileOps.decodeAesKeyOrIv(b64(key32), isKey = true))
        assertArrayEquals(key16, PostDownloadFileOps.decodeAesKeyOrIv(b64(key16), isKey = false))
        assertNull(PostDownloadFileOps.decodeAesKeyOrIv(b64(key24), isKey = false))
        assertNull(PostDownloadFileOps.decodeAesKeyOrIv(b64(short), isKey = true))
        assertNull(PostDownloadFileOps.decodeAesKeyOrIv(b64(short), isKey = false))
        assertNull(PostDownloadFileOps.decodeAesKeyOrIv("not base64!!!", isKey = true))
        assertNull(PostDownloadFileOps.decodeAesKeyOrIv("", isKey = true))
    }

    @Test
    fun `decrypt round-trips an AES-CBC file and fails on the wrong key`() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16) { (it + 7).toByte() }
        val plain = "hello split world, this is a longer plaintext block".toByteArray()
        val cipherText = encrypt(plain, key, iv)
        val out = ByteArrayOutputStream()
        PostDownloadFileOps.decryptAesCbc(ByteArrayInputStream(cipherText), out, key, iv)
        assertArrayEquals(plain, out.toByteArray())
        val wrongKey = ByteArray(16) { (it + 2).toByte() }
        assertThrows(BadPaddingException::class.java) {
            PostDownloadFileOps.decryptAesCbc(
                ByteArrayInputStream(cipherText),
                ByteArrayOutputStream(),
                wrongKey,
                iv,
            )
        }
    }

    @Test
    fun `merge concatenates parts in order`() {
        val out = ByteArrayOutputStream()
        PostDownloadFileOps.mergeStreams(
            listOf(
                ByteArrayInputStream("one-".toByteArray()),
                ByteArrayInputStream("two-".toByteArray()),
                ByteArrayInputStream("three".toByteArray()),
            ),
            out,
        )
        assertEquals("one-two-three", out.toString(Charsets.UTF_8))
    }

    @Test
    fun `split base name strips a 3-digit part suffix only`() {
        assertEquals("archive.zip", PostDownloadFileOps.splitBaseName("archive.zip.001"))
        assertEquals("movie.mkv", PostDownloadFileOps.splitBaseName("movie.mkv"))
        assertEquals("file.12", PostDownloadFileOps.splitBaseName("file.12"))
        assertEquals("file.0012", PostDownloadFileOps.splitBaseName("file.0012"))
        assertEquals("noext", PostDownloadFileOps.splitBaseName("noext"))
    }

    @Test
    fun `find split parts returns the contiguous run from 001`() {
        val names = listOf("archive.zip.001", "archive.zip.002", "archive.zip.004", "other.bin")
        assertEquals(
            listOf("archive.zip.001", "archive.zip.002"),
            PostDownloadFileOps.findSplitParts("archive.zip", names),
        )
        assertTrue(PostDownloadFileOps.findSplitParts("movie.mkv", names).isEmpty())
        assertTrue(PostDownloadFileOps.findSplitParts("archive.zip", listOf("archive.zip.002")).isEmpty())
    }

    @Test
    fun `find all split parts returns every part in numeric order`() {
        val names = listOf("archive.zip.004", "archive.zip.001", "archive.zip.002", "other.bin")
        assertEquals(
            listOf("archive.zip.001", "archive.zip.002", "archive.zip.004"),
            PostDownloadFileOps.findAllSplitParts("archive.zip", names),
        )
    }

    @Test
    fun `missing split parts names the gap`() {
        assertEquals(
            listOf(3),
            PostDownloadFileOps.missingSplitParts(
                "archive.zip",
                listOf("archive.zip.001", "archive.zip.002", "archive.zip.004"),
            ),
        )
        assertTrue(
            PostDownloadFileOps.missingSplitParts(
                "archive.zip",
                listOf("archive.zip.001", "archive.zip.002", "archive.zip.003"),
            ).isEmpty(),
        )
        assertTrue(PostDownloadFileOps.missingSplitParts("archive.zip", emptyList()).isEmpty())
    }
}
