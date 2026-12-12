package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
 * Sim run 3 (S01/S03): the row Pause tap never paused the engine —
 * the tap landed dead-centre on the Pause button and the download
 * kept running with zero pause log lines anywhere. The chain below
 * the tap (`toggleDownload` → `NeoViewModel.pause` →
 * `DownloadCommands` → `EngineImpl.pause`) is sound on paper and the
 * engine pause path is unit-tested, so the probe has to be a REAL
 * touch event on the row action, not a semantic click:
 * [performTouchInput] + [click] sends a down/up MotionEvent through
 * the real hit-test + gesture dispatch, exactly like Maestro's tap
 * in the sim run. A semantic `performClick` would bypass that
 * dispatch entirely and could not catch a delivery failure.
 *
 * The fix under test (same batch): the action button is hoisted out
 * of the row's `combinedClickable`, so its clickable is the only
 * clickable at that point.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h1400dp")
class DownloadsScreenPauseTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** Records pause/resume calls; the list itself never changes (the real status flip comes from the engine's observeAll, not from this seam). */
    private class RecordingEngine : NeoEngine {
        val pauseCalls = mutableListOf<Long>()
        val resumeCalls = mutableListOf<Long>()
        val redownloadCalls = mutableListOf<Long>()

        override fun start(url: String) {}
        override fun pause(id: Long) { pauseCalls += id }
        override fun resume(id: Long) { resumeCalls += id }
        override fun redownload(id: Long) { redownloadCalls += id }
    }

    private fun stateWithRow(engine: RecordingEngine, status: DlStatus): NeoState {
        val state = NeoState(engine = engine)
        state.downloads.clear()
        state.downloads.add(Download(7, "100Mb.dat", "DAT", 105f, 50f, status))
        // A Running row would otherwise re-open the battery prompt
        // (LaunchedEffect on running.isNotEmpty()) and cover the list.
        state.batteryPromptDismissed = true
        return state
    }

    @Test
    fun `real tap on the row Pause action calls engine pause`() {
        val engine = RecordingEngine()
        composeRule.setContent { DownloadsScreen(stateWithRow(engine, DlStatus.Running)) }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()

        // The unmerged tree is the Ico itself (22dp, centred in the
        // 38dp action button) — clicking its centre is the same point
        // Maestro tapped in sim run 3 (281, 346). A merged-tree lookup
        // would resolve to the whole row and click the wrong place.
        composeRule.onNodeWithContentDescription("Pause", useUnmergedTree = true)
            .performTouchInput { click() }

        assertEquals(listOf(7L), engine.pauseCalls)
    }

    @Test
    fun `real tap on the row Resume action calls engine resume`() {
        val engine = RecordingEngine()
        composeRule.setContent { DownloadsScreen(stateWithRow(engine, DlStatus.Paused)) }

        composeRule.onNodeWithContentDescription("Resume", useUnmergedTree = true)
            .performTouchInput { click() }

        assertEquals(listOf(7L), engine.resumeCalls)
    }

    /**
     * B21 (build-16 phone verdict): tapping play on a FAILED row
     * used to redownload — a fresh enqueue that duplicated the row
     * (and downloaded a playlist row's manifest as a plain file).
     * It must resume the same row instead.
     */
    @Test
    fun `real tap on a failed row action resumes the same row, never redownloads`() {
        val engine = RecordingEngine()
        val state = NeoState(engine = engine)
        state.downloads.clear()
        state.downloads.add(
            Download(
                7, "100Mb.dat", "DAT", 105f, 50f, DlStatus.Paused,
                errorReason = "TLS_ERROR",
                isFailed = true,
            ),
        )
        state.batteryPromptDismissed = true
        composeRule.setContent { DownloadsScreen(state) }

        // B24 card: the failed row's fixed-rail action is Retry —
        // same-row resume underneath (B21), never a redownload.
        composeRule.onNodeWithContentDescription("Retry", useUnmergedTree = true)
            .performTouchInput { click() }

        assertEquals(listOf(7L), engine.resumeCalls)
        assertEquals(emptyList<Long>(), engine.redownloadCalls)
    }

    /**
     * Round-1 contract change (proof-batch-s §2): the row tap is
     * Pause/Resume now (via `doPrimary`; Open on a Done row) — it
     * no longer opens the detail screen. The detail moved into
     * the row menu ("Details"). So a real tap on the row name of
     * a Running row pauses it (and never opens the detail), and
     * the detail still opens from the row menu's "Details".
     */
    @Test
    fun `row tap pauses and never opens the detail`() {
        val engine = RecordingEngine()
        val detailClicks = mutableListOf<Long>()
        composeRule.setContent {
            DownloadsScreen(
                stateWithRow(engine, DlStatus.Running),
                onDownloadClick = { detailClicks += it },
            )
        }

        // Real touch on the row name (inside the content row, clear of
        // the hoisted action button): the row tap must pause.
        composeRule.onNodeWithText("100Mb.dat", useUnmergedTree = true)
            .performTouchInput { click() }

        assertEquals(listOf(7L), engine.pauseCalls)
        assertEquals(emptyList<Long>(), detailClicks)

        // ...and the detail still opens from the row menu.
        composeRule.onNodeWithText("100Mb.dat").performTouchInput { longClick() }
        composeRule.onNodeWithText("Details").assertIsDisplayed()
        composeRule.onNodeWithText("Details").performClick()

        assertEquals(listOf(7L), detailClicks)
    }
}
