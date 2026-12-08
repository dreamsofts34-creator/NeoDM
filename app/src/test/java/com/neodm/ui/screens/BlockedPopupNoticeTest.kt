package com.neodm.ui.screens

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.NeoDmApp
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Blocked pop-up notice persistence (spec 025 Gap 13 / re-audit
 * R-3, 2026-12-03): the notice used to auto-dismiss after 8 s
 * (`NeoDmApp`'s `LaunchedEffect` + `delay(8000)`), which dropped
 * the held pop-up with it — and the transport was a single slot, so
 * a second blocked pop-up overwrote the first. The notice is now
 * persistent until the user acts on it, and held pop-ups queue
 * FIFO with a count in the notice. The queue itself is pinned at
 * the host level in [FulgurisBrowserHandoffTest]; these tests pin
 * the notice side: no auto-dismiss on the (faked) clock, the
 * Dismiss action, and the queued count.
 */
@RunWith(RobolectricTestRunner::class)
class BlockedPopupNoticeTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `blocked pop-up notice does not auto-dismiss after 8 seconds`() {
        val state = NeoState()
        state.showBlockedPopup("example.com", "https://example.com/pop")
        // Freeze the test clock: nothing advances unless this test
        // advances it — no real 8 s sleep anywhere.
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { NeoDmApp(state) }
        composeRule.onNodeWithText("Pop-up blocked · example.com").assertIsDisplayed()
        // Past the old 8 s auto-dismiss (and well past it): the
        // notice is still there — it leaves only on user action.
        composeRule.mainClock.advanceTimeBy(30_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pop-up blocked · example.com").assertIsDisplayed()
        // ... and the user can still act on it afterwards.
        // Un-freeze the clock for the interaction half: with the
        // clock frozen the Dismiss removal frame is only pumped
        // when the main looper happens to run it (a manual frame
        // advance + waitForIdle proved flaky in this test, and
        // waitUntil on the node leaving never fires at all — both
        // verified by a scratch diag test 2026-12-08). With
        // auto-advance on, frames pump continuously and the node
        // leaves deterministically after the click.
        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertNull(
            "Dismiss must clear the notice state",
            state.blockedPopupDomain,
        )
        composeRule.onNodeWithText("Pop-up blocked · example.com").assertDoesNotExist()
    }

    @Test
    fun `blocked pop-up notice shows the queued count`() {
        val state = NeoState()
        state.showBlockedPopup("example.com", "https://example.com/pop", queuedCount = 2)
        composeRule.setContent { NeoDmApp(state) }
        composeRule.onNodeWithText("Pop-up blocked · example.com").assertIsDisplayed()
        composeRule.onNodeWithText("2 more pop-ups blocked").assertIsDisplayed()
    }

    @Test
    fun `blocked pop-up notice shows the singular count for one queued pop-up`() {
        val state = NeoState()
        state.showBlockedPopup("example.com", "https://example.com/pop", queuedCount = 1)
        composeRule.setContent { NeoDmApp(state) }
        composeRule.onNodeWithText("1 more pop-up blocked").assertIsDisplayed()
    }
}
