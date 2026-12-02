package com.neodm.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The NTP shortcut fallback tile (spec 023 B-06) is a deliberate
 * ink tile: `Neo.colors.panel` background with a `Neo.colors.onPanel`
 * letter. The old fallback used `tone` — pale peach #F8E3DA in the
 * light theme (luminance ~0.8) — which looked washed-out while
 * favicons loaded.
 *
 * A pixel test was attempted first and dropped: `captureToImage`
 * cannot get a draw pass under Robolectric here (the window never
 * draws within the 2 s capture timeout, even after `waitForIdle`),
 * so the tile colour is pinned at the token level instead — the
 * invariant the fix relies on is that `panel` is dark and `tone`
 * is light in both themes, and the letter colour on it is light.
 * The actual tile rendering is a device-visual check for the
 * owner (he sees the NTP on his phone).
 */
class ShortcutFallbackColorsTest {

    @Test
    fun `fallback tile background is ink in both themes (spec 023 B-06)`() {
        assertTrue("light panel must be dark ink", LightNeoColors.panel.luminance() < 0.2f)
        assertTrue("dark panel must be dark ink", DarkNeoColors.panel.luminance() < 0.2f)
    }

    @Test
    fun `fallback tile letter is light on the ink tile (spec 023 B-06)`() {
        assertTrue(LightNeoColors.onPanel.luminance() > 0.7f)
        assertTrue(DarkNeoColors.onPanel.luminance() > 0.7f)
    }

    @Test
    fun `the old pale-peach token stays light so a swap back is visible (spec 023 B-06)`() {
        assertTrue("light tone must stay pale (the old washed-out fallback)", LightNeoColors.tone.luminance() > 0.7f)
        // The dark theme's tone was already dark — only the light
        // theme distinguishes the two tokens.
        assertTrue(LightNeoColors.panel != LightNeoColors.tone)
    }

    @Test
    fun `the fallback tokens are the design ink and cream (spec 023 B-06)`() {
        assertTrue(LightNeoColors.panel == Color(0xFF15110F))
        assertTrue(LightNeoColors.onPanel == Color(0xFFF5F1EA))
    }
}
