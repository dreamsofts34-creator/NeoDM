package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 Batch A (§21 minimal): the subdomain lookup stub —
 * `SiteSettingsResolver` walks up the host and returns the nearest
 * stored per-site settings.
 */
class SiteSettingsResolverTest {

    private val stored = mapOf(
        "example.com" to SiteSettings(desktopMode = true),
        "b.example.com" to SiteSettings(textZoom = 150),
    )

    @Test
    fun `exact host wins`() {
        assertEquals(true, SiteSettingsResolver.resolve("example.com", stored).desktopMode)
        assertEquals(150, SiteSettingsResolver.resolve("b.example.com", stored).textZoom)
    }

    @Test
    fun `subdomain falls back to the parent`() {
        val resolved = SiteSettingsResolver.resolve("a.b.example.com", stored)
        assertEquals(150, resolved.textZoom)
        assertEquals(false, resolved.desktopMode)
    }

    @Test
    fun `deep subdomain walks up to the top-level domain`() {
        assertEquals(true, SiteSettingsResolver.resolve("x.y.example.com", stored).desktopMode)
    }

    @Test
    fun `unknown host returns the default`() {
        val resolved = SiteSettingsResolver.resolve("other.org", stored)
        assertEquals(SiteSettings(), resolved)
    }

    @Test
    fun `blank host returns the default`() {
        assertEquals(SiteSettings(), SiteSettingsResolver.resolve("", stored))
        assertEquals(SiteSettings(), SiteSettingsResolver.resolve("   ", stored))
    }

    @Test
    fun `host lookup is case-insensitive`() {
        assertEquals(true, SiteSettingsResolver.resolve("EXAMPLE.COM", stored).desktopMode)
    }

    @Test
    fun `parentDomain stops at the registrable domain`() {
        assertEquals("b.example.com", SiteSettingsResolver.parentDomain("a.b.example.com"))
        assertEquals("example.com", SiteSettingsResolver.parentDomain("b.example.com"))
        assertNull(SiteSettingsResolver.parentDomain("example.com"))
        assertNull(SiteSettingsResolver.parentDomain("localhost"))
    }
}
