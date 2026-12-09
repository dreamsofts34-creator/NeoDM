package com.neodm.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.BrowserTab
import com.neodm.ui.model.NeoState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Edge-state tests (spec 022, R2-3): what survives a rotation.
 *
 * Rotation recreates the Activity (MainActivity declares no
 * `android:configChanges`), which disposes the composition and
 * rebuilds it — while the ViewModel-held [NeoState] survives. The
 * tests reproduce exactly that: `setContent` a second time with
 * the SAME state object. Anything held in plain `remember` is lost
 * by the second composition; anything in [NeoState] survives.
 *
 * Expected results against current code (all three pass):
 * - `omnibox typed text survives rotation` PASSES (the field is
 *   `rememberSaveable` per spec 022 E-2, not plain `remember`).
 * - `find bar query survives rotation` PASSES (query lives in
 *   NeoState — the clean half, pinned so a fix does not regress it).
 * - `ssl interstitial advanced section survives rotation` PASSES.
 *
 * Lane C note: the omnibox suggestions are one attached card now,
 * so the page + search rows ALSO contain the URL/query text — a
 * bare `onNodeWithText` matches three nodes after focus. Tests here
 * scope text lookups to the editable field
 * (`hasSetTextAction() and hasText(…)`), the same pattern as the
 * Batch T F8 fix in OmniboxLayoutTest.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserEdgeStateTest {

    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** A loaded-page state: one tab showing [url]. */
    private fun pageState(url: String): NeoState {
        val state = NeoState()
        state.tabs.clear()
        state.tabs.add(BrowserTab(id = 1, title = "Example", engineTabId = "10", url = url))
        state.setCurrentTab("10", null)
        state.pageUrl = url
        return state
    }

    private fun setBrowserContent(state: NeoState) {
        composeRule.setContent {
            Box(Modifier.width(360.dp).fillMaxHeight()) { BrowserScreen(state) }
        }
    }

    /** Rotation: destroy + recreate the Activity (a real rotation
     * with no `android:configChanges` does exactly this) and rebuild
     * the composition with the SAME ViewModel state. A second
     * `setContent` on the same Activity throws in this harness
     * (createComposeRule + Robolectric), so the Activity is recreated
     * first — the fresh instance accepts content again. */
    private fun rotate(state: NeoState) {
        composeRule.activity.recreate()
        setBrowserContent(state)
    }

    @Test
    fun `omnibox typed text survives rotation`() {
        val url = "https://example.com/series"
        val state = pageState(url)
        setBrowserContent(state)
        // Focus selects the whole URL; typing replaces it. The
        // clearance does not rely on the focus select-all having
        // run — the typed text must be exactly the query either way.
        val field = composeRule.onNodeWithText(url)
        field.assertIsDisplayed()
        field.performClick()
        // The focus recomposes the bar (dropdown opens), which
        // replaces the field's semantics node — re-fetch it before
        // editing, or the cached handle is stale. After the
        // clearance the field is empty, so the input step finds it
        // by its set-text action instead of by its old text.
        // Scoped to the editable field: the attached suggestions
        // card's page + search rows also contain the URL text.
        composeRule.onNode(hasSetTextAction() and hasText(url)).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("example query")
        composeRule.onNode(hasSetTextAction() and hasText("example query")).assertIsDisplayed()
        rotate(state)
        composeRule.onNode(hasSetTextAction() and hasText("example query")).assertIsDisplayed()
    }

    @Test
    fun `find bar query survives rotation`() {
        val state = pageState("https://example.com/series")
        state.openFindBar()
        state.findInPage("needle")
        setBrowserContent(state)
        composeRule.onNodeWithText("needle").assertIsDisplayed()
        rotate(state)
        composeRule.onNodeWithText("needle").assertIsDisplayed()
    }

    @Test
    fun `ssl interstitial advanced section survives rotation`() {
        val state = pageState("https://example.com")
        state.showSslError(
            "example.com",
            "NET::ERR_CERT_AUTHORITY_INVALID",
            "The certificate is not trusted.",
        )
        setBrowserContent(state)
        composeRule.onNodeWithText("Advanced").assertIsDisplayed()
        composeRule.onNodeWithText("Advanced").performClick()
        // The interstitial scrolls — the revealed row may sit below
        // the fold, so scroll it into view before asserting.
        composeRule.onNodeWithText("Proceed anyway (unsafe)").performScrollTo().assertIsDisplayed()
        rotate(state)
        composeRule.onNodeWithText("Proceed anyway (unsafe)").performScrollTo().assertIsDisplayed()
    }
}
