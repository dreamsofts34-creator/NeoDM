package com.dreamsofts.neodm.fulguris.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 Batch A (§1 step 5): the `X-Requested-With` header
 * policy — the global decision and the per-navigation decision
 * with 1DM's site-compatibility exceptions.
 */
class RequestedWithHeaderPolicyTest {

    private fun headers() = mutableMapOf<String, String>()

    @Test
    fun `applyGlobal removal empties the header`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyGlobal(map, removeIdentifying = true, configuredIdentity = null)
        assertEquals("", map["X-Requested-With"])
    }

    @Test
    fun `applyGlobal configured identity is used when not removing`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyGlobal(map, removeIdentifying = false, configuredIdentity = "com.example.app")
        assertEquals("com.example.app", map["X-Requested-With"])
    }

    @Test
    fun `applyGlobal leaves the header alone with neither removal nor identity`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyGlobal(map, removeIdentifying = false, configuredIdentity = null)
        assertFalse(map.containsKey("X-Requested-With"))
    }

    @Test
    fun `applyGlobal blank identity removes the header`() {
        val map = headers().also { it["X-Requested-With"] = "old" }
        RequestedWithHeaderPolicy.applyGlobal(map, removeIdentifying = false, configuredIdentity = "")
        assertFalse(map.containsKey("X-Requested-With"))
    }

    @Test
    fun `applyForNavigation removes for an ordinary site`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyForNavigation(map, "https://example.com/page", true, null)
        assertEquals("", map["X-Requested-With"])
    }

    @Test
    fun `applyForNavigation sport5 keeps its identity when removing`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyForNavigation(
            map, "https://www.sport5.co.il/news", true, "com.example.app",
        )
        assertEquals("com.example.app", map["X-Requested-With"])
    }

    @Test
    fun `applyForNavigation sport5 subdomain is exempt too`() {
        assertTrue(RequestedWithHeaderPolicy.isSport5Exception("a.sport5.co.il"))
        assertTrue(RequestedWithHeaderPolicy.isSport5Exception("sport5.co.il"))
        assertFalse(RequestedWithHeaderPolicy.isSport5Exception("example.com"))
        assertFalse(RequestedWithHeaderPolicy.isSport5Exception(null))
    }

    @Test
    fun `applyForNavigation kissanime is stripped even when not removing`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyForNavigation(map, "https://kissanime.ru/watch", false, null)
        assertEquals("", map["X-Requested-With"])
    }

    @Test
    fun `applyForNavigation ordinary site is left alone when not removing`() {
        val map = headers()
        RequestedWithHeaderPolicy.applyForNavigation(map, "https://example.com/", false, null)
        assertFalse(map.containsKey("X-Requested-With"))
    }

    @Test
    fun `applyForNavigation kissanime subdomain is stripped too`() {
        assertTrue(RequestedWithHeaderPolicy.isKissanimeException("www.kissanime.ru"))
        assertTrue(RequestedWithHeaderPolicy.isKissanimeException("kissanime.ru"))
        assertFalse(RequestedWithHeaderPolicy.isKissanimeException("kissanime.com"))
    }

    @Test
    fun `hostOf extracts the host`() {
        assertEquals("example.com", RequestedWithHeaderPolicy.hostOf("https://user:pass@example.com:8080/page?q=1"))
        assertEquals("example.com", RequestedWithHeaderPolicy.hostOf("https://EXAMPLE.COM/"))
        assertNull(RequestedWithHeaderPolicy.hostOf("not a url"))
        assertNull(RequestedWithHeaderPolicy.hostOf(""))
    }
}
