package com.dreamsofts.neodm.fulguris.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Delta tests for the UA-derived client-hints metadata (gap fix
 * 2026-12-03, A11 — 1DM's `LightningView.buildUserAgentMetadata`):
 * the metadata is built FROM the tab's actual UA (Chromium version,
 * platform, Wow64, platform version, architecture, model, bitness)
 * + the desktop flag, so it always matches the UA the tab sends.
 * Pure JVM (Robolectric for the androidx.webkit builders) — no
 * WebView, no network.
 */
@RunWith(RobolectricTestRunner::class)
class UserAgentMetadataTest {

    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 11; Pixel 5 Build/RQ3A.210905.001) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val wow64Ua =
        "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    @Test
    fun `mobile UA builds Android metadata`() {
        val metadata = buildUserAgentMetadataFromUa(mobileUa, isDesktop = false)!!
        assertEquals("Android", metadata.platform)
        assertEquals("11.0.0", metadata.platformVersion)
        assertEquals("126.0.0.0", metadata.fullVersion)
        assertEquals("Pixel 5", metadata.model)
        assertTrue(metadata.isMobile)
        assertFalse(metadata.isWow64)
        val brands = metadata.brandVersionList
        assertEquals("Chromium", brands[0].brand)
        assertEquals("126", brands[0].majorVersion)
        assertEquals("126.0.0.0", brands[0].fullVersion)
        assertEquals("Google Chrome", brands[1].brand)
        assertEquals("Not_A Brand", brands[2].brand)
        assertEquals("99", brands[2].majorVersion)
    }

    @Test
    fun `desktop UA builds Windows metadata`() {
        val metadata = buildUserAgentMetadataFromUa(desktopUa, isDesktop = true)!!
        assertEquals("Windows", metadata.platform)
        assertEquals("10.0.0", metadata.platformVersion)
        assertEquals("126.0.0.0", metadata.fullVersion)
        assertEquals("", metadata.model)
        assertEquals(64, metadata.bitness)
        assertEquals("x86", metadata.architecture)
        assertFalse(metadata.isMobile)
        assertFalse(metadata.isWow64)
    }

    @Test
    fun `wow64 UA reports wow64 and x86`() {
        val metadata = buildUserAgentMetadataFromUa(wow64Ua, isDesktop = true)!!
        assertTrue(metadata.isWow64)
        assertEquals("x86", metadata.architecture)
        assertEquals(64, metadata.bitness)
    }

    @Test
    fun `UA without a Chromium version builds nothing`() {
        // 1DM returns null when the full version is blank — the
        // metadata is left alone, never half-built.
        assertNull(
            buildUserAgentMetadataFromUa(
                "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1)",
                isDesktop = true,
            ),
        )
        assertNull(buildUserAgentMetadataFromUa("", isDesktop = false))
    }

    @Test
    fun `platform value follows the UA`() {
        assertEquals("macOS", platformValueFromUa("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/126.0.0.0"))
        assertEquals("Linux", platformValueFromUa("Mozilla/5.0 (X11; Linux x86_64) Chrome/126.0.0.0"))
        assertEquals("iOS", platformValueFromUa("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) Chrome/126.0.0.0"))
        assertEquals("", platformValueFromUa("Mozilla/5.0 (compatible; MSIE 9.0)"))
        assertEquals("", platformValueFromUa(null))
    }

    @Test
    fun `platform version is padded to three components`() {
        assertEquals("10.0.0", platformVersionFromUa(desktopUa))
        assertEquals("10.15.7", platformVersionFromUa("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/126.0.0.0"))
        assertEquals("", platformVersionFromUa("Mozilla/5.0 (compatible; MSIE 9.0)"))
    }

    @Test
    fun `bitness and architecture follow the UA`() {
        assertEquals(0, bitnessFromUa(mobileUa))
        assertEquals("", architectureFromUa(mobileUa))
        assertEquals(64, bitnessFromUa("Mozilla/5.0 (X11; Linux x86_64) Chrome/126.0.0.0"))
        assertEquals("arm", architectureFromUa("Mozilla/5.0 (Linux; Android 11; Pixel 5; aarch64) Chrome/126.0.0.0"))
        assertEquals("", modelFromUa(desktopUa))
    }
}
