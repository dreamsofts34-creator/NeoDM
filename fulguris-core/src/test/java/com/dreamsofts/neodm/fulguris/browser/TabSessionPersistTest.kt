package com.dreamsofts.neodm.fulguris.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 H (§12/§13): which tabs belong in the persisted session
 * — an incognito tab never does, and a retried crashed tab does not
 * either until its next page finishes loading.
 */
@RunWith(RobolectricTestRunner::class)
class TabSessionPersistTest {

    @Test
    fun `normal tab persists`() {
        assertTrue(shouldPersistTabInSession(isIncognito = false, excludeFromSession = false))
    }

    @Test
    fun `incognito tab never persists`() {
        assertFalse(shouldPersistTabInSession(isIncognito = true, excludeFromSession = false))
    }

    @Test
    fun `retried crashed tab does not persist`() {
        assertFalse(shouldPersistTabInSession(isIncognito = false, excludeFromSession = true))
    }

    @Test
    fun `incognito and excluded both drop the tab`() {
        assertFalse(shouldPersistTabInSession(isIncognito = true, excludeFromSession = true))
    }
}
