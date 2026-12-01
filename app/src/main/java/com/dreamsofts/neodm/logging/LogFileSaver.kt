package com.dreamsofts.neodm.logging

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore

/**
 * Spec 017 (§2): the Debug logs export destinations.
 *
 * Save goes to the public Downloads collection through MediaStore
 * (API 29+, the app's minSdk — no version branch needed). The share
 * sheet is the fallback when the MediaStore write fails, so the user
 * can still get the logs out.
 */

/** Saves [text] as [fileName] in Downloads. Null on failure. */
fun saveTextToDownloads(context: Context, fileName: String, text: String): Uri? = runCatching {
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
    }
    val uri = context.contentResolver
        .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
    context.contentResolver.openOutputStream(uri)?.use { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
    } ?: return@runCatching null
    uri
}.getOrNull()

/** Fallback when the MediaStore save fails: share the text through the system sheet. */
fun shareText(context: Context, fileName: String, text: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, fileName))
    }
}
