package com.dreamsofts.neodm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Spec 025 H (P-2, spec 022 deferred): the canonical permission
 * store key is the lowercased host — never a full origin.
 *
 * - Origins collapse to their host (scheme, port, and path dropped).
 * - A bare host stays itself; case is folded.
 * - A host:port pair drops the port.
 * - Blank stays blank (the caller skips it, never stores it).
 * - Merging two grants for one host fails closed: DENY wins over
 *   ALLOW, ALLOW wins over ASK.
 */
class PermissionHostKeysTest {

    @Test
    fun `full origin collapses to its host`() {
        assertEquals("example.com", canonicalPermissionHost("https://example.com:443/path?q=1"))
    }

    @Test
    fun `http origin collapses to its host`() {
        assertEquals("example.com", canonicalPermissionHost("http://example.com/"))
    }

    @Test
    fun `bare host stays itself`() {
        assertEquals("example.com", canonicalPermissionHost("example.com"))
    }

    @Test
    fun `case is folded`() {
        assertEquals("example.com", canonicalPermissionHost("https://EXAMPLE.COM/"))
        assertEquals("example.com", canonicalPermissionHost("EXAMPLE.COM"))
    }

    @Test
    fun `host port pair drops the port`() {
        assertEquals("example.com", canonicalPermissionHost("example.com:8080"))
    }

    @Test
    fun `subdomain is kept`() {
        assertEquals("sub.example.com", canonicalPermissionHost("https://sub.example.com/"))
    }

    @Test
    fun `blank stays blank`() {
        assertEquals("", canonicalPermissionHost("   "))
        assertEquals("", canonicalPermissionHost(""))
    }

    @Test
    fun `whitespace is trimmed`() {
        assertEquals("example.com", canonicalPermissionHost("  https://example.com/  "))
    }

    @Test
    fun `deny wins the merge`() {
        assertEquals(PermissionGrant.DENY, mergePermissionGrant(PermissionGrant.ALLOW, PermissionGrant.DENY))
        assertEquals(PermissionGrant.DENY, mergePermissionGrant(PermissionGrant.DENY, PermissionGrant.ASK))
        assertEquals(PermissionGrant.DENY, mergePermissionGrant(null, PermissionGrant.DENY))
    }

    @Test
    fun `allow wins over ask in the merge`() {
        assertEquals(PermissionGrant.ALLOW, mergePermissionGrant(PermissionGrant.ALLOW, PermissionGrant.ASK))
        assertEquals(PermissionGrant.ALLOW, mergePermissionGrant(null, PermissionGrant.ALLOW))
    }

    @Test
    fun `ask merges to ask`() {
        assertEquals(PermissionGrant.ASK, mergePermissionGrant(PermissionGrant.ASK, PermissionGrant.ASK))
        assertNull(mergePermissionGrant(null, null))
    }
}
