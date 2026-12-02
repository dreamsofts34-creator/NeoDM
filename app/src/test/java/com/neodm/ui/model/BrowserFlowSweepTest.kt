package com.neodm.ui.model

import com.neodm.ui.screens.tabCountLabel
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Round 2 behavioral sweep (spec 022, R2-2) — pure-function legs.
 *
 * The host-level legs (find re-run on navigation, the toolbar lock)
 * live in [com.dreamsofts.neodm.neo.BrowserFindSweepTest] and
 * [com.neodm.ui.screens.OmniboxLockSweepTest] — this file covers the
 * legs that need no engine or Compose: the tab-count label (spec 021
 * B-14, Chrome's ":D" at 100+ tabs) and the find-bar state contract.
 */
class BrowserFlowSweepTest {

    @Test
    fun `tabCountLabel shows the plain count below 100`() {
        assertEquals("0", tabCountLabel(0))
        assertEquals("1", tabCountLabel(1))
        assertEquals("9", tabCountLabel(9))
        assertEquals("99", tabCountLabel(99))
    }

    @Test
    fun `tabCountLabel shows Chrome's smiley at 100 and above`() {
        assertEquals(":D", tabCountLabel(100))
        assertEquals(":D", tabCountLabel(101))
        assertEquals(":D", tabCountLabel(250))
    }

    @Test
    fun `openFindBar resets the find counts`() {
        val state = NeoState()
        state.findQuery = "example"
        state.onFindResult(3, 12, true)
        state.openFindBar()
        assertEquals("", state.findQuery)
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
        assertEquals(true, state.findFound)
    }

    @Test
    fun `closeFindBar clears the query and the counts`() {
        val state = NeoState()
        state.findQuery = "example"
        state.onFindResult(3, 12, true)
        state.closeFindBar()
        assertEquals(false, state.findBarOpen)
        assertEquals("", state.findQuery)
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
    }

    // Spec 022 (S-4 / A-02): incognito rows are hidden from the list
    // once no incognito tab is open — they still download, they just
    // never enter history.
    private fun download(id: Long, name: String, incognito: Boolean) =
        Download(id = id, name = name, ext = "mp4", sizeMb = 10f, progress = 50f, status = DlStatus.Running, incognito = incognito)

    @Test
    fun `updateDownloads hides incognito rows when no incognito tab is open`() {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = "https://example.com"))
        state.updateDownloads(
            listOf(download(1, "normal.mp4", incognito = false), download(2, "private.mp4", incognito = true)),
        )
        assertEquals(listOf(1L), state.downloads.map { it.id })
    }

    @Test
    fun `updateDownloads shows incognito rows while an incognito tab is open`() {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = "https://example.com"))
        state.tabs.add(BrowserTab(id = 2, title = "Private", engineTabId = "11", url = "https://example.com", isIncognito = true))
        state.updateDownloads(
            listOf(download(1, "normal.mp4", incognito = false), download(2, "private.mp4", incognito = true)),
        )
        assertEquals(listOf(1L, 2L), state.downloads.map { it.id })
    }

    @Test
    fun `updateDownloads hides incognito rows again once the last incognito tab closes`() {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 2, title = "Private", engineTabId = "11", url = "https://example.com", isIncognito = true))
        val rows = listOf(download(1, "normal.mp4", incognito = false), download(2, "private.mp4", incognito = true))
        state.updateDownloads(rows)
        assertEquals(listOf(1L, 2L), state.downloads.map { it.id })
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = "https://example.com"))
        state.updateDownloads(rows)
        assertEquals(listOf(1L), state.downloads.map { it.id })
    }
}
