package com.neodm.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.dreamsofts.neodm.ComponentActivityRule
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Search-suggest opt-in gate (spec 022, B-06): network completions
 * must never be fetched while the opt-in is OFF (the default) — a
 * keystroke must not leave the device unless the user opts in.
 *
 * The fetch runs through [NeoState.searchSuggestFetcher] (null in
 * production = the real `SearchSuggest.fetch`); the tests install a
 * recorder so the gate is observable without a network.
 */
@RunWith(RobolectricTestRunner::class)
class OmniboxSuggestGateTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    /** A home omnibox (no page): the field starts empty. */
    private fun homeState(): NeoState = NeoState()

    private fun typeQuery(query: String) {
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(query)
        // The suggest fetch is debounced 250 ms. waitForIdle alone
        // does NOT advance a suspended delay (the UI is idle while
        // the coroutine waits), so push the test clock past the
        // debounce and then let the fetch's recomposition settle.
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
    }

    @Test
    fun `suggest OFF fetches nothing and shows no network row`() {
        val state = homeState()
        state.searchSuggestEnabled = false
        val calls = mutableListOf<Pair<String, String>>()
        state.searchSuggestFetcher = { engine, query ->
            calls.add(engine to query)
            listOf("suggestion one")
        }
        composeRule.setContent { OmniboxBar(state, showLock = false) }
        typeQuery("hello")
        assertTrue("no fetch while the opt-in is OFF", calls.isEmpty())
        composeRule.onNodeWithText("suggestion one").assertDoesNotExist()
    }

    @Test
    fun `suggest ON fetches once per pause and shows the row`() {
        val state = homeState()
        state.searchSuggestEnabled = true
        val calls = mutableListOf<Pair<String, String>>()
        state.searchSuggestFetcher = { engine, query ->
            calls.add(engine to query)
            listOf("suggestion one")
        }
        composeRule.setContent { OmniboxBar(state, showLock = false) }
        typeQuery("hello")
        // FLAKY-FIX (spec 022 follow-up): the fetch is debounced
        // 250 ms on the test clock. Under load the debounced effect
        // can start after the fixed 300 ms advance in typeQuery, so
        // asserting immediately races the effect's start. Wait
        // deterministically for the fetch instead — waitUntil advances
        // the test clock until the fetch has fired (or times out).
        // The exact-equality assert below still pins exactly one call.
        composeRule.waitUntil(5_000) { calls == listOf("google" to "hello") }
        assertEquals(listOf("google" to "hello"), calls)
        composeRule.onNodeWithText("suggestion one").assertIsDisplayed()
    }
}
