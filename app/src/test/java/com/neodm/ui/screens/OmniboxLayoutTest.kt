package com.neodm.ui.screens

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Omnibox layout tests (spec 020, Bug 1 — Beta.3 device report).
 *
 * On a loaded page the toolbar omnibox showed neither the URL nor
 * the placeholder, and tapping never focused it: the page-variant
 * pill packs four 44dp icons (lock, star, mic, reload) + the text
 * field, and on phone width the icons starve the field to zero
 * room (4 x 44dp + spacing + padding = 246dp fixed inside a pill
 * that gets ~170dp on a 360dp phone). These tests render the real
 * [BrowserScreen] in a 360dp-wide box — the phone viewport — and
 * assert the URL is visible and the field is editable.
 */
@RunWith(RobolectricTestRunner::class)
class OmniboxLayoutTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** A loaded-page state: one tab showing [url]. */
    private fun pageState(url: String): NeoState {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = url))
        state.setCurrentTab("10", null)
        state.pageUrl = url
        return state
    }

    @Test
    fun `page omnibox shows the URL at phone width`() {
        val url = "https://example.com/series"
        val state = pageState(url)
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        composeRule.onNodeWithText(url).assertIsDisplayed()
    }

    @Test
    fun `page omnibox is editable at phone width`() {
        val url = "https://example.com/series"
        val state = pageState(url)
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        // Scope to the editable field by its test tag: after the tap
        // the field blanks (Chrome tap-blank) and the URL also
        // appears in the page row (title + URL) and the search row,
        // so a bare text lookup matches three nodes and a
        // hasText(url) matcher goes stale once the field blanks.
        val field = composeRule.onNodeWithTag("omnibox-field")
        field.assertIsDisplayed()
        field.assertHasClickAction()
        field.performClick()
        field.assertIsFocused()
    }

    @Test
    fun `page omnibox shows the placeholder while the destination has not landed`() {
        val state = pageState("https://example.com/series")
        // A target=_blank tab in flight (spec 020): no URL yet, but
        // the page — and its toolbar — is shown, so the bar must
        // still offer its placeholder instead of a blank pill.
        state.pageUrl = null
        state.pageTabPending = true
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        composeRule.onNodeWithText("Search or type a URL").assertIsDisplayed()
    }

    @Test
    fun `ntp fakebox shows its placeholder on a fresh state (Lane G4)`() {
        // Lane G4: the NTP toolbar IS the omnibox — the fakebox pill
        // ("Search Google or type URL", round-1's "Search or enter
        // URL" hero bar is gone). A fresh NeoState() (no tabs,
        // pageUrl == null) is the NTP state. The placeholder lives
        // in the fakebox's Text (a display pill, not a field) — the
        // sim run 4 regression (a pruned sibling placeholder) cannot
        // recur here because there is no field on the NTP until the
        // fakebox is tapped.
        val state = NeoState()
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        composeRule.onNodeWithText("Search Google or type URL").assertIsDisplayed()
        composeRule.onNodeWithText("Search or enter URL").assertDoesNotExist()
    }

    @Test
    fun `placeholder returns after tap blanks the field and the query is erased (Lane G4)`() {
        // Lane G4: tapping the omnibox blanks the field at once (the
        // old cursor-at-end + double-erase flow is gone) — the
        // placeholder must show immediately after the tap, and again
        // after a typed query is erased to empty. Rendered with the
        // run-3 collapse configuration — canGoBack = true AND
        // currentPageBlockedCount > 0 — the exact state that failed
        // in run 5 (the pill measured 126 dp while lock + shield +
        // gaps + padding took 134 dp). The fix (Back gone from the
        // page toolbar entirely; the shield out of the pill — a dot
        // on the lock now; omnibox weight 1f + a 48 dp floor) leaves
        // the field room at 320 dp, so the placeholder must be
        // displayed after the erase. The harness viewport is 320 px
        // effective (Robolectric's 320x470 display clips the 360 dp
        // box), which is exactly the collapsing width.
        val url = "https://example.com/"
        val state = pageState(url)
        state.canGoBack = true
        state.currentPageBlockedCount = 3
        state.recordVisit("https://www.google.com/search?q=example+domain", "Google Search")
        state.recordVisit(
            "https://www.google.com/search?q=example+domain&sei=8g8Ta7qyGvON8L0PzLevmAM",
            "example domain - Google Search",
        )
        state.recordVisit("https://example.com/", "Example Domain")
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        val field = composeRule.onNode(hasSetTextAction())
        composeRule.onNodeWithText(url).assertIsDisplayed()
        // Centre tap: focus blanks the field (Lane G4) — the
        // placeholder shows at once, no erase needed.
        field.performClick()
        field.assertIsFocused()
        composeRule.onNodeWithText("Search or type a URL").assertIsDisplayed()
        // Type a query, then erase it all — the placeholder comes
        // back. Double erase, 64 key presses each — the run-3
        // beat-2 sequence (eraseText: 64 twice). A press is a down
        // + up pair of hardware DEL keys, like Maestro sends. The
        // presses delete from the end; the rest are no-ops on the
        // empty field.
        field.performTextInput("example")
        composeRule.onNode(hasSetTextAction() and hasText("example")).assertIsDisplayed()
        fun backspace() {
            field.performKeyPress(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_DEL)))
            field.performKeyPress(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_DEL)))
        }
        repeat(64) { backspace() }
        repeat(64) { backspace() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Search or type a URL").assertIsDisplayed()
    }
}
