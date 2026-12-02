package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.canonicalPermissionHost

/**
 * Spec 025 H (§15): the transient per-host permission map — the
 * session-only overrides (1DM's transient map, values deny / ask).
 * A choice the user did NOT ask to remember ("Allow this time", or
 * an allow the OS permission then denied) lives here for the rest
 * of the session only: it is consulted before the persisted store,
 * it is never written to disk, and it dies with the process.
 *
 * Keys are canonical hosts ([canonicalPermissionHost]) — the same
 * rule as the persisted store (P-2).
 */
class SessionPermissionOverrides {
    private val overrides = mutableMapOf<String, MutableMap<SitePermission, PermissionGrant>>()

    /** The session override for [permission] on [host], or null (no override — fall through to the store). */
    fun get(host: String, permission: SitePermission): PermissionGrant? {
        val key = canonicalPermissionHost(host)
        if (key.isEmpty()) return null
        return overrides[key]?.get(permission)
    }

    /** Records a session-only override for [permission] on [host]. */
    fun set(host: String, permission: SitePermission, grant: PermissionGrant) {
        val key = canonicalPermissionHost(host)
        if (key.isEmpty()) return
        overrides.getOrPut(key) { mutableMapOf() }[permission] = grant
    }

    /** Drops every session override (browser teardown). */
    fun clear() {
        overrides.clear()
    }
}

/**
 * Spec 025 H (§15): resolves a permission request — the session
 * override wins over the persisted store; null means neither has a
 * grant and the site must be asked. Pure, so the precedence is
 * testable without a browser host fixture.
 */
fun resolvePermissionGrant(session: PermissionGrant?, stored: PermissionGrant?): PermissionGrant? =
    session ?: stored

/**
 * Spec 025 H (§15): the blocked message (1DM's
 * `showAccessBlockedMessage(7)` equivalent) — a small notice when a
 * stored/session DENY answers a request without asking, naming the
 * site and the permission. Pure, so the wording is testable.
 */
fun blockedPermissionMessage(host: String, permission: SitePermission): String {
    val label = when (permission) {
        SitePermission.LOCATION -> "Location"
        SitePermission.CAMERA -> "Camera"
        SitePermission.MICROPHONE -> "Microphone"
        SitePermission.NOTIFICATIONS -> "Notifications"
    }
    return "$label blocked for $host"
}
