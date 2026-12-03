package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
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
        // The dialog itself is up (its Cancel/Start actions are
        // displayed — "Download" alone is ambiguous: the title and
        // the default folder chip both contain it)...
        composeRule.onNodeWithText("Start").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        // ...but the Name field never took focus, so no keyboard
        // pops over the Cancel/Start row.
        composeRule.onNodeWithText("1MB.zip").assertIsNotFocused()
    }
}
