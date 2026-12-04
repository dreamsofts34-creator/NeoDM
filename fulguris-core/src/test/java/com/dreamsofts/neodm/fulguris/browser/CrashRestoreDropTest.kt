package com.dreamsofts.neodm.fulguris.browser

import android.graphics.Bitmap
import android.os.Bundle
import com.dreamsofts.neodm.fulguris.view.FreezableBundleInitializer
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

    // Sim run 2 S08: a current tab whose persisted model is the
    // target-only form (no committed WebView bundle — a navigation
    // was in flight when the process died) is exempt from the drop:
    // its restore re-loads the URL, so it cannot be the crash loop.
    private fun frozenTab(url: String, webView: Bundle?) =
        FreezableBundleInitializer(
            TabModel(
                url, "Title", false, false,
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                "", false, webView,
            ),
        )

    @Test
    fun `a target-only current tab with no committed bundle is kept`() {
        // The S08 shape exactly: one tab, killed mid-load to
        // github.com, persisted with no bundle.
        val initializers = listOf(frozenTab("https://github.com", null))
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0))
        assertEquals(listOf("https://github.com"), kept.map { it.url() })
        assertEquals(listOf(0), recent)
    }

    @Test
    fun `a target-only current tab is kept among committed tabs`() {
        val initializers = listOf(
            frozenTab("https://example.com/a", Bundle()),
            frozenTab("https://github.com", null),
        )
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0, 1))
        assertEquals(
            listOf("https://example.com/a", "https://github.com"),
            kept.map { it.url() },
        )
        assertEquals(listOf(0, 1), recent)
    }

    @Test
    fun `a current tab WITH a committed bundle is still dropped`() {
        val initializers = listOf(
            frozenTab("https://example.com/a", Bundle()),
            frozenTab("https://github.com", Bundle()),
        )
        val (kept, recent) = dropCrashedCurrentTab(initializers, listOf(0, 1))
        assertEquals(listOf("https://example.com/a"), kept.map { it.url() })
        assertEquals(listOf(0), recent)
    }
}

/**
 * Phone-failure audit (spec 025, 2026-12-03): the restore switch
 * must always select a real tab. The persisted current index is the
 * last recent entry when valid; a stale file (a -1 written before
 * the `recentIndicesFor` fix, or an out-of-range index) falls back
 * to the last tab instead of selecting nothing — the old
 * `tabChanged(savedRecentTabsIndices.last())` with a -1 last entry
 * returned early and the app opened with NO tab selected.
 */
@RunWith(RobolectricTestRunner::class)
class RestoreCurrentIndexTest {

    @Test
    fun `valid last recent index wins`() {
        assertEquals(1, resolveRestoreCurrentIndex(listOf(0, 2, 1), 3))
    }

    @Test
    fun `a -1 last index falls back to the last tab`() {
        assertEquals(2, resolveRestoreCurrentIndex(listOf(0, -1), 3))
    }

    @Test
    fun `an out-of-range last index falls back to the last tab`() {
        assertEquals(1, resolveRestoreCurrentIndex(listOf(0, 7), 2))
    }

    @Test
    fun `empty recent indices fall back to the last tab`() {
        assertEquals(2, resolveRestoreCurrentIndex(emptyList(), 3))
    }

    @Test
    fun `no tabs resolves to -1`() {
        assertEquals(-1, resolveRestoreCurrentIndex(listOf(0), 0))
    }
}

/**
 * Phone-failure audit (spec 025, 2026-12-03): the persisted recent
 * indices never contain -1. A recent tab with no savable position
 * (a retried crashed tab, `excludeFromSession`) is dropped from the
 * list instead of persisting as -1 — the -1 defeated the crash-loop
 * drop and the restore switch.
 */
@RunWith(RobolectricTestRunner::class)
class RecentIndicesForTest {

    @Test
    fun `recent order is preserved with savable positions`() {
        assertEquals(listOf(2, 0, 1), recentIndicesFor(listOf("a", "b", "c"), listOf("c", "a", "b")))
    }

    @Test
    fun `an unsavable recent tab is dropped, not written as -1`() {
        // "x" is recent (a retried crashed tab) but not savable.
        assertEquals(listOf(0, 1), recentIndicesFor(listOf("a", "b"), listOf("a", "x", "b")))
    }

    @Test
    fun `an all-unsavable recent list persists empty`() {
        assertEquals(emptyList<Int>(), recentIndicesFor(listOf("a"), listOf("x", "y")))
    }
}
