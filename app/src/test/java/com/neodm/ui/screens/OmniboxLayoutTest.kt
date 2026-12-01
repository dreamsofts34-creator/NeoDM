package com.neodm.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
        val field = composeRule.onNodeWithText(url)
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
}
