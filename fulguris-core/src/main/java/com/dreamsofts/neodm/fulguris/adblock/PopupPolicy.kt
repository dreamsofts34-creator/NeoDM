package com.dreamsofts.neodm.fulguris.adblock

/**
 * The per-site popup policy (spec 025 Batch C, §8 + §21
 * `popupHandling`): three states plus the default that follows the
 * global policy. Stored per site in `SiteSettings.popupHandling`
 * (0 = default, 1 = allow, 2 = block, 3 = ask); the global default
 * is BLOCK — popups are blocked by default, with a visible notice
 * (1DM parity). The old boolean `popupsAllowed` exception reads as
 * ALLOW when `popupHandling` is DEFAULT (existing exceptions keep
 * working).
 */
enum class PopupHandling {
    /** Follow the global default (BLOCK). */
    DEFAULT,
    /** Popups from this site always open. */
    ALLOW,
    /** Popups from this site are always refused (with a notice). */
    BLOCK,
    /** Popups from this site are refused (with a notice) — the user decides per popup. */
    ASK;

    /**
     * B17 (CP-BRW-3, P1-BRW-6): the stored int for this state
     * (`SiteSettings.popupHandling`) — the inverse of
     * [fromSiteValue], so writers never hard-code the numbers.
     */
    val siteValue: Int
        get() = when (this) {
            DEFAULT -> 0
            ALLOW -> 1
            BLOCK -> 2
            ASK -> 3
        }

    companion object {
        fun fromSiteValue(value: Int): PopupHandling = when (value) {
            1 -> ALLOW
            2 -> BLOCK
            3 -> ASK
            else -> DEFAULT
        }
    }
}

object PopupPolicy {
    /** The global default: popups are blocked (1DM parity). */
    val GLOBAL_DEFAULT: PopupHandling = PopupHandling.BLOCK

    /** Resolves a site's policy against the global default. */
    fun resolve(site: PopupHandling, globalDefault: PopupHandling = GLOBAL_DEFAULT): PopupHandling =
        if (site == PopupHandling.DEFAULT) globalDefault else site

    /**
     * B17 (CP-BRW-3, P1-BRW-6): the effective per-site policy —
     * the tri-state wins; DEFAULT falls back to the old boolean
     * exception (existing `popupsAllowed` exceptions keep working).
     * The host's `popupPolicyFor` and the site-info sheet's
     * Pop-ups row both read through this, so the sheet can never
     * show a different value than the policy that governs whether
     * a pop-up opens — the old row read only the boolean while the
     * host read the tri-state, so after "Always allow" the sheet
     * showed "off" while pop-ups kept opening.
     */
    fun resolveWithLegacyBoolean(site: PopupHandling, popupsAllowed: Boolean): PopupHandling =
        if (site == PopupHandling.DEFAULT && popupsAllowed) PopupHandling.ALLOW else resolve(site)
}

/**
 * The native popup decision (spec 025 Batch C, §8): allow the new
 * window, or refuse it with a notice. Pure — the chrome client and
 * the host both read it, and the unit test covers the table.
 */
data class PopupDecision(
    val allow: Boolean,
    /** Show the blocked-popup notice (only when refused). */
    val notice: Boolean,
    /** The popup's URL for the notice (the JS token's URL when known, else the opener's URL). */
    val noticeUrl: String?,
) {
    companion object {
        /**
         * The decision, in 1DM's order:
         * (c) the one-shot `DISABLE_NEW_WINDOW` veto wins over
         * everything; a user gesture is not a popup and opens;
         * otherwise the resolved policy decides (ALLOW opens, anything
         * else refuses with a notice).
         */
        fun evaluate(
            isUserGesture: Boolean,
            disableNewWindow: Boolean,
            policy: PopupHandling,
            openerUrl: String,
            popupUrl: String?,
        ): PopupDecision {
            if (disableNewWindow) {
                return PopupDecision(allow = false, notice = true, noticeUrl = popupUrl ?: openerUrl)
            }
            if (isUserGesture) {
                return PopupDecision(allow = true, notice = false, noticeUrl = null)
            }
            return when (policy) {
                PopupHandling.ALLOW -> PopupDecision(allow = true, notice = false, noticeUrl = null)
                else -> PopupDecision(allow = false, notice = true, noticeUrl = popupUrl ?: openerUrl)
            }
        }
    }
}
