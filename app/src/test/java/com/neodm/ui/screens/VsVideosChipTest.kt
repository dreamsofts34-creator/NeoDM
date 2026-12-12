package com.neodm.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.vsengine.VsFormat
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsVideo
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * B17 (CP-BRW-3, P2-BRW-3): the floating Videos chip can be
 * dismissed, and it reappears when a new video is detected on the
 * tab.
 *
 * Before this fix the pill sat over the page area with no close
 * affordance, covering bottom-anchored controls (players, cookie
 * banners, shortener "Continue" buttons). The × dismisses it for
 * the currently detected set; the dismissal is keyed by the
 * videos' group keys, so a new detection (or a tab switch, which
 * re-sets the list) shows it again — detection is never hidden,
 * and the chip stays the only VS entry point.
 */
@RunWith(RobolectricTestRunner::class)
class VsVideosChipTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun video(groupKey: String) = VsVideo(
        groupKey = groupKey,
        title = "Clip",
        format = VsFormat.HLS,
        variants = listOf(VsStream(url = groupKey, title = "Clip", format = VsFormat.HLS)),
    )

    /** A loaded-page state: one tab showing [url] (the chip only renders on page tabs). */
    private fun pageState(url: String): NeoState {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = url))
        state.setCurrentTab("10", null)
        state.pageUrl = url
        return state
    }

    @Test
    fun `the chip dismisses and reappears when a new video is detected`() {
        val state = pageState("https://example.com/watch")
        val first = video("https://cdn.example.com/a.m3u8")
        state.setVsVideos(listOf(first))
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        composeRule.onNodeWithText("Videos").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        composeRule.onNodeWithText("Videos").assertDoesNotExist()
        // Re-setting the same detected set does not bring it back.
        state.setVsVideos(listOf(first))
        composeRule.onNodeWithText("Videos").assertDoesNotExist()
        // A new video on the tab brings it back.
        state.setVsVideos(listOf(first, video("https://cdn.example.com/b.m3u8")))
        composeRule.onNodeWithText("Videos").assertIsDisplayed()
    }

    @Test
    fun `the chip hides when the tab has no videos`() {
        val state = pageState("https://example.com/watch")
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
        composeRule.onNodeWithText("Videos").assertDoesNotExist()
    }
}
