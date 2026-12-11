package com.neodm.ui.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.NeoEngine
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Build 14 phone verdict, improvement 1 (2026-12-11 — 1DM parity):
 * a download whose host does not support resume (Range) shows
 * "Resume: No" next to its size on the row, like 1DM's
 * "Link (Resume: No)". A resumable download shows nothing — no
 * noise for the normal case.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h1400dp")
class DownloadsScreenResumeTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class RecordingEngine : NeoEngine {
        override fun start(url: String) {}
        override fun pause(id: Long) {}
        override fun resume(id: Long) {}
    }

    private fun stateWithRow(
        status: DlStatus = DlStatus.Running,
        resumeSupported: Boolean,
    ): NeoState {
        val state = NeoState(engine = RecordingEngine())
        state.downloads.clear()
        state.downloads.add(
            Download(
                7, "100Mb.dat", "DAT", 105f, 50f, status,
                resumeSupported = resumeSupported,
            ),
        )
        // A Running row would otherwise re-open the battery prompt
        // (LaunchedEffect on running.isNotEmpty()) and cover the list.
        state.batteryPromptDismissed = true
        return state
    }

    @Test
    fun `a running download on a range-ignoring host shows Resume No`() {
        composeRule.setContent {
            DownloadsScreen(stateWithRow(resumeSupported = false))
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Resume: No", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a paused download on a range-ignoring host shows Resume No`() {
        composeRule.setContent {
            DownloadsScreen(stateWithRow(status = DlStatus.Paused, resumeSupported = false))
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Resume: No", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a resumable download shows no Resume No label`() {
        composeRule.setContent {
            DownloadsScreen(stateWithRow(resumeSupported = true))
        }
        composeRule.onNodeWithText("100Mb.dat").assertIsDisplayed()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Resume: No", substring = true).assertCountEquals(0)
    }
}
