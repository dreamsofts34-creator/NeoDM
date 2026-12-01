package com.dreamsofts.neodm.browser

/**
 * Port to the per-site permission store (spec 015, §3 — site
 * permissions are now REAL on WebView).
 *
 * The production implementation reads/writes the app's own DataStore
 * (`BrowserPrefsStore` in `:app`) — the same pattern as bookmarks /
 * history. `browser.db` `permissions_per_site` is `:browser`-process
 * only and is never written by production code, so the main-process
 * browser cannot use it (the Room impl exists only for the
 * `:browser` process, which owns that DB).
 *
 * The engine consults this store in `WebChromeClient`
 * (`onPermissionRequest` for camera/mic, `onGeolocationPermissions-
 * ShowPrompt` for location) via `WebPlatform.decidePermission`:
 * no stored grant (or ASK) means PROMPT — the host shows the
 * Chrome-style dialog and persists the user's choice here when they
 * choose to remember it.
 */
interface SitePermissionStore {
    /** The stored grant for [permission] on [host] (lower-cased); null = never asked. */
    suspend fun get(host: String, permission: SitePermission): PermissionGrant?

    /** Persists the grant for [permission] on [host] (lower-cased). */
    suspend fun set(host: String, permission: SitePermission, grant: PermissionGrant)

    /** Every stored grant, by host then permission — the Site settings screen's source. */
    suspend fun all(): Map<String, Map<SitePermission, PermissionGrant>>
}
