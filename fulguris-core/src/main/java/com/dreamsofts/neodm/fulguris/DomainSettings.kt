package com.dreamsofts.neodm.fulguris

/**
 * Per-site (per-domain) browser settings.
 *
 * This replaces Fulguris's `DomainPreferences` (a SharedPreferences-backed
 * class keyed by domain, with override/local/parent resolution). The
 * forked core asks for the settings of the domain it is about to load;
 * the host backs this with NeoDM's own per-site store (spec 015),
 * falling back to the global defaults when a domain has no override.
 *
 * NeoDM code; not forked from Fulguris.
 */
interface DomainSettings {

    /** Desktop mode forced for this domain. */
    fun desktopMode(domain: String): Boolean

    /** Forced dark mode for this domain. */
    fun darkMode(domain: String): Boolean

    /** JavaScript allowed for this domain. */
    fun javaScriptEnabled(domain: String): Boolean

    /** Third-party cookies allowed for this domain. */
    fun thirdPartyCookiesEnabled(domain: String): Boolean

    /** DOM storage allowed for this domain. */
    fun domStorageEnabled(domain: String): Boolean

    /** Geolocation allowed for this domain. */
    fun locationEnabled(domain: String): Boolean

    /** What to do when a link wants to open another app. */
    fun launchApp(domain: String): NoYesAsk

    /** What to do when a page has an SSL error. */
    fun sslError(domain: String): NoYesAsk

    /** Text zoom for this domain (percent, 100 = normal). Falls back
     * to the global text size when the domain has no override. */
    fun textZoom(domain: String): Int

    /** Record a per-domain override. `null` values clear the override
     *  (the domain falls back to the global default). */
    fun setDomainOverride(
        domain: String,
        desktopMode: Boolean? = null,
        darkMode: Boolean? = null,
        javaScriptEnabled: Boolean? = null,
        thirdPartyCookiesEnabled: Boolean? = null,
        domStorageEnabled: Boolean? = null,
        locationEnabled: Boolean? = null,
        launchApp: NoYesAsk? = null,
        sslError: NoYesAsk? = null
    )
}

/**
 * A three-way choice: yes, no, or ask the user.
 * (Fulguris's `NoYesAsk`; the fork keeps the name and meaning.)
 */
enum class NoYesAsk {
    YES,
    NO,
    ASK
}
