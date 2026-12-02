package com.dreamsofts.neodm.engine

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.InputStream
import java.io.OutputStream

/**
 * One published file, as MediaStore sees it (spec 025 UX-16).
 */
data class PublishedInfo(
    /** The MediaStore URI string (the row's `publishedUri` form). */
    val uri: String,
    val displayName: String,
    /** The MediaStore folder, e.g. `Download/` or `Download/Video/`. */
    val relativePath: String,
)

/**
 * The MediaStore half of the post-download file ops (spec 025 UX-16
 * — 1DM's per-row Decrypt / Merge split files): open a published
 * file, list a folder's published files, insert a new published
 * file from a stream. The pure transforms (AES decrypt, split merge)
 * are [PostDownloadFileOps]; the orchestration (row → op → result)
 * is the command layer. An interface so the command tests can fake
 * the store without a ContentResolver.
 */
interface PublishedFileOps {

    /** The published file behind [uri] (null when the entry is gone). */
    fun queryPublished(uri: String): PublishedInfo?

    /** Opens a published file for reading (null when it cannot be opened). */
    fun openInput(uri: String): InputStream?

    /** Every published file in a MediaStore folder (for split-part discovery). */
    fun listPublished(relativePath: String): List<PublishedInfo>

    /** Resolves a name collision in a folder (`name (1).ext`, …). */
    suspend fun resolveCollision(fileName: String, relativePath: String): String

    /**
     * Inserts a new published file and writes its bytes via [write].
     * Returns the new entry's URI string, or null when the insert
     * failed. A [write] failure deletes the pending entry and
     * rethrows, so a half-written file never stays behind.
     */
    suspend fun insertStream(
        relativePath: String,
        fileName: String,
        mimeType: String?,
        write: suspend (OutputStream) -> Unit,
    ): String?
}

/** The MediaStore implementation (API 29+; insert needs no storage permission). */
class MediaStorePublishedFileOps(
    context: Context,
    private val publisher: Publisher,
) : PublishedFileOps {
    private val contentResolver = context.contentResolver

    override fun queryPublished(uri: String): PublishedInfo? {
        return try {
            contentResolver.query(
                Uri.parse(uri),
                arrayOf(
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.RELATIVE_PATH,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.RELATIVE_PATH)
                PublishedInfo(
                    uri = uri,
                    displayName = cursor.getString(nameColumn) ?: return null,
                    relativePath = cursor.getString(pathColumn) ?: "Download/",
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun openInput(uri: String): InputStream? {
        return try {
            contentResolver.openInputStream(Uri.parse(uri))
        } catch (_: Exception) {
            null
        }
    }

    override fun listPublished(relativePath: String): List<PublishedInfo> {
        val folder = normalizeRelativePath(relativePath)
        val found = mutableListOf<PublishedInfo>()
        try {
            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.RELATIVE_PATH,
                ),
                "${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(folder),
                null,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameColumn) ?: continue
                    val id = cursor.getLong(idColumn)
                    val entryUri = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        id,
                    ).toString()
                    found += PublishedInfo(
                        uri = entryUri,
                        displayName = name,
                        relativePath = cursor.getString(pathColumn) ?: folder,
                    )
                }
            }
        } catch (_: Exception) {
            // A failed listing reads as "no parts" — the merge reports
            // NoSplitParts instead of crashing the row menu.
        }
        return found
    }

    override suspend fun resolveCollision(fileName: String, relativePath: String): String =
        runCatching { publisher.resolveCollision(fileName, relativePath) }.getOrDefault(fileName)

    override suspend fun insertStream(
        relativePath: String,
        fileName: String,
        mimeType: String?,
        write: suspend (OutputStream) -> Unit,
    ): String? {
        val folder = normalizeRelativePath(relativePath)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri: Uri = contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values,
        ) ?: return null
        try {
            contentResolver.openOutputStream(uri)?.use { out -> write(out) }
                ?: run {
                    contentResolver.delete(uri, null, null)
                    return null
                }
            val done = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            contentResolver.update(uri, done, null, null)
            return uri.toString()
        } catch (e: Exception) {
            // A failed write (wrong key, corrupt part) must not leave
            // a half-written pending entry behind.
            try {
                contentResolver.delete(uri, null, null)
            } catch (_: Exception) {
                // Best-effort cleanup.
            }
            throw e
        }
    }
}
