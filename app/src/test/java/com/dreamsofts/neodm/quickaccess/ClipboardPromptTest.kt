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
 * `onResume` and from the foreground clipboard listener (spec 025 G2
 * §11 — registered in `onResume`, unregistered in `onPause`, gated
 * by the `clipboardCapture` pref, default OFF), and exactly one
 * clipboard listener exists anywhere (that one, in MainActivity).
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
        // API (the UI's copy/paste in NeoDmApp / SubScreens, the editor
        // Paste button, the Downloads export Copy) — it does not
        // contain these strings, so it is not a false positive.
        val clipboardFiles = mainTree.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter {
                val text = it.readText()
                text.contains("android.content.ClipboardManager") ||
                    text.contains("CLIPBOARD_SERVICE") ||
                    text.contains("getPrimaryClip")
            }
            .toList()
        // The clipboard is touched in exactly three files:
        // ClipboardPrompt.kt (the foreground-only reader + writer)
        // and OmniboxBar.kt (Chrome's "Text you copied": the clipboard
        // is read when the omnibox gains focus — a foreground,
        // user-initiated gesture, never a background read), and
        // MainActivity.kt (spec 025 G2 §11: the foreground clipboard
        // listener + the onResume read — both go through the same
        // ClipboardReader.readForeground, both pref-gated).
        assertEquals(
            "ClipboardManager must appear in exactly these files",
            listOf("ClipboardPrompt.kt", "MainActivity.kt", "OmniboxBar.kt"),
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
        // Spec 025 G2 (§11): MainActivity holds the ONE clipboard
        // listener in the app, and it is foreground-only by lifecycle:
        // registered in onResume, unregistered in onPause, so it can
        // only fire while the app is foregrounded. Every read there
        // goes through ClipboardReader.readForeground() (no direct
        // primaryClip in the file), and both call sites are gated by
        // the clipboardCapture pref (default OFF).
        val mainText = File(
            mainTree,
            "com/dreamsofts/neodm/MainActivity.kt",
        ).readText()
        assertEquals(0, mainText.split("primaryClip").size - 1)
        assertEquals(1, mainText.split("addPrimaryClipChangedListener").size - 1)
        val onResumeIdx = mainText.indexOf("override fun onResume()")
        val addIdx = mainText.indexOf("addPrimaryClipChangedListener")
        val onPauseIdx = mainText.indexOf("override fun onPause()")
        val removeIdx = mainText.indexOf("removePrimaryClipChangedListener")
        assertTrue("listener must be registered in onResume", onResumeIdx >= 0 && addIdx > onResumeIdx && addIdx < onPauseIdx)
        assertTrue("listener must be unregistered in onPause", onPauseIdx >= 0 && removeIdx > onPauseIdx)
        assertTrue("listener + onResume read must be pref-gated", mainText.contains("clipboardCapture"))
        // Exactly one clipboard listener exists anywhere in the app.
        val listenerHits = mainTree.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("addPrimaryClipChangedListener") }
            .toList()
        assertEquals(
            "exactly one clipboard listener may exist",
            listOf("MainActivity.kt"),
            listenerHits.map { it.name },
        )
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
