package com.dreamsofts.neodm.downloads

/**
 * Byte/size formatting for the Downloads UI (mirrors the debug screen's
 * `formatBytes` — same units, same rounding — so a number reads identically
 * in the debug readout and the real UI).
 */
internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return "%.1f %s".format(value, units[unit])
}

/** Live speed, e.g. `1.2 MiB/s`; zero reads as `0 B/s`, never blank. */
internal fun formatSpeed(bytesPerSecond: Long): String = "${formatBytes(bytesPerSecond)}/s"

/**
 * ETA from the remaining bytes and the live speed, e.g. `ETA 2m 14s`.
 * Null when the total is unknown or the speed is zero — the screen then
 * shows bytes only, never a fabricated percentage or time (FR-3.3-01).
 */
internal fun formatEta(downloadedBytes: Long, totalBytes: Long?, bytesPerSecond: Long): String? {
    if (totalBytes == null || bytesPerSecond <= 0) return null
    val remaining = (totalBytes - downloadedBytes).coerceAtLeast(0)
    val seconds = remaining / bytesPerSecond
    return when {
        seconds < 60 -> "ETA ${seconds}s"
        seconds < 3_600 -> "ETA ${seconds / 60}m ${seconds % 60}s"
        else -> "ETA ${seconds / 3_600}h ${(seconds % 3_600) / 60}m"
    }
}
