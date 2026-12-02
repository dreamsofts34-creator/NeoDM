package com.dreamsofts.neodm.quickaccess

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import com.dreamsofts.neodm.R
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Foreground clipboard prompt + share target (Phase 3.12, FR-3.12-01/02/03,
 * contracts §12.1, T081).
 *
 * Rules (Decision 3.12-1):
 * - The clipboard is read ONLY while the app is in the foreground
 *   (Android 10+ forbids background reads; the prompt fires only on
 *   foreground with a URL on the clipboard). The single read site is
 *   [ClipboardReader.readForeground], called from the activity's
 *   `onResume` and from the foreground clipboard listener (spec 025
 *   G2 §11 — registered in `onResume`, unregistered in `onPause`,
 *   gated by the `clipboardCapture` pref, default OFF) — never from a
 *   service, worker, or background path. There is exactly one
 *   clipboard listener in the app (that one, in MainActivity).
 * - The prompt offers exactly the copied URL, on one line; dismissing
 *   never repeats for that URL (the dismissed set is persisted).
 * - The share target ("Add to NeoDM") takes ACTION_SEND text/plain
 *   and routes the URL into the same probe-then-add flow as 3.1.1
 *   (the Add sheet) — it never adds silently.
 */
object ClipboardPromptDecider {
    private val URL_REGEX = Regex("""(https?|ftp)://[^\s"'<>]+""")
    private val TRAILING_PUNCT = Regex("""[.,);!?]+$""")

    /** The first URL in the text, or null. */
    fun extractUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL_REGEX.find(text) ?: return null
        return TRAILING_PUNCT.replace(match.value, "")
    }

    /**
     * The URL to offer, or null: only in the foreground, only for a
     * URL, never for a dismissed URL.
     */
    fun shouldPrompt(
        clipboardText: String?,
        isForeground: Boolean,
        dismissedUrls: Set<String>,
    ): String? {
        if (!isForeground) return null
        val url = extractUrl(clipboardText) ?: return null
        if (url in dismissedUrls) return null
        return url
    }
}

/**
 * The ONLY clipboard read in the app. Call only from the activity's
 * `onResume` or from the foreground clipboard listener (both
 * foreground, both pref-gated — see the file header). Returns the
 * clipped text, or null when the clipboard is empty or holds
 * something else.
 */
class ClipboardReader(private val context: Context) {
    fun readForeground(): String? {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return null
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()
    }
}

/**
 * The ONLY clipboard write in the app (Phase 7.7, T071). The
 * Muse-connect screen copies the pairing link/key on an explicit user
 * tap — a write, never a read: no clip read here, no listener
 * anywhere. It lives in this file because [ClipboardPromptTest] greps
 * the tree: clipboard access is confined to this one file.
 */
object ClipboardWriter {
    fun copy(context: Context, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("NeoDM", text))
    }
}

/** Persisted set of dismissed clipboard URLs (never re-prompted). */
private val Context.clipboardDataStore: DataStore<Preferences> by preferencesDataStore(name = "clipboard")

class ClipboardDismissStore(private val context: Context) {
    private val key = stringSetPreferencesKey("dismissed_urls")

    val dismissedUrls: Flow<Set<String>> =
        context.clipboardDataStore.data.map { it[key] ?: emptySet() }

    suspend fun dismiss(url: String) {
        context.clipboardDataStore.edit { prefs ->
            prefs[key] = (prefs[key] ?: emptySet()) + url
        }
    }
}

/** The share target's intent handling: ACTION_SEND text/plain → the URL. */
object ShareIntent {
    fun extractSharedUrl(intent: Intent): String? {
        if (intent.action != Intent.ACTION_SEND) return null
        if (intent.type != "text/plain") return null
        return ClipboardPromptDecider.extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
    }
}

/** One-line prompt: the URL, Add, and a dismiss button. */
@Composable
fun ClipboardPromptBanner(
    url: String,
    onAdd: (String) -> Unit,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = url,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { onAdd(url) }) { Text(stringResource(R.string.common_add)) }
        TextButton(onClick = { onDismiss(url) }) { Text(stringResource(R.string.common_dismiss)) }
    }
}
