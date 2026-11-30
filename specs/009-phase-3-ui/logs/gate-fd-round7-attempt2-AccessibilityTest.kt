package com.dreamsofts.neodm.downloads

import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.SchedulerEngine.QueueSchedule
import com.dreamsofts.neodm.downloads.ui.BatchAddScreen
import com.dreamsofts.neodm.downloads.ui.DownloadsAdaptiveLayout
import com.dreamsofts.neodm.downloads.ui.MotionSettings
import com.dreamsofts.neodm.downloads.ui.SchedulerScreen
import org.junit.Assert.assertEquals
import org.junit.rules.RuleChain
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Accessibility tests (Phase 3.13, SC-3.13.2, T088).
 *
 * TalkBack: every clickable control on the add + scheduler screens
 * carries a label (text or content description) — nothing is
 * unlabeled. Adaptive: an 840dp-wide window shows list + detail side
 * by side. Motion: animator-off disables decorative motion.
 */
@RunWith(RobolectricTestRunner::class)
class AccessibilityTest {

    private val composeRule = createComposeRule()

    // Gate fix 2026-11-28 (round 5): the outer rule registers
    // ComponentActivity in Robolectric's PackageManager before the
    // compose rule launches it (see ComponentActivityRule).
    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun assertEveryClickableIsLabelled() {
        val nodes = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("the screen must have clickable controls", nodes.isNotEmpty())
        val unlabeled = nodes.filter { node ->
            // SemanticsConfiguration has no getOrNull — getOrElse with
            // an empty list is the nullable read.
            val text = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
            val description = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
            val hasText = text.any { it.text.isNotBlank() }
            val hasDescription = description.any { it.isNotBlank() }
            !hasText && !hasDescription
        }
        assertTrue(
            "unlabeled clickable controls: ${unlabeled.map { it.config }}",
            unlabeled.isEmpty(),
        )
    }

    // Gate fix 2026-11-28 (round 7): split into two @Test methods —
    // a second setContent in one test throws IllegalStateException
    // ("has already set content"). The batch field's label is
    // "Links, one per line" (batch_links_label); "Add downloads"
    // appears nowhere in feature-downloads sources or resources.
    @Test
    fun `TalkBack completes add to download with no unlabeled control`() {
        composeRule.setContent {
            BatchAddScreen(
                linksText = "",
                onLinksTextChange = {},
                results = emptyList(),
                probed = 0,
                total = 0,
                isProbing = false,
                queueCap = 8,
                runningCount = 0,
                onProbe = {},
                onAdd = {},
                onClear = {},
            )
        }
        composeRule.onNodeWithText("Links, one per line").assertIsDisplayed()
        assertEveryClickableIsLabelled()
    }

    @Test
    fun `TalkBack scheduler screen has no unlabeled control`() {
        composeRule.setContent {
            SchedulerScreen(
                schedules = listOf(
                    QueueSchedule(
                        queueId = 1,
                        queueName = "Main",
                        scheduleEnabled = true,
                        scheduleStartMinutes = 120,
                        scheduleStopMinutes = 360,
                        scheduleDays = null,
                        scheduleOnceDate = null,
                        capEnabled = true,
                        capBytes = 200L * 1024 * 1024,
                        capHours = 5,
                        capPeriodStartMs = null,
                    ),
                ),
                onSave = {},
                onExactAlarmGuide = {},
            )
        }
        assertEveryClickableIsLabelled()
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    @Test
    fun `840dp-wide window shows list and detail side by side`() {
        val sizeClass = WindowSizeClass.calculateFromSize(DpSize(840.dp, 600.dp))
        assertEquals(WindowWidthSizeClass.Expanded, sizeClass.widthSizeClass)
        composeRule.setContent {
            DownloadsAdaptiveLayout(
                widthSizeClass = sizeClass.widthSizeClass,
                list = { androidx.compose.material3.Text("List pane") },
                detail = { androidx.compose.material3.Text("Detail pane") },
            )
        }
        composeRule.onNodeWithText("List pane").assertIsDisplayed()
        composeRule.onNodeWithText("Detail pane").assertIsDisplayed()
    }

    @Test
    fun `animator-off disables decorative motion`() {
        assertFalse(MotionSettings.animationsEnabled(animatorScale = 0f, liteMode = false))
        assertFalse(MotionSettings.animationsEnabled(animatorScale = 1f, liteMode = true))
        assertTrue(MotionSettings.animationsEnabled(animatorScale = 1f, liteMode = false))
        assertTrue(MotionSettings.animationsEnabled(animatorScale = 0.5f, liteMode = false))
    }
}
