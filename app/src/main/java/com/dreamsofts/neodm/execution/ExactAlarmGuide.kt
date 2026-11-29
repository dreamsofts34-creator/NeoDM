package com.dreamsofts.neodm.execution

import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Phase 2.8 (T077, US-8.3, FR-808): the in-app guide to the system
 * settings screens for rung 3. Both intents open a system settings
 * page where the user decides — the exemption is never requested
 * directly (contract §4.5). The Phase 3 Settings screen shows these
 * with the accompanying copy; this object is the intent mechanism.
 *
 * The action strings are compile-time constants, so they are safe to
 * assert in plain JVM unit tests ([ExactAlarmHostTest]); the intent
 * builders themselves are thin Android glue.
 */
object ExactAlarmGuide {

    /** System settings page for the exact-alarm grant (API 31+). */
    const val EXACT_ALARM_SETTINGS_ACTION: String =
        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM

    /** System battery-optimization settings list (the user picks the app there). */
    const val BATTERY_SETTINGS_ACTION: String =
        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS

    /** Intent for the exact-alarm settings page for this app. */
    fun exactAlarmSettingsIntent(packageName: String): Intent =
        Intent(EXACT_ALARM_SETTINGS_ACTION).apply {
            data = Uri.parse("package:$packageName")
        }

    /** Intent for the battery-optimization settings list. */
    fun batterySettingsIntent(): Intent = Intent(BATTERY_SETTINGS_ACTION)
}
