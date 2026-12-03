package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec 025 UX-15 (R-4, 2026-12-03): per-download scheduling is
 * reachable in the v2 list — the row menu's "Schedule" opens the
 * existing `ScheduleDialog`, and saving persists the schedule.
 *
 * The dialog's save is wired through the screen's engine seam
 * (`NeoState.saveSchedule` → `NeoEngine.saveSchedule`); the
 * recording engine below stands in for the real `NeoViewModel`,
 * whose own persist + re-arm behaviour is proven by
 * `NeoViewModelScheduleTest` (save persists, rearms once, closes
 * the dialog, starts no download).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h1400dp")
class DownloadsScreenScheduleTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** Records the schedule calls; opens/closes the dialog like the real engine does. */
    private class RecordingEngine : NeoEngine {
        var state: NeoState? = null
        val openCalls = mutableListOf<Pair<Long, String>>()
        val saveCalls = mutableListOf<DownloadScheduleEntity>()
        val removeCalls = mutableListOf<Long>()
        var existing: DownloadScheduleEntity? = null

        override fun start(url: String) {}
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}

        override fun openScheduleDialog(id: Long, fileName: String) {
            openCalls += id to fileName
            state?.showScheduleDialog(
                DownloadsListViewModel.ScheduleDialogState(id, fileName, existing),
            )
        }

        override fun saveSchedule(schedule: DownloadScheduleEntity) {
            saveCalls += schedule
            state?.closeScheduleDialog()
        }

        override fun removeSchedule(downloadId: Long) {
            removeCalls += downloadId
            state?.closeScheduleDialog()
        }
    }

    /** One paused row (paused, so the battery prompt never fires) + the recording engine. */
    private fun stateWithRow(engine: RecordingEngine): NeoState {
        val state = NeoState(engine = engine)
        state.downloads.clear()
        state.downloads.add(Download(7, "file.zip", "ZIP", 120f, 45f, DlStatus.Paused))
        engine.state = state
        return state
    }

    /**
     * Long-presses the row and taps "Schedule" in the row menu.
     * The menu has 13 actions, so it needs a tall window to fit —
     * the class runs under a 1400dp-tall qualifier for exactly
     * that (the default Robolectric window clips the lower
     * buttons, and a semantic click on a clipped button does not
     * fire). The dialog itself is then asserted displayed, which
     * is the user-visible proof.
     */
    private fun openScheduleDialog() {
        composeRule.onNodeWithText("file.zip").performTouchInput { longClick() }
        composeRule.onNodeWithText("Schedule").assertIsDisplayed()
        composeRule.onNodeWithText("Schedule").performClick()
    }

    @Test
    fun `row menu offers Schedule and opens the dialog for the row`() {
        val engine = RecordingEngine()
        composeRule.setContent { DownloadsScreen(stateWithRow(engine)) }

        openScheduleDialog()

        assertEquals(listOf(7L to "file.zip"), engine.openCalls)
        composeRule.onNodeWithText("Schedule file.zip").assertIsDisplayed()
    }

    @Test
    fun `saving from the dialog persists the schedule and closes it`() {
        val engine = RecordingEngine()
        composeRule.setContent { DownloadsScreen(stateWithRow(engine)) }
        openScheduleDialog()

        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("02:00")
        composeRule.onAllNodes(hasSetTextAction())[1].performTextInput("04:00")
        composeRule.onNodeWithText("Save").performClick()

        assertEquals(1, engine.saveCalls.size)
        val saved = engine.saveCalls.single()
        assertEquals(7L, saved.downloadId)
        assertEquals(120, saved.startMinutes)
        assertEquals(240, saved.stopMinutes)
        assertTrue(saved.enabled)
        composeRule.onNodeWithText("Schedule file.zip").assertDoesNotExist()
    }

    @Test
    fun `the dialog pre-fills an existing schedule and offers Remove`() {
        val engine = RecordingEngine().apply {
            existing = DownloadScheduleEntity(
                downloadId = 7,
                enabled = true,
                startMinutes = 120,
                stopMinutes = 240,
                wifi = true,
                wifiOn = true,
                wifiOff = true,
            )
        }
        composeRule.setContent { DownloadsScreen(stateWithRow(engine)) }
        openScheduleDialog()

        composeRule.onAllNodes(hasSetTextAction())[0].assertTextEquals("02:00")
        composeRule.onAllNodes(hasSetTextAction())[1].assertTextEquals("04:00")
        composeRule.onNodeWithText("Remove").assertIsDisplayed()
    }

    @Test
    fun `Remove clears the schedule and closes the dialog`() {
        val engine = RecordingEngine().apply {
            existing = DownloadScheduleEntity(
                downloadId = 7,
                enabled = true,
                startMinutes = 120,
                stopMinutes = 240,
            )
        }
        composeRule.setContent { DownloadsScreen(stateWithRow(engine)) }
        openScheduleDialog()

        composeRule.onNodeWithText("Remove").performClick()

        assertEquals(listOf(7L), engine.removeCalls)
        composeRule.onNodeWithText("Schedule file.zip").assertDoesNotExist()
    }
}
