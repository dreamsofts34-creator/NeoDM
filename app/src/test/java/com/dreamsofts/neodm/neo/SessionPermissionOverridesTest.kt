package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Spec 025 H (§15): the transient per-host map is session-only,
 * keyed by canonical host, and wins over the persisted store; the
 * blocked message names the site and the permission.
 */
class SessionPermissionOverridesTest {

    @Test
    fun `set and get round-trips per permission`() {
        val map = SessionPermissionOverrides()
        map.set("example.com", SitePermission.CAMERA, PermissionGrant.ALLOW)
        assertEquals(PermissionGrant.ALLOW, map.get("example.com", SitePermission.CAMERA))
        assertNull(map.get("example.com", SitePermission.MICROPHONE))
        assertNull(map.get("other.example", SitePermission.CAMERA))
    }

    @Test
    fun `origin keys canonicalise to the host`() {
        val map = SessionPermissionOverrides()
        map.set("https://Example.COM:443/path", SitePermission.LOCATION, PermissionGrant.DENY)
        assertEquals(PermissionGrant.DENY, map.get("example.com", SitePermission.LOCATION))
    }

    @Test
    fun `clear drops every override`() {
        val map = SessionPermissionOverrides()
        map.set("example.com", SitePermission.CAMERA, PermissionGrant.ALLOW)
        map.clear()
        assertNull(map.get("example.com", SitePermission.CAMERA))
    }

    @Test
    fun `session override wins over the stored grant`() {
        assertEquals(
            PermissionGrant.DENY,
            resolvePermissionGrant(PermissionGrant.DENY, PermissionGrant.ALLOW),
        )
        assertEquals(
            PermissionGrant.ALLOW,
            resolvePermissionGrant(PermissionGrant.ALLOW, PermissionGrant.DENY),
        )
    }

    @Test
    fun `no override and no stored grant means ask`() {
        assertNull(resolvePermissionGrant(null, null))
        assertEquals(PermissionGrant.ALLOW, resolvePermissionGrant(null, PermissionGrant.ALLOW))
    }

    @Test
    fun `blocked message names the site and the permission`() {
        assertEquals("Location blocked for example.com", blockedPermissionMessage("example.com", SitePermission.LOCATION))
        assertEquals("Camera blocked for example.com", blockedPermissionMessage("example.com", SitePermission.CAMERA))
        assertEquals("Microphone blocked for example.com", blockedPermissionMessage("example.com", SitePermission.MICROPHONE))
    }
}
