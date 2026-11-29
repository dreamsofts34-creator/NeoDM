package com.dreamsofts.neodm.downloads

/**
 * OEM battery guide (Phase 3.9, FR-3.9-04/05, contracts §9.4, T067/T068).
 *
 * Pure mapping from the device manufacturer to the steps that keep
 * NeoDM alive in the background. The steps are the OEMs' own
 * settings paths as documented by the community (dontkillmyapp);
 * they are a guide, not a promise — the screen states the honest
 * limit next to them. Unknown manufacturers get the generic Android
 * path.
 */
object OemBatteryGuide {
    /** The steps for [manufacturer] (case-insensitive, e.g. "samsung"). */
    fun stepsFor(manufacturer: String): List<String> {
        return when (manufacturer.lowercase()) {
            "samsung" -> listOf(
                "Open Settings → Battery",
                "Tap Background usage limits",
                "Tap Never sleeping apps",
                "Add NeoDM",
            )
            "xiaomi", "redmi", "poco" -> listOf(
                "Open Settings → Apps → Manage apps",
                "Open NeoDM",
                "Tap Battery saver → No restrictions",
                "Turn on Autostart",
            )
            "huawei", "honor" -> listOf(
                "Open Settings → Apps → NeoDM",
                "Tap Battery → Allow background activity",
                "Open Settings → Battery → App launch → NeoDM → Manage manually, allow all",
            )
            "oppo", "realme", "oneplus" -> listOf(
                "Open Settings → Battery → App battery management → NeoDM",
                "Allow background running",
                "Open Settings → Apps → NeoDM → Battery → Allow background activity",
            )
            "vivo", "iqoo" -> listOf(
                "Open Settings → Battery → Background power consumption management → NeoDM",
                "Allow background activity",
                "Open Settings → Apps → NeoDM → Battery → Allow background activity",
            )
            else -> listOf(
                "Open Settings → Apps → NeoDM → Battery",
                "Allow background activity",
                "Turn off battery optimization for NeoDM",
            )
        }
    }

}
