package com.dreamsofts.neodm.neo

import android.Manifest

/**
 * Beta Bug 3: storage permission at download time (the Fulguris
 * shape — fulguris-core-architecture.md:556-557: Tiramisu+ needs no
 * storage permission; older Android requests READ /
 * WRITE_EXTERNAL_STORAGE via PermissionsManager first, then
 * doDownloadStart).
 *
 * 1DM's exact permission behavior could not be verified from an
 * authoritative public source (its official FAQ/docs were not
 * reachable; only APK-mirror listings and a 2026 roundup noting
 * modern managers save via MediaStore without broad permission),
 * so the Fulguris shape is used.
 *
 * The engine's own write path (internal `.part` files + a MediaStore
 * publish) needs no storage permission on API 29+, so this request
 * is explicit access control, not an engine requirement: it makes
 * the app's storage access visible and covers the legacy / direct
 * file paths on API 29–32. On API 33+ nothing is requested.
 */
object StoragePermissionGate {

    /** The runtime permission requested on API 29–32 (covers read there too). */
    const val PERMISSION: String = Manifest.permission.WRITE_EXTERNAL_STORAGE

    /** The last API level that needs the request (33+ = Tiramisu+, MediaStore path). */
    const val MAX_SDK_WITHOUT_PERMISSION: Int = 32

    /** The first API level that needs the request (the minSdk; below it never runs). */
    const val MIN_SDK_WITH_PERMISSION: Int = 29

    /**
     * True when a storage permission request must run before starting
     * a download: API 29–32 and not yet granted. Unknown API level
     * (0 — plain unit tests, where `Build.VERSION.SDK_INT` is the
     * stub) and API 33+ never request.
     */
    fun needsRequest(apiLevel: Int, granted: Boolean): Boolean =
        apiLevel in MIN_SDK_WITH_PERMISSION..MAX_SDK_WITHOUT_PERMISSION && !granted
}
