package com.dreamsofts.neodm.downloads.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the 2026-12-03 launch crash: the Browser-home
 * change set MainActivity's NavHost startDestination to the Browser
 * route, but Browser has NO `composable()` in the NavHost graph — it
 * renders inside NeoDmApp, switched by NeoState.navTab. Navigation
 * threw IllegalArgumentException ("navigation destination browser is
 * not a direct child of this NavGraph") synchronously before the first
 * frame, on every launch, fresh install or upgrade, immune to
 * clear-data. These tests pin the single source of truth so the start
 * destination can never again point at a route with no NavHost entry.
 */
class DownloadsNavTest {

    @Test
    fun `start destination is Downloads and is a NavHost route`() {
        assertEquals(NeoDMDestination.Downloads, NeoDMDestination.START_DESTINATION)
        assertTrue(
            NeoDMDestination.START_DESTINATION.route in NeoDMDestination.navHostRoutes,
        )
    }

    @Test
    fun `Browser and Settings have no NavHost entry`() {
        assertFalse(NeoDMDestination.Browser.route in NeoDMDestination.navHostRoutes)
        assertFalse(NeoDMDestination.Settings.route in NeoDMDestination.navHostRoutes)
    }

    @Test
    fun `every bottom tab is accounted for`() {
        // Downloads is the shell host; Browser/Settings render inside it.
        assertTrue(NeoDMDestination.Downloads.route in NeoDMDestination.navHostRoutes)
        assertEquals(
            listOf(
                NeoDMDestination.Browser,
                NeoDMDestination.Downloads,
                NeoDMDestination.Settings,
            ),
            NeoDMDestination.bottomTabs,
        )
    }
}
