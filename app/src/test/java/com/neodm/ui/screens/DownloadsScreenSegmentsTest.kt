package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Lane G2 (build 12, Spec 025 §26 — 1DM's `DownloadInfo.percents`):
 * the Downloads row's segment bar must render the ACTUAL parts, one
 * box per part, each filling by its own progress — so 8 parallel
 * connections visibly fill together and a single stream shows exactly
 * one box. Before this lane the bar always rendered 8 boxes filled
 * left-to-right from the aggregate progress, so parallel and
 * single-stream looked identical and the owner (rightly) reported
 * that multithreading "doesn't happen".
 *
 * The aggregate 8-segment look is kept as the fallback when the
 * engine reports no live parts (paused / done / waiting rows) — but
 * only for a genuinely parallel download. A single-threaded download
 * shows one straight bar with the real aggregate progress instead
 * (build 14 phone verdict, improvement 2): the 8-box look would fake
 * 8 connections that never existed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h1400dp")
class DownloadsScreenSegmentsTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class RecordingEngine : NeoEngine {
        override fun start(url: String) {}
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
    }

    private fun stateWithRow(
        progress: Float,
        perPartPercents: Map<Int, Float>,
        status: DlStatus = DlStatus.Running,
        isParallel: Boolean = true,
    ): NeoState {
        val state = NeoState(engine = RecordingEngine())
        state.downloads.clear()
        state.downloads.add(
            Download(
                7, "100Mb.dat", "DAT", 105f, progress, status,
                // B24: the card derives percentage/fill from real
                // bytes, so the fixture carries them too.
                downloadedBytes = (progress * 1_000_000f).toLong(),
                totalBytes = 100_000_000L,
                perPartPercents = perPartPercents,
                isParallel = isParallel,
            ),
        )
        // A Running row would otherwise re-open the battery prompt
        // (LaunchedEffect on running.isNotEmpty()) and cover the list.
        state.batteryPromptDismissed = true
        return state
    }

    /** Fill of segment [index] as a fraction of its box (0f..1f). */
    private fun fillRatio(index: Int): Float {
        // The row is combinedClickable, which merges descendants'
        // semantics — the segment tags only exist in the unmerged tree.
        val fill = composeRule.onNodeWithTag("download-segment-fill-$index", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.width
        val outer = composeRule.onNodeWithTag("download-segment-$index", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.width
        return if (outer > 0f) fill / outer else 0f
    }

    /** Fill of the straight bar as a fraction of its track (0f..1f). */
    private fun straightFillRatio(): Float {
        val fill = composeRule.onNodeWithTag("download-progress-fill", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.width
        val outer = composeRule.onNodeWithTag("download-progress-bar", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.width
        return if (outer > 0f) fill / outer else 0f
    }

    @Test
    fun `eight live parts render eight boxes filling by their own progress`() {
        composeRule.setContent {
            DownloadsScreen(
                stateWithRow(
                    // Aggregate 50% would fill boxes 0-3 left-to-right;
                    // per-part data fills only box 0 — the two renders
                    // are distinguishable, so this test pins the bar
                    // to the live parts, not the aggregate.
                    progress = 50f,
                    perPartPercents = mapOf(
                        0 to 1f, 1 to 0f, 2 to 0f, 3 to 0f,
                        4 to 0f, 5 to 0f, 6 to 0f, 7 to 0f,
                    ),
                ),
            )
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        for (i in 0 until 8) {
            composeRule.onNodeWithTag("download-segment-$i", useUnmergedTree = true).assertIsDisplayed()
        }
        assertEquals("part 0 is full", 1f, fillRatio(0), 0.15f)
        assertEquals("part 1 is empty — the aggregate would fill it", 0f, fillRatio(1), 0.15f)
        assertEquals("part 7 is empty", 0f, fillRatio(7), 0.15f)
    }

    @Test
    fun `a single live part renders exactly one box`() {
        composeRule.setContent {
            DownloadsScreen(
                stateWithRow(
                    progress = 50f,
                    perPartPercents = mapOf(0 to 0.5f),
                ),
            )
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download-segment-0", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("download-segment-1", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("the one part is half full", 0.5f, fillRatio(0), 0.15f)
    }

    @Test
    fun `no live parts keeps the aggregate eight-segment look`() {
        composeRule.setContent {
            // A parallel download with no live worker: the aggregate
            // 8-segment fallback is honest — it really did split.
            DownloadsScreen(stateWithRow(progress = 50f, perPartPercents = emptyMap(), isParallel = true))
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        for (i in 0 until 8) {
            composeRule.onNodeWithTag("download-segment-$i", useUnmergedTree = true).assertIsDisplayed()
        }
        // Aggregate 50% fills boxes 0-3, leaves 4-7 empty.
        assertEquals("aggregate box 0 is full", 1f, fillRatio(0), 0.15f)
        assertEquals("aggregate box 3 is full", 1f, fillRatio(3), 0.15f)
        assertEquals("aggregate box 4 is empty", 0f, fillRatio(4), 0.15f)
        assertEquals("aggregate box 7 is empty", 0f, fillRatio(7), 0.15f)
    }

    @Test
    fun `a single-threaded download with no live parts shows one straight bar`() {
        composeRule.setContent {
            DownloadsScreen(stateWithRow(progress = 50f, perPartPercents = emptyMap(), isParallel = false))
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download-progress-bar", useUnmergedTree = true).assertIsDisplayed()
        // No segment boxes at all — the 8-box look would fake 8
        // connections that never existed.
        composeRule.onNodeWithTag("download-segment-0", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("the straight bar shows the real aggregate", 0.5f, straightFillRatio(), 0.15f)
    }

    @Test
    fun `a single-threaded download with an unknown total shows no fake percentage`() {
        composeRule.setContent {
            // B24 approved design: an unknown total shows an
            // indeterminate bar, an em dash instead of a percentage,
            // and "size unknown" — never a fabricated fill or %.
            val state = stateWithRow(progress = 0f, perPartPercents = emptyMap(), isParallel = false)
            state.downloads[0] = state.downloads[0].copy(
                sizeMb = 0f,
                downloadedBytes = 12_000_000L,
                totalBytes = null,
            )
            DownloadsScreen(state)
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download-progress-bar", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("—").assertIsDisplayed()
        composeRule.onNodeWithText("size unknown", substring = true).assertIsDisplayed()
    }
}
