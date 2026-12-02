package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Round 2 behavioral sweep (spec 022, R2-2) — the toolbar security
 * indicator (spec 022 V-04, found by R2-4).
 *
 * Chrome shows a lock only on HTTPS; on HTTP it shows the "Not
 * secure" warning triangle. NeoDM showed the identical lock on both
 * — a misleading security indicator. The http leg FAILS until the
 * V-04 fix lands; the https leg pins the lock staying put.
 */
@RunWith(RobolectricTestRunner::class)
class OmniboxLockSweepTest {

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
    fun `http page shows Not secure warning instead of the lock`() {
        val state = pageState("http://example.com")
        composeRule.setContent { OmniboxBar(state, showLock = true) }
        composeRule.onNodeWithContentDescription("Not secure").assertIsDisplayed()
    }

    @Test
    fun `https page still shows the lock`() {
        val state = pageState("https://example.com")
        composeRule.setContent { OmniboxBar(state, showLock = true) }
        composeRule.onNodeWithContentDescription("Site info").assertIsDisplayed()
    }
}
