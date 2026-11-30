package com.dreamsofts.neodm.downloads.ui

/**
 * Settings labels (Phase 3.6, FR-3.6-04, T061).
 *
 * Minimal professional English: short names, never sentences, never
 * "Label: explanation" pairs. The single source for the labels the
 * Settings screen shows — SettingsTest asserts the rule (no colon,
 * at most four words) against these constants. The values match the
 * strings in `res/values/strings.xml` (`settings_*`); PROXY_KIND
 * ("Proxy type") labels the HTTP/SOCKS selector, which has no
 * separate string because it sits under the "Proxy" group.
 */
object SettingsLabels {
    const val SPEED_LIMIT = "Speed limit"
    const val FULL_SPEED_WHEN_AWAY = "Full speed when away"
    const val PROXY = "Proxy"
    const val PROXY_KIND = "Proxy type"
    const val WIFI_ONLY = "Wi-Fi only"
    const val ALLOW_METERED = "Allow metered"
    const val CHARGING_ONLY = "Charging only"
    const val MANY_CONNECTIONS = "Many connections"
}
