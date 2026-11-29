package com.dreamsofts.neodm.downloads

/**
 * Effective-rate rule (Phase 3.6, contracts §6.4): the effective rate
 * is min(per-download cap, global cap); a null cap on either side is
 * unlimited for that side, and null on both is unlimited.
 *
 * Pure, so the rule is unit-testable without the limiter
 * ([SettingsTest]) and the screen can show the effective cap honestly.
 */
object SettingsRates {
    fun effectiveRate(perDownloadBps: Long?, globalBps: Long?): Long? {
        val per = perDownloadBps?.takeIf { it > 0 }
        val global = globalBps?.takeIf { it > 0 }
        return when {
            per != null && global != null -> minOf(per, global)
            per != null -> per
            global != null -> global
            else -> null
        }
    }
}
