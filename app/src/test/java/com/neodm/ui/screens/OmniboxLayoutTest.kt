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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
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
        // Scope to the editable field: after the tap the attached
        // card opens and the URL also appears in the page row (title
        // + URL) and the search row, so a bare text lookup matches
        // three nodes and the focus assertion fails on ambiguity.
        val field = composeRule.onNode(hasSetTextAction() and hasText(url))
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
    fun `ntp search bar shows its placeholder on a fresh state (sim run 4)`() {
        // Sim run 4 regression: the placeholder lived as a sibling
        // behind the field, and Compose's accessibility layer pruned
        // it (fully covered by the transparent field), so Maestro /
        // UiAutomator could not find the placeholder on the NTP even
        // though it rendered. A fresh NeoState() (no tabs, pageUrl
        // == null) is the NTP state: isPage=false, so the hero is the
        // dedicated 52dp search bar ("Search or enter URL", round-1
        // simplification) — its placeholder lives in the field's
        // decorationBox, the same framework-blessed pattern, so this
        // test still guards the regression. This test would have
        // caught it: the other tests here are all page-variant.
        val state = NeoState()
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        composeRule.onNodeWithText("Search or enter URL").assertIsDisplayed()
    }

    @Test
    fun `placeholder returns after tap then double erase to empty (sim run 3 S07)`() {
        // Run 3 beat 2: tap the short example.com URL, double-erase
        // to empty with the history dropdown open — the field was
        // provably empty (blank-query history rows rendering, pill
        // visually empty), yet no placeholder composed for 17 s. The
        // placeholder must come back whenever the field is blank.
        // Rendered with the Back button (canGoBack) showing, so the
        // pill is squeezed to the run-3 width; the recorded visits
        // keep the dropdown open on the blank query, as in the run.
        // Sim run 5 S07 (FIXED, round-1 simplification): this test
        // now ALSO runs at the collapse configuration — canGoBack =
        // true AND currentPageBlockedCount > 0 (blocked content),
        // the exact state that failed in run 5. Before the fix the
        // pill measured 126 dp while lock + shield + gaps + padding
        // took 134 dp, so the field measured 0 px and the placeholder
        // had nowhere to render (proven by probe: field bounds
        // 0,0,0,0). The fix (Home and Forward gone from the page
        // toolbar entirely; the shield out of the pill — a dot on the
        // lock now; omnibox weight 1f + a 48 dp floor) leaves the
        // field ~112 dp wide at 320 dp, so the placeholder must be
        // displayed after the double erase. The harness viewport is
        // 320 px effective (Robolectric's 320x470 display clips the
        // 360 dp box), which is exactly the collapsing width.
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
        // Centre tap: focus + cursor to the end, like Maestro's tap.
        field.performClick()
        field.assertIsFocused()
        // Let the 150 ms end-cursor re-apply fire before the first
        // erase, as in the run (the tap settled ~1.8 s before it).
        composeRule.mainClock.advanceTimeBy(500)
        // Double erase, 64 key presses each — the run-3 beat-2
        // sequence (eraseText: 64 twice). A press is a down + up pair
        // of hardware DEL keys, like Maestro sends. The presses
        // delete from the end; the rest are no-ops on the empty field.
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
