package com.dreamsofts.neodm.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * User presence (Phase 2.5, data-model.md §2.7, research Decision 2.5-5).
 * Presence = screen ON **and** the app in the foreground. Implemented in
 * `:app` (`AppPresenceProvider`: screen broadcast + process lifecycle),
 * with a test fake in `EngineTestKit`. When no provider is registered,
 * presence defaults to present — caps apply; the safe default is
 * "capped", never "unlimited".
 */
interface PresenceProvider {
    /** True when the user is present: screen ON and the app in the foreground. */
    val isPresent: StateFlow<Boolean>
}

/** Default provider: always present. Used when no provider is registered (unit tests). */
class DefaultPresenceProvider : PresenceProvider {
    override val isPresent: StateFlow<Boolean> = MutableStateFlow(true)
}

/**
 * Away decision (Phase 3.7, contracts §7.1): away = screen OFF, or 1
 * minute without app interaction while the screen is on and the app is
 * in the foreground. Pure, so the rule is unit-testable without the
 * activity callbacks ([AwayDetectionTest]).
 */
object AwayEvaluator {
    /** Adopted proxy signal: 1 minute without interaction (tasks.md). */
    const val AWAY_AFTER_NO_INTERACTION_MS: Long = 60_000L

    fun isAway(
        screenOn: Boolean,
        foregroundActivities: Int,
        lastInteractionMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!screenOn) return true
        if (foregroundActivities <= 0) return true
        return nowMs - lastInteractionMs >= AWAY_AFTER_NO_INTERACTION_MS
    }
}
