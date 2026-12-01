package com.dreamsofts.neodm.quickaccess

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Clipboard prompt tests (Phase 3.12, SC-3.12.1, T080).
 *
 * Pure decider legs + grep legs proving there is no clipboard read
 * while backgrounded: the single `getPrimaryClip` call site lives in
 * `ClipboardReader.readForeground`, called only from the activity's
 * `onResume`, and no clipboard listener exists anywhere.
 *
 * Runs under Robolectric: the share-intent leg touches android.content
 * .Intent#setType, which plain JUnit cannot mock (isReturnDefaultValues
 * is false) — Robolectric shadows it. The grep legs still work: the
 * working directory stays the module dir under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class ClipboardPromptTest {

    @Test
    fun `copy URL then foreground prompts with exactly that URL`() {
        val url = "https://example.com/files/big.zip"
        assertEquals(
            url,
            ClipboardPromptDecider.shouldPrompt(
                clipboardText = "get it here: $url thanks",
                isForeground = true,
                dismissedUrls = emptySet(),
            ),
        )
    }

    @Test
    fun `non-URL text never prompts`() {
        assertNull(
            ClipboardPromptDecider.shouldPrompt(
                clipboardText = "hello world, no link here",
                isForeground = true,
                dismissedUrls = emptySet(),
            ),
        )
        assertNull(
            ClipboardPromptDecider.shouldPrompt(
                clipboardText = null,
                isForeground = true,
                dismissedUrls = emptySet(),
            ),
        )
    }

    @Test
    fun `dismiss never repeats for that URL`() {
        val url = "https://example.com/a.zip"
        val dismissed = setOf(url)
        assertNull(
            ClipboardPromptDecider.shouldPrompt(
                clipboardText = url,
                isForeground = true,
                dismissedUrls = dismissed,
            ),
        )
        // A different URL still prompts.
        assertEquals(
            "https://example.com/b.zip",
            ClipboardPromptDecider.shouldPrompt(
                clipboardText = "https://example.com/b.zip",
                isForeground = true,
                dismissedUrls = dismissed,
            ),
        )
    }

    @Test
    fun `no prompt while backgrounded`() {
        assertNull(
            ClipboardPromptDecider.shouldPrompt(
                clipboardText = "https://example.com/a.zip",
                isForeground = false,
                dismissedUrls = emptySet(),
            ),
        )
    }

    @Test
    fun `no clipboard read while backgrounded - grep`() {
        val moduleDir = File(System.getProperty("user.dir"))
        val mainTree = File(moduleDir, "src/main/java")
        // The Android system clipboard (the import, the service lookup,
        // or the read). Compose's LocalClipboardManager is a different
        // API (the UI's copy/paste in NeoDmApp / SubScreens) — it does
        // not contain these strings, so it is not a false positive.
        val clipboardFiles = mainTree.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter {
                val text = it.readText()
                text.contains("android.content.ClipboardManager") ||
                    text.contains("CLIPBOARD_SERVICE") ||
                    text.contains("getPrimaryClip")
            }
            .toList()
        // The clipboard is touched in exactly two files:
        // ClipboardPrompt.kt (the foreground-only reader) and
        // OmniboxBar.kt (Chrome's "Text you copied": the clipboard is
        // read when the omnibox gains focus — a foreground,
        // user-initiated gesture, never a background read).
        assertEquals(
            "ClipboardManager must appear in exactly these files",
            listOf("ClipboardPrompt.kt", "OmniboxBar.kt"),
            clipboardFiles.map { it.name }.sorted(),
        )
        val text = File(
            mainTree,
            "com/dreamsofts/neodm/quickaccess/ClipboardPrompt.kt",
        ).readText()
        // Exactly one read, inside the foreground-only reader.
        // (Kotlin property syntax: `clipboard.primaryClip` compiles to
        // getPrimaryClip() — the source text holds "primaryClip".)
        assertEquals(1, text.split("primaryClip").size - 1)
        assertTrue(text.contains("fun readForeground()"))
        // OmniboxBar's single read is foreground-guarded: it sits
        // inside onFocusChanged, in the `isFocused` branch (the user
        // tapped the omnibox) — never on a background path.
        val omniboxText = File(
            mainTree,
            "com/neodm/ui/screens/OmniboxBar.kt",
        ).readText()
        assertEquals(1, omniboxText.split("primaryClip").size - 1)
        val focusIdx = omniboxText.indexOf("if (focusState.isFocused)")
        val clipIdx = omniboxText.indexOf("CLIPBOARD_SERVICE")
        assertTrue("omnibox clipboard read must be inside the focus-gained branch", focusIdx >= 0 && clipIdx > focusIdx)
        // No background listener anywhere in the app.
        val listenerHits = mainTree.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("addPrimaryClipChangedListener") }
            .toList()
        assertTrue("no clipboard change listener may exist", listenerHits.isEmpty())
        // No clipboard use in services or workers.
        val serviceTree = File(mainTree, "com/dreamsofts/neodm/service")
        val workerHits = serviceTree.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("ClipboardManager") }
            .toList()
        assertTrue(workerHits.isEmpty())
    }

    @Test
    fun `share intent extracts the URL`() {
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, "check this out https://example.com/x.zip")
        }
        assertEquals("https://example.com/x.zip", ShareIntent.extractSharedUrl(intent))
        // Not a share intent: nothing.
        val other = android.content.Intent(android.content.Intent.ACTION_VIEW)
        assertNull(ShareIntent.extractSharedUrl(other))
    }
}
