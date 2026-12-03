package com.dreamsofts.neodm.fulguris.browser

import com.dreamsofts.neodm.fulguris.view.UrlInitializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Crash-loop guard (spec 025 §13): on a crash-flagged start the
 * tab that was current when the previous process died is dropped
 * from the restored session instead of being re-loaded — otherwise
 * the restore loads the crashing URL again and the app loops on
 * open. [dropCrashedCurrentTab] is the pure rule; the manager wires
 * it into `initializeTabs()` from `SafeMode.lastStartCrashed`.
 *
 * Pure JVM tests (no tab manager fixture): the initializers are
 * plain [UrlInitializer]s, identified by URL.
 */
@RunWith(RobolectricTestRunner::class)
class CrashRestoreDropTest {

    private fun tabs(vararg urls: String) = urls.map { UrlInitializer(it) }

    @Test
    fun `drops the last-recent tab and keeps the rest in order`() {
        val initializers = tabs(
            "https://example.com/a",
            "https://example.com/b",
            "https://www.google.com/search?q=test",
        )
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0, 1, 2))
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            kept.map { it.url() },
        )
        assertEquals(listOf(0, 1), recent)
    }

    @Test
    fun `dropping the only tab leaves an empty restore`() {
        val initializers = tabs("https://www.google.com/search?q=test")
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0))
        assertTrue(kept.isEmpty())
        assertTrue(recent.isEmpty())
    }

    @Test
    fun `indices above the dropped tab decrement`() {
        val initializers = tabs(
            "https://example.com/a",
            "https://www.google.com/search?q=test",
            "https://example.com/c",
            "https://example.com/d",
        )
        // The current tab is index 1 (recent order is not switcher
        // order — the last recent entry is the current tab).
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0, 2, 3, 1))
        assertEquals(
            listOf(
                "https://example.com/a",
                "https://example.com/c",
                "https://example.com/d",
            ),
            kept.map { it.url() },
        )
        assertEquals(listOf(0, 1, 2), recent)
    }

    @Test
    fun `empty recent indices change nothing`() {
        val initializers = tabs("https://example.com/a", "https://example.com/b")
        val (kept, recent) = dropCrashedCurrentTab(initializers, emptyList())
        assertEquals(initializers.map { it.url() }, kept.map { it.url() })
        assertTrue(recent.isEmpty())
    }

    @Test
    fun `a -1 current index changes nothing`() {
        // -1 is the persisted marker for a tab that left the
        // savable list (see `saveCurrentSession`); it must not
        // drop anything.
        val initializers = tabs("https://example.com/a", "https://example.com/b")
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0, -1))
        assertEquals(initializers.map { it.url() }, kept.map { it.url() })
        assertEquals(listOf(0, -1), recent)
    }

    @Test
    fun `an out-of-range current index changes nothing`() {
        val initializers = tabs("https://example.com/a", "https://example.com/b")
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0, 7))
        assertEquals(initializers.map { it.url() }, kept.map { it.url() })
        assertEquals(listOf(0, 7), recent)
    }
}
