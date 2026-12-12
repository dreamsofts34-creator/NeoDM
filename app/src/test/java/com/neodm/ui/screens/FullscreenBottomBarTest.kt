package com.neodm.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.NeoDmApp
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs

/**
 * Fullscreen video is actually fullscreen (Batch B6, CP-BRW-6 /
 * P0-BRW-1): the bottom nav used to stay on screen during a
 * fullscreen video — covering ~71 dp of it and staying tappable,
 * so a tap on Downloads / Settings left the video playing behind
 * another tab — and the status bar kept drawing over it. The nav
 * now hides while `fullscreenActive` (and the system bars hide via
 * the immersive flags), and both return on exit. The system-bars
 * half is phone proof (Robolectric no-ops the insets controller);
 * these tests pin the layout half: the bar's presence and the page
 * content's size, driven through the real [NeoDmApp] under
 * Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class FullscreenBottomBarTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** A page state, with a marker filling the whole page area. */
    private fun pageState(fullscreen: Boolean): NeoState {
        val state = NeoState()
        state.pageUrl = "https://example.com/video"
        state.fullscreenActive = fullscreen
        return state
    }

    private fun setPageContent(state: NeoState) {
        composeRule.setContent {
            NeoDmApp(state, pageContent = {
                Box(Modifier.fillMaxSize().testTag("video-page")) {
                    Text("VIDEO-PAGE")
                }
            })
        }
        composeRule.waitForIdle()
    }

    /** Height of the named node, in root pixels. */
    private fun nodeHeight(tag: String): Float =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.height

    private fun rootHeight(): Float =
        composeRule.onRoot().fetchSemanticsNode().boundsInRoot.height

    @Test
    fun `bottom nav is shown and page content does not fill the screen on a normal page`() {
        val state = pageState(fullscreen = false)
        setPageContent(state)
        composeRule.onNodeWithTag("bottom-bar").assertIsDisplayed()
        composeRule.onNodeWithText("VIDEO-PAGE").assertIsDisplayed()
        // The toolbar + bottom nav take real space: the page area is
        // strictly smaller than the screen. (This is the control leg
        // for the fullscreen leg below — the same marker, same root.)
        assertTrue(
            "page area must be smaller than the screen on a normal page",
            nodeHeight("video-page") < rootHeight() - 1f,
        )
    }

    @Test
    fun `bottom nav is gone and page content fills the screen while fullscreen`() {
        val state = pageState(fullscreen = true)
        setPageContent(state)
        composeRule.onNodeWithTag("bottom-bar").assertDoesNotExist()
        composeRule.onNodeWithText("VIDEO-PAGE").assertIsDisplayed()
        // 2 px tolerance for density rounding; the bar (~71 dp) and
        // the toolbar are both gone, so anything less than the full
        // root height would be the old bug.
        assertTrue(
            "page content must fill the whole screen while fullscreen",
            abs(nodeHeight("video-page") - rootHeight()) <= 2f,
        )
    }

    @Test
    fun `exiting fullscreen restores the bottom nav`() {
        val state = pageState(fullscreen = true)
        setPageContent(state)
        composeRule.onNodeWithTag("bottom-bar").assertDoesNotExist()
        // The single exit path (Back / the page's exit both funnel
        // here): the nav must come back with it.
        composeRule.runOnIdle { state.hideFullscreen() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bottom-bar").assertIsDisplayed()
        composeRule.onNodeWithText("VIDEO-PAGE").assertIsDisplayed()
        assertTrue(
            "page area must shrink back once the nav returns",
            nodeHeight("video-page") < rootHeight() - 1f,
        )
    }
}
