package com.dreamsofts.neodm.neo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 H (§13): the crash decisions — killed+blank is removed
 * silently, everything else shows the card; Reload stops at the
 * retry threshold.
 */
class CrashDecisionTest {

    @Test
    fun `killed tab with a blank url is removed silently`() {
        assertTrue(shouldSilentlyRemoveCrashedTab(crashed = false, url = null))
        assertTrue(shouldSilentlyRemoveCrashedTab(crashed = false, url = ""))
        assertTrue(shouldSilentlyRemoveCrashedTab(crashed = false, url = "about:blank"))
    }

    @Test
    fun `crashed tab always shows the card`() {
        assertFalse(shouldSilentlyRemoveCrashedTab(crashed = true, url = null))
        assertFalse(shouldSilentlyRemoveCrashedTab(crashed = true, url = ""))
        assertFalse(shouldSilentlyRemoveCrashedTab(crashed = true, url = "https://example.com/"))
    }

    @Test
    fun `killed tab with a committed url shows the card`() {
        assertFalse(shouldSilentlyRemoveCrashedTab(crashed = false, url = "https://example.com/"))
    }

    @Test
    fun `retry is offered below the threshold`() {
        assertEquals(3, CRASH_RETRY_LIMIT)
        assertTrue(canRetryAfterCrash(0))
        assertTrue(canRetryAfterCrash(1))
        assertTrue(canRetryAfterCrash(2))
    }

    @Test
    fun `retry stops at the threshold`() {
        assertFalse(canRetryAfterCrash(3))
        assertFalse(canRetryAfterCrash(4))
    }
}
