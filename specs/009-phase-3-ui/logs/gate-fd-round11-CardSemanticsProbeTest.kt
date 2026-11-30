package com.dreamsofts.neodm.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.dreamsofts.neodm.downloads.ui.SegmentMap
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round 11 scratch probe (TEMPORARY — reverted with the round).
 * Isolates whether a Material3 Card hides its content from the
 * semantics tree under Robolectric: plain Column (control) vs Card
 * vs Card inside a verticalScroll Column vs the real SegmentMap
 * composable on its own (no screen, no flows, no Card).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h1000dp")
class CardSemanticsProbeTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    @Test
    fun `plain column text is in the tree`() {
        composeRule.setContent {
            MaterialTheme {
                Column { Text("SCRATCH_COLUMN_MARKER") }
            }
        }
        composeRule.onNodeWithText("SCRATCH_COLUMN_MARKER").assertIsDisplayed()
    }

    @Test
    fun `material3 card text is in the tree`() {
        composeRule.setContent {
            MaterialTheme {
                Card { Text("SCRATCH_CARD_MARKER") }
            }
        }
        composeRule.onNodeWithText("SCRATCH_CARD_MARKER").assertIsDisplayed()
    }

    @Test
    fun `card inside verticalScroll column text is in the tree`() {
        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Card { Text("SCRATCH_SCROLL_CARD_MARKER") }
                }
            }
        }
        composeRule.onNodeWithText("SCRATCH_SCROLL_CARD_MARKER").assertIsDisplayed()
    }

    @Test
    fun `segmentMap alone renders desc and labels`() {
        composeRule.setContent {
            MaterialTheme {
                SegmentMap(
                    segmentRanges = listOf(
                        0L to 1L * 1024 * 1024,
                        1L * 1024 * 1024 to 2L * 1024 * 1024,
                    ),
                    downloadedBytes = 2L * 1024 * 1024,
                    totalBytes = 8L * 1024 * 1024,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Segment map, 2.0 MiB of 8.0 MiB downloaded")
            .assertIsDisplayed()
        composeRule.onNodeWithText("0 B–1.0 MiB").assertIsDisplayed()
    }
}
