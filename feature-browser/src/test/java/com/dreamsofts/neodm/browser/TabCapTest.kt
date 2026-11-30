package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.runtime.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tab-cap + suspension-order unit tests (Phase 4.6, T056; FR-438/FR-444,
 * contracts §6.2). Pure JVM — the policy is a pure function over tab
 * data; the Room persistence + WebView suspension live in `Tabs.kt`
 * (lane 4A) and are proven on-device.
 */
class TabCapTest {

    private fun tab(
        id: String,
        lastActiveAt: Long,
        pinned: Boolean = false,
        suspended: Boolean = false,
    ) = TabInfo(
        id = id,
        url = "https://example.com/$id",
        title = id,
        lastActiveAt = lastActiveAt,
        pinned = pinned,
        suspended = suspended,
    )

    @Test
    fun liveCapMatchesDeviceTier() {
        assertEquals(2, TabSuspensionPolicy.liveCap(DeviceTier.LOW))
        assertEquals(4, TabSuspensionPolicy.liveCap(DeviceTier.MID))
        assertEquals(8, TabSuspensionPolicy.liveCap(DeviceTier.HIGH))
    }

    @Test
    fun excessTabsSuspendLruFirst() {
        val tabs = listOf(
            tab("oldest", lastActiveAt = 100),
            tab("middle", lastActiveAt = 200),
            tab("newest", lastActiveAt = 300),
        )
        val toSuspend = TabSuspensionPolicy.selectToSuspend(tabs, liveCap = 2)
        assertEquals(listOf("oldest"), toSuspend.map { it.id })
    }

    @Test
    fun pinnedTabsSuspendLast() {
        val tabs = listOf(
            tab("pinned-old", lastActiveAt = 100, pinned = true),
            tab("plain-old", lastActiveAt = 150),
            tab("plain-new", lastActiveAt = 200),
        )
        // Cap 1: the plain tabs go first (oldest first); the pinned tab
        // is suspended only when nothing else can go.
        val toSuspend = TabSuspensionPolicy.selectToSuspend(tabs, liveCap = 1)
        assertEquals(listOf("plain-old", "plain-new"), toSuspend.map { it.id })
    }

    @Test
    fun alreadySuspendedTabsAreNotSelectedAgain() {
        val tabs = listOf(
            tab("suspended", lastActiveAt = 100, suspended = true),
            tab("live-old", lastActiveAt = 200),
            tab("live-new", lastActiveAt = 300),
        )
        val toSuspend = TabSuspensionPolicy.selectToSuspend(tabs, liveCap = 1)
        assertEquals(listOf("live-old"), toSuspend.map { it.id })
    }

    @Test
    fun exceptIdIsNeverSelected() {
        val tabs = listOf(
            tab("oldest", lastActiveAt = 100),
            tab("newest", lastActiveAt = 300),
        )
        // Cap 1 with the oldest exempt: the newest suspends instead.
        val toSuspend = TabSuspensionPolicy.selectToSuspend(tabs, liveCap = 1, exceptId = "oldest")
        assertEquals(listOf("newest"), toSuspend.map { it.id })
    }

    @Test
    fun underCapNothingSuspends() {
        val tabs = listOf(tab("a", 100), tab("b", 200))
        assertTrue(TabSuspensionPolicy.selectToSuspend(tabs, liveCap = 4).isEmpty())
    }

    @Test
    fun suspensionPreservesRestoreState() {
        val original = TabInfo(
            id = "t1",
            url = "https://example.com/article",
            title = "Article",
            scrollX = 0,
            scrollY = 1234,
            formState = "{\"q\":\"neo\"}",
            lastActiveAt = 500,
        )
        val suspended = TabSuspensionPolicy.suspend(original)
        assertTrue(suspended.suspended)
        // Restore (URL + scroll + form state) is intact — FR-437/FR-438.
        assertEquals("https://example.com/article", suspended.url)
        assertEquals(1234, suspended.scrollY)
        assertEquals("{\"q\":\"neo\"}", suspended.formState)
    }

    @Test
    fun restoreReactivatesWithoutLosingState() {
        val suspended = TabSuspensionPolicy.suspend(tab("t1", 100).copy(scrollY = 800))
        val restored = TabSuspensionPolicy.restore(suspended)
        assertTrue(!restored.suspended)
        assertEquals(800, restored.scrollY)
    }
}
