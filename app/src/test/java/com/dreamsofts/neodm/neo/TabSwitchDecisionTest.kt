package com.dreamsofts.neodm.neo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Build-13 phone log (2026-12-11): tapping the already-current tab in
 * the switcher emitted `tab-changed` twice for the same tab (and a
 * duplicate VS line). [shouldSkipTabSwitch] is the guard —
 * [FulgurisBrowserHost.switchEngineTab] skips `tabChanged` on a
 * re-select, unless the tab is frozen (a crashed tab's thaw runs on
 * the same-value `isForeground = true` set in `webViewOrRestore`).
 */
class TabSwitchDecisionTest {

    @Test
    fun `re-selecting the current tab is skipped`() {
        assertTrue(shouldSkipTabSwitch(requestedIsCurrent = true, requestedIsFrozen = false))
    }

    @Test
    fun `re-selecting a frozen current tab is NOT skipped (crash thaw)`() {
        assertFalse(shouldSkipTabSwitch(requestedIsCurrent = true, requestedIsFrozen = true))
    }

    @Test
    fun `switching to a different tab is NOT skipped`() {
        assertFalse(shouldSkipTabSwitch(requestedIsCurrent = false, requestedIsFrozen = false))
        assertFalse(shouldSkipTabSwitch(requestedIsCurrent = false, requestedIsFrozen = true))
    }
}
