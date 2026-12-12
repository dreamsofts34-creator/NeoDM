package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.browser.SiteSettings
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * B20 (CP-BRW-4, P2-BRW-1): the per-site video-capture settings
 * and the per-site skip-editor flag must be writable from Site
 * info — through the same `onSiteSettingsChanged` seam every other
 * row uses.
 *
 * Before this fix the engine mapping existed
 * (`siteSettingsToVsCaptureSettings`) and the host applied it live,
 * but no screen wrote these fields: a site that needed an extra
 * extension captured could not be fixed in-app. The rows are
 * additive only — the defaults (`VsCaptureSettings()` when unset)
 * and the blob/data-URI/SW always-show-editor rule are untouched.
 *
 * The additional lists only take effect while "Extra media lists"
 * is on (the sniffer's own gate), so the two text fields show only
 * then; they commit together through one "Save lists" row, never
 * per keystroke (each commit re-injects the sniffer hooks).
 *
 * Gate-proven (B20): the sheet is a vertically scrolling column
 * and the Video capture section sits below the fold, so every
 * row is scrolled into view with `performScrollTo()` before it
 * is asserted or tapped — an off-screen row reads as "not
 * displayed" and its tap is a no-op.
 */
@RunWith(RobolectricTestRunner::class)
class SiteInfoSheetVsCaptureTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private fun sheetState(settings: SiteSettings): Pair<NeoState, MutableList<SiteSettings>> {
        val state = NeoState()
        state.siteInfoHost = "example.com"
        state.siteInfoIsSecure = false
        state.siteInfoSettings = settings
        val received = mutableListOf<SiteSettings>()
        state.onSiteSettingsChanged = { _, newSettings -> received.add(newSettings) }
        return state to received
    }

    @Test
    fun `capture videos toggle writes the copy through the seam`() {
        val settings = SiteSettings(captureResources = false)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Capture videos").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Capture videos").performClick()
        assertEquals(1, received.size)
        assertEquals(settings.copy(captureResources = true), received.single())
    }

    @Test
    fun `skip download editor toggle writes the copy through the seam`() {
        val settings = SiteSettings(skipDownloadEditor = false)
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Skip download editor").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Skip download editor").performClick()
        assertEquals(1, received.size)
        assertEquals(settings.copy(skipDownloadEditor = true), received.single())
    }

    @Test
    fun `extra lists fields are hidden until extra media lists is on`() {
        val (state, _) = sheetState(SiteSettings(additionalResourceSniffing = false))
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Extra media lists").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Extra file extensions").assertDoesNotExist()
        composeRule.onNodeWithText("Extra content types").assertDoesNotExist()
        composeRule.onNodeWithText("Save lists").assertDoesNotExist()
    }

    @Test
    fun `editing an extra extension saves it through the seam`() {
        val settings = SiteSettings(
            additionalResourceSniffing = true,
            additionalFileExtensions = "",
            additionalContentTypes = "",
        )
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Extra file extensions").performScrollTo().performTextInput("m2ts")
        composeRule.onNodeWithText("Save lists").performScrollTo().performClick()
        assertEquals(1, received.size)
        assertEquals("m2ts", received.single().additionalFileExtensions)
        assertEquals("", received.single().additionalContentTypes)
        assertTrue(received.single().additionalResourceSniffing)
    }

    @Test
    fun `editing an extra content type saves it through the seam`() {
        val settings = SiteSettings(
            additionalResourceSniffing = true,
            additionalFileExtensions = "m2ts",
            additionalContentTypes = "",
        )
        val (state, received) = sheetState(settings)
        composeRule.setContent { SiteInfoSheet(state) }
        composeRule.onNodeWithText("Extra content types").performScrollTo().performTextInput("video/x-m2ts")
        composeRule.onNodeWithText("Save lists").performScrollTo().performClick()
        assertEquals(1, received.size)
        assertEquals("video/x-m2ts", received.single().additionalContentTypes)
        assertEquals("m2ts", received.single().additionalFileExtensions)
    }
}
