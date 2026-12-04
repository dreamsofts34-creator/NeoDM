package com.neodm.ui.screens

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.neo.FulgurisBrowserHost
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/**
 * Grabber layout tests (sim run 2, S10 — the Actions row overflow).
 *
 * On a 320 px-wide screen the Actions row (Refresh links / Export /
 * HLS keys) did not fit: the Row squeezed "HLS keys" to 24 px wide
 * × 152 px tall, its label clipped to zero width, and the inflated
 * row pushed the Select-all row and the "Nothing matches these
 * filters." empty-state text under the open keyboard — the flow
 * asserted the text and never saw it, although the filter itself
 * worked. These tests render the real [GrabberScreen] in a 320 dp-
 * wide box — the sim viewport — and assert all three actions are
 * displayed and the no-match empty state sits above the keyboard.
 *
 * The host is the real [FulgurisBrowserHost] with no tab open (the
 * Grabber is empty, so the empty-state branch renders); its async
 * init is awaited the same way [com.dreamsofts.neodm.neo.FulgurisBrowserHandoffTest]
 * does (the host reads DataStores on a real background thread).
 */
@RunWith(RobolectricTestRunner::class)
class GrabberScreenLayoutTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** Waits (real time) until the host's async init + restore finish. */
    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    private fun grabberScreen(): Pair<NeoState, FulgurisBrowserHost> {
        val state = NeoState()
        val host = FulgurisBrowserHost(context, state)
        awaitReady(host)
        composeRule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) { GrabberScreen(state, host) }
        }
        return state to host
    }

    @Test
    fun `all three grabber actions are displayed at 320dp width`() {
        grabberScreen()
        // The run-2 regression: "HLS keys" was squeezed to 24 px wide
        // with its label clipped to zero width, so no such node existed.
        composeRule.onNodeWithText("Refresh links").assertIsDisplayed()
        composeRule.onNodeWithText("Export").assertIsDisplayed()
        composeRule.onNodeWithText("HLS keys").assertIsDisplayed()
    }

    @Test
    fun `no-match empty state is displayed at 320dp width`() {
        grabberScreen()
        composeRule.onNode(hasSetTextAction()).performTextInput("zzzz_no_such_file")
        composeRule.onNodeWithText("Nothing matches these filters.").assertIsDisplayed()
    }

    /**
     * The no-match empty state must sit above the keyboard: on the
     * 320×640 sim image the keyboard's top edge is y=407 px (density
     * 1.0, so px == dp here) and the run-2 text landed at y≈464,
     * fully under it. The bound is the emulator's keyboard top, not
     * a layout constant — Robolectric reports no status-bar inset,
     * so the text sits ~46 px higher here than on the device, and
     * the fixed layout clears the bound with room to spare.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `no-match empty state sits above the keyboard top at 320dp width`() {
        grabberScreen()
        composeRule.onNode(hasSetTextAction()).performTextInput("zzzz_no_such_file")
        val node = composeRule.onNodeWithText("Nothing matches these filters.")
            .fetchSemanticsNode()
        val keyboardTopPx = with(composeRule.density) { 407.dp.toPx() }
        val bottom = node.boundsInRoot.bottom
        org.junit.Assert.assertTrue(
            "empty-state text bottom ($bottom px) is under the keyboard top ($keyboardTopPx px)",
            bottom <= keyboardTopPx,
        )
    }
}
