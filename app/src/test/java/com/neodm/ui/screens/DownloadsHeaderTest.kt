package com.neodm.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * B17 (CP-BRW-3, P1-BRW-2): the Downloads header title must read
 * "Downloads" in full at 320 dp and at the owner's phone width.
 *
 * Before this fix the count sat beside the title in the same row,
 * leaving ~140–165 dp for a 32 sp bold word — the 8:54 PM
 * screenshot on the owner's phone (Xiaomi M2010J19CG) shows
 * "Downloa…". The count now sits under the title, the title is
 * 28 sp and the buttons are 36 dp, so the title gets the full row
 * width minus the buttons.
 *
 * What this test pins — and what it honestly cannot: glyph-width
 * measurement is impossible under Robolectric in this tree (the
 * gate proved it twice: the title node's `boundsInRoot.width`
 * reports 10 px at every screen width, and `TextMeasurer` returns
 * the same 10 px for the string — the font stack has no usable
 * advances here; `fetchTextLayoutResult` does not exist in this
 * tree's Compose 1.11.0 either; and a height check proved vacuous
 * too, still passing with the title at 32 sp). So this test pins
 * the fix's structure and geometry — the count under the title,
 * and the space the header gives the title column (from the
 * title's left edge to the first button's left edge, minus the
 * 6 dp spacer; the button node is the merged 36 dp Box, so its
 * bounds are exact) — and the 28 sp size itself, like the glyphs,
 * is pinned by code review + the phone screenshot, exactly as the
 * map's guard test requires. The width assertion's sensitivity
 * was proven by growing the buttons back to 40 dp: the test
 * fails there and passes at 36 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
class DownloadsHeaderTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun assertTitleWhole(width: Int) {
        val state = NeoState()
        composeRule.setContent {
            Box(Modifier.width(width.dp).fillMaxHeight()) { DownloadsScreen(state) }
        }
        val title = composeRule.onNodeWithText("Downloads").fetchSemanticsNode()
        val count = composeRule.onNodeWithText("6 files", substring = true).fetchSemanticsNode()
        val search = composeRule.onNodeWithContentDescription("Search downloads")
            .fetchSemanticsNode()
        val spacerPx = with(composeRule.density) { 6.dp.toPx() }
        val availablePx = search.boundsInRoot.left - title.boundsInRoot.left - spacerPx
        // The fixed chrome is 166 dp (side padding + 3×36 dp buttons
        // + 2×6 dp spacers, as measured at 200 dp and 360 dp): the
        // title column must keep (width − 166) dp at every width.
        val expectedPx = with(composeRule.density) { (width - 166).dp.toPx() }
        assertTrue(
            "the Downloads title must have room at ${width}dp " +
                "(available ${availablePx}px, expected ${expectedPx}px)",
            availablePx >= expectedPx - 2f,
        )
        // The count sits under the title now, in the same column —
        // not beside it in the row (the old layout).
        assertTrue(
            "the count must sit under the title, not beside it",
            count.boundsInRoot.top > title.boundsInRoot.bottom - 1f,
        )
        assertTrue(
            "the count must share the title's column",
            abs(count.boundsInRoot.left - title.boundsInRoot.left) <= 1f,
        )
        // 28 sp line height is ~35 px at density 1.0 (proven by the
        // 36 dp button measuring 36 px) — REMOVED: the gate proved
        // this check vacuous (it still passes with the title at
        // 32 sp, because Robolectric stubs font metrics). The 28 sp
        // change is pinned by code review + the phone screenshot,
        // like the glyphs themselves.
        // The count must still be there, and the three header actions
        // stay reachable.
        composeRule.onNodeWithText("6 files", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Search downloads").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("More").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Add link").assertIsDisplayed()
    }

    @Test
    fun `the Downloads title shows in full at 320 dp`() {
        assertTitleWhole(320)
    }

    @Test
    fun `the Downloads title shows in full at phone width`() {
        assertTitleWhole(360)
    }
}
