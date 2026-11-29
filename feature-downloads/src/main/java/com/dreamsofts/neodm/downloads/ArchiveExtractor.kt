package com.dreamsofts.neodm.downloads

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile

/**
 * Archive extraction (Phase 3.11, FR-3.11-01/02/03, contracts §11.1/11.2/11.3,
 * T074/T075).
 *
 * - ZIP: `java.util.zip` streaming (stdlib) — memory-bounded, never the
 *   whole file in RAM. AES-encrypted ZIP goes through zip4j.
 * - 7z: Apache Commons Compress `SevenZFile` (streaming, bounded buffer).
 * - RAR: NOT supported — the result says so and the caller offers "open with".
 * - Path traversal: every entry is resolved against the target dir's
 *   canonical path and refused when it escapes it (contracts §11.2).
 * - A failure leaves the archive intact (it is only ever read) and
 *   removes the partial outputs of that run, so a corrupt archive never
 *   leaves a half-extracted folder behind.
 * - A password-protected ZIP without a password returns
 *   [ExtractResult.PasswordRequired] — the caller asks once, then calls
 *   again with the password; a wrong password is a clear failure.
 *
 * Runs on [Dispatchers.IO]: extraction is a bounded background job with
 * progress ([onProgress] gets extracted/total bytes; total is the sum of
 * the entries' sizes, or the archive length when unknown).
 */
sealed interface ExtractResult {
    data class Success(val extractedFiles: List<String>) : ExtractResult
    data class Failure(val reason: String) : ExtractResult
    /** The archive is encrypted and no password was given. */
    data class PasswordRequired(val archivePath: String) : ExtractResult
    /** RAR is not supported — the caller offers "open with". */
    data class Unsupported(val archivePath: String) : ExtractResult
}

object ArchiveExtractor {

    /** One-line reason codes (the screen shows them verbatim). */
    const val REASON_CORRUPT: String = "CORRUPT_ARCHIVE"
    const val REASON_WRONG_PASSWORD: String = "WRONG_PASSWORD"
    const val REASON_RAR: String = "RAR_NOT_SUPPORTED"
    const val REASON_TRAVERSAL: String = "PATH_TRAVERSAL_REFUSED"
    const val REASON_UNSUPPORTED_TYPE: String = "UNSUPPORTED_ARCHIVE"

    suspend fun extract(
        archive: File,
        targetDir: File,
        password: CharArray? = null,
        onProgress: (extractedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): ExtractResult = withContext(Dispatchers.IO) {
        val name = archive.name.lowercase()
        when {
            name.endsWith(".rar") -> return@withContext ExtractResult.Unsupported(archive.absolutePath)
            name.endsWith(".7z") -> extractSevenZ(archive, targetDir, onProgress)
            name.endsWith(".zip") -> extractZip(archive, targetDir, password, onProgress)
            else -> ExtractResult.Failure(REASON_UNSUPPORTED_TYPE)
        }
    }

    private fun extractZip(
        archive: File,
        targetDir: File,
        password: CharArray?,
        onProgress: (Long, Long) -> Unit,
    ): ExtractResult {
        // Encrypted ZIP: zip4j answers isEncrypted from the header
        // without extracting. No password → ask once (PasswordRequired).
        val encrypted = runCatching { ZipFile(archive).isEncrypted }.getOrDefault(false)
        if (encrypted) {
            if (password == null) return ExtractResult.PasswordRequired(archive.absolutePath)
            return extractZipEncrypted(archive, targetDir, password, onProgress)
        }
        return extractZipPlain(archive, targetDir, onProgress)
    }

    private fun extractZipPlain(
        archive: File,
        targetDir: File,
        onProgress: (Long, Long) -> Unit,
    ): ExtractResult {
        val created = mutableListOf<File>()
        var extracted = 0L
        // The total is the sum of the entries' uncompressed sizes
        // (from the central directory — a header read, not an extract);
        // streamed entries report size -1, so progress counts the
        // bytes actually copied instead.
        // Gate fix 2026-11-28: a non-zip file must fail as CORRUPT, not
        // succeed empty — ZipInputStream is lenient (garbage yields zero
        // entries, no exception), so the central directory is read
        // first via zip4j: a throw here means "not a zip at all". A
        // valid empty zip has zero headers and no throw, so it still
        // succeeds with zero files.
        val headers = try {
            ZipFile(archive).fileHeaders
        } catch (_: Exception) {
            return ExtractResult.Failure(REASON_CORRUPT)
        }
        val total = headers.sumOf { it.uncompressedSize.coerceAtLeast(0) }
        return try {
            targetDir.mkdirs()
            ZipInputStream(FileInputStream(archive).buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val out = resolveInside(targetDir, entry.name)
                        ?: return ExtractResult.Failure(REASON_TRAVERSAL)
                    if (!entry.isDirectory) {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { output ->
                            extracted += zip.copyTo(output, bufferSize = 64 * 1024)
                        }
                        created += out
                        onProgress(extracted, total)
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            ExtractResult.Success(created.map { it.absolutePath })
        } catch (_: ZipException) {
            created.forEach { it.delete() }
            ExtractResult.Failure(REASON_CORRUPT)
        } catch (_: Exception) {
            created.forEach { it.delete() }
            ExtractResult.Failure(REASON_CORRUPT)
        }
    }

    private fun extractZipEncrypted(
        archive: File,
        targetDir: File,
        password: CharArray,
        onProgress: (Long, Long) -> Unit,
    ): ExtractResult {
        val created = mutableListOf<File>()
        return try {
            targetDir.mkdirs()
            val zip = ZipFile(archive, password)
            val headers = zip.fileHeaders
            val total = headers.sumOf { it.uncompressedSize.coerceAtLeast(0) }
            var extracted = 0L
            for (header in headers) {
                if (header.isDirectory) continue
                val out = resolveInside(targetDir, header.fileName)
                    ?: return ExtractResult.Failure(REASON_TRAVERSAL)
                out.parentFile?.mkdirs()
                zip.getInputStream(header).use { input ->
                    FileOutputStream(out).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                created += out
                extracted += header.uncompressedSize.coerceAtLeast(0)
                onProgress(extracted, total)
            }
            ExtractResult.Success(created.map { it.absolutePath })
        } catch (e: Exception) {
            created.forEach { it.delete() }
            // zip4j reports a wrong password as a ZipException whose
            // message names the password; anything else is corruption.
            val message = e.message ?: ""
            if ("password" in message.lowercase() || "wrong password" in message.lowercase()) {
                ExtractResult.Failure(REASON_WRONG_PASSWORD)
            } else {
                ExtractResult.Failure(REASON_CORRUPT)
            }
        }
    }

    private fun extractSevenZ(
        archive: File,
        targetDir: File,
        onProgress: (Long, Long) -> Unit,
    ): ExtractResult {
        val created = mutableListOf<File>()
        return try {
            targetDir.mkdirs()
            SevenZFile(archive).use { sevenZ ->
                val total = archive.length()
                var extracted = 0L
                var entry: SevenZArchiveEntry? = sevenZ.nextEntry
                val buffer = ByteArray(64 * 1024)
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val out = resolveInside(targetDir, entry.name)
                            ?: return ExtractResult.Failure(REASON_TRAVERSAL)
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { output ->
                            var read = sevenZ.read(buffer)
                            while (read >= 0) {
                                if (read > 0) {
                                    output.write(buffer, 0, read)
                                    extracted += read
                                    onProgress(extracted, total)
                                }
                                read = sevenZ.read(buffer)
                            }
                        }
                        created += out
                    }
                    entry = sevenZ.nextEntry
                }
            }
            ExtractResult.Success(created.map { it.absolutePath })
        } catch (_: Exception) {
            created.forEach { it.delete() }
            ExtractResult.Failure(REASON_CORRUPT)
        }
    }

    /**
     * Resolves [entryName] inside [targetDir]: the canonical path must
     * stay under the target's canonical path — a `../` entry is refused
     * (contracts §11.2) and returns null.
     */
    fun resolveInside(targetDir: File, entryName: String): File? {
        val target = targetDir.canonicalFile
        val out = File(target, entryName).canonicalFile
        return if (out.path.startsWith(target.path + File.separator) || out == target) out else null
    }
}

/**
 * Post-process checksum verify (FR-3.11-01): streams the finished
 * file once and compares its SHA-256 with [expectedHash]. Never loads
 * the file into RAM.
 */
object ChecksumVerifier {
    suspend fun verify(file: File, expectedHash: String): Boolean =
        withContext(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                var read = input.read(buffer)
                while (read >= 0) {
                    if (read > 0) digest.update(buffer, 0, read)
                    read = input.read(buffer)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            actual.equals(expectedHash.lowercase(), ignoreCase = true)
        }
}
