package com.dreamsofts.neodm.engine

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Post-download file operations (spec 025 UX-16 — 1DM's per-row
 * Decrypt / Merge split files).
 *
 * Pure stream + name functions, no Android: the AES decrypt and the
 * split-file merge run on plain streams, so they are unit-tested on
 * the JVM with temp files. The MediaStore half (open the published
 * file, discover its siblings, insert the result) lives in
 * [PublishedFileOps]; the orchestration (row → op → result) lives in
 * the command layer.
 *
 * Conventions (1DM's, restated in our own terms):
 * - Decrypt is AES/CBC/PKCS5Padding with a base64 key + IV (the HLS
 *   segment decrypt uses the same cipher; this is the whole-file
 *   twin). Keys are 16/24/32 bytes (AES-128/192/256); the IV is
 *   always 16 bytes.
 * - Split files are `<base>.001`, `<base>.002`, … (3-digit,
 *   zero-padded, contiguous from 001). The merged file is `<base>`
 *   in the same folder.
 */
object PostDownloadFileOps {

    /** The copy buffer for decrypt/merge streams. */
    const val BUFFER_SIZE: Int = 64 * 1024

    /**
     * Decodes a base64 AES key or IV. Null when the text is not valid
     * base64 or the length is wrong: keys are 16, 24 or 32 bytes, an
     * IV is exactly 16 bytes. Whitespace around the text is ignored.
     */
    fun decodeAesKeyOrIv(text: String, isKey: Boolean): ByteArray? {
        val bytes = runCatching { Base64.getDecoder().decode(text.trim()) }.getOrNull()
            ?: return null
        return when {
            isKey && bytes.size in setOf(16, 24, 32) -> bytes
            !isKey && bytes.size == 16 -> bytes
            else -> null
        }
    }

    /**
     * Streams AES/CBC/PKCS5Padding decryption from [input] to
     * [output]. Throws [javax.crypto.BadPaddingException] (or
     * [javax.crypto.IllegalBlockSizeException]) when the key/IV is
     * wrong or the file is corrupt — the caller maps that to a
     * "wrong key or corrupt file" message, never a stack trace.
     */
    /**
     * Decrypts an AES-CBC file from [input] into [output]. A wrong key
     * or a corrupt tail throws the crypto exception itself
     * ([BadPaddingException] / [IllegalBlockSizeException]) — the
     * [CipherInputStream] wraps it in an [IOException], which is
     * unwrapped here so callers can tell a wrong key from an I/O
     * failure.
     */
    fun decryptAesCbc(input: InputStream, output: OutputStream, key: ByteArray, iv: ByteArray) {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        try {
            CipherInputStream(input, cipher).use { cipherInput ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = cipherInput.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        } catch (e: IOException) {
            val cause = e.cause
            if (cause is BadPaddingException || cause is IllegalBlockSizeException) throw cause
            throw e
        }
        output.flush()
    }

    /** Concatenates the part streams, in order, into [output]. */
    fun mergeStreams(parts: List<InputStream>, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        for (part in parts) {
            part.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
        output.flush()
    }

    /**
     * The base name of a file: strips a trailing `.NNN` split-part
     * suffix when present (`archive.zip.001` → `archive.zip`), else
     * the name unchanged (`movie.mkv` → `movie.mkv`).
     */
    fun splitBaseName(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0) return fileName
        val suffix = fileName.substring(dot + 1)
        return if (suffix.length == 3 && suffix.all { it.isDigit() }) {
            fileName.substring(0, dot)
        } else {
            fileName
        }
    }

    /**
     * The split parts of [baseName] among [names]: `<base>.001`,
     * `<base>.002`, … — the contiguous run from 001, in numeric
     * order. A gap stops the run (the missing numbers are reported
     * by [missingSplitParts]); a part with no `.001` is not a run.
     */
    fun findSplitParts(baseName: String, names: List<String>): List<String> {
        val parts = mutableListOf<String>()
        var n = 1
        while (true) {
            val candidate = "$baseName.${n.toString().padStart(3, '0')}"
            if (candidate !in names) break
            parts += candidate
            n++
        }
        return parts
    }

    /**
     * Every split part of [baseName] among [names] (`<base>.001`,
     * `<base>.002`, …), in numeric order — gaps included. The
     * force-merge path uses this: it merges everything that exists
     * and warns about the missing numbers instead of stopping at
     * the first gap.
     */
    fun findAllSplitParts(baseName: String, names: List<String>): List<String> {
        return names.mapNotNull { name ->
            if (!name.startsWith("$baseName.")) return@mapNotNull null
            val suffix = name.removePrefix("$baseName.")
            if (suffix.length == 3 && suffix.all { it.isDigit() }) {
                suffix.toInt() to name
            } else {
                null
            }
        }.sortedBy { it.first }.map { it.second }
    }

    /**
     * Which part numbers are missing between 001 and the highest
     * numbered part found for [baseName] (for the force-merge
     * warning: `archive.zip.001, .002, .004` → `[3]`). Empty when the
     * run is contiguous or no parts exist.
     */
    fun missingSplitParts(baseName: String, names: List<String>): List<Int> {
        val found = names.mapNotNull { name ->
            if (!name.startsWith("$baseName.")) return@mapNotNull null
            val suffix = name.removePrefix("$baseName.")
            if (suffix.length == 3 && suffix.all { it.isDigit() }) suffix.toInt() else null
        }
        if (found.isEmpty()) return emptyList()
        val max = found.max()
        return (1..max).filter { it !in found }
    }
}
