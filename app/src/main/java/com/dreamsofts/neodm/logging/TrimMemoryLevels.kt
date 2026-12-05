package com.dreamsofts.neodm.logging

import android.content.ComponentCallbacks2

/**
 * Pure ComponentCallbacks2 trim-level → name mapping (phone verdict
 * #3, Bug A diagnostics, Lane C).
 *
 * The application's [MemoryCallbacks] logs one NeoLog line per
 * trim-memory callback; the level int alone is unreadable in an
 * export, so the callback logs the human-readable constant name
 * with it. Pure function: unit-testable with no Application and no
 * Android runtime — the constants are compile-time ints.
 */
object TrimMemoryLevels {

    /** `TRIM_MEMORY_RUNNING_LOW`, `TRIM_MEMORY_COMPLETE`, or `UNKNOWN(<level>)`. */
    fun name(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "TRIM_MEMORY_RUNNING_MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "TRIM_MEMORY_RUNNING_LOW"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "TRIM_MEMORY_RUNNING_CRITICAL"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "TRIM_MEMORY_UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "TRIM_MEMORY_BACKGROUND"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "TRIM_MEMORY_MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "TRIM_MEMORY_COMPLETE"
        else -> "UNKNOWN($level)"
    }
}
