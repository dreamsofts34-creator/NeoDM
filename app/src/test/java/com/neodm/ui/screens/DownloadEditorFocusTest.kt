package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.DownloadEditorTarget
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * E2E run 2 (F09): the download editor must not auto-focus the
 * Name field on open. The keyboard used to pop up over the dialog's
 * own Cancel/Start row, so a tap on Start typed into Name instead
 * ("1MB.zip" → "m1MB.zip") and the download never started.
 */
@RunWith(RobolectricTestRunner::class)
class DownloadEditorFocusTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun target() = DownloadEditorTarget(
        url = "https://example.com/1MB.zip",
        fileName = "1MB.zip",
        mimeType = "application/zip",
        sizeBytes = 1_048_576L,
    )

    @Test
    fun `editor opens with Name unfocused and Start visible`() {
        composeRule.setContent {
            DownloadEditorDialog(NeoState(), target())
        }
        // The dialog itself is up: its Start action is displayed
        // (the round-1 slim editor's full-width orange button is
        // labelled "Start", per the approved preview) and the
        // title row's × Close — the slim editor's Cancel (the old
        // text Cancel button was removed with the Start/Cancel
        // row; proof-batch-s §2) — is displayed too.
        composeRule.onNodeWithText("Start").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close").assertIsDisplayed()
        // ...but the Name field never took focus, so no keyboard
        // pops over the Start row. The lookup is the editable
        // field itself (hasSetTextAction): the slim editor's file
        // row shows the same filename as a plain label, so a bare
        // text lookup is ambiguous now.
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    fun `live playlist target shows the Live line, VOD target does not (B18 P2-VS-3)`() {
        composeRule.setContent {
            DownloadEditorDialog(NeoState(), target().copy(isLive = true))
        }
        // The line sits on the first paint, beside the audio
        // warning: the user decides with the fact in front of
        // them, instead of getting a partial file presented as
        // complete.
        composeRule.onNodeWithText("Live — captures up to now.").assertIsDisplayed()
    }

    @Test
    fun `VOD target shows no Live line (B18 P2-VS-3)`() {
        composeRule.setContent {
            DownloadEditorDialog(NeoState(), target())
        }
        composeRule.onNodeWithText("Live — captures up to now.").assertDoesNotExist()
    }
}
