package com.dreamsofts.neodm.fulguris.view

/**
 * The `X-Requested-With` header policy (spec 025 Batch A, §1 step 5).
 *
 * NeoDM code, re-implemented clean-room from the observed behaviour
 * of 1DM's request pipeline — no 1DM code, strings or resources are
 * copied. The policy decides, per navigation, what the outgoing
 * `X-Requested-With` header is:
 *
 * - The WebView adds `X-Requested-With: <package name>` to every
 *   request on its own. There is no API to remove it; an empty-valued
 *   custom header pre-empts the package-name injection (the loader
 *   skips the header when one is already present), so "remove" is
 *   expressed as an empty value.
 * - Global decision ([applyGlobal]): when the remove-identifying-
 *   headers pref is on, the header is emptied; otherwise the
 *   configured identity is used when one is set, and the header is
 *   left alone (the WebView sends the package name) when none is.
 * - Per-navigation decision ([applyForNavigation]): the same, with
 *   two site-compatibility exceptions 1DM carries — `sport5.co.*`
 *   keeps its configured identity even when removal is on, and
 *   `kissanime.ru` is stripped even when removal is off (both sites
 *   break under the opposite rule). The per-site tri-state override
 *   (1DM's per-site remove-identifying flag) is a Batch J item (§21
 *   P2 `getRemoveIdentifyingHeader()`); until then the global
 *   decision is the input.
 *
 * The profile synchronisation (1DM's `synchronize` / provider mode)
 * is NOT part of this object: NeoDM already owns that plumbing in
 * [WebPageTab.reapplyRequestHeaders] / `setProfileHeader` (profile
 * custom headers when the WebView supports them, the navigation map
 * otherwise). This object only decides the value; the
 * [WebSettingsTarget] applies it.
 */
object RequestedWithHeaderPolicy {

    const val HEADER_REQUESTED_WITH = "X-Requested-With"

    /**
     * Global decision: write the `X-Requested-With` entry into
     * [headers] (empty value = remove), or drop the entry (leave the
     * header alone) when neither removal nor an identity applies.
     */
    fun applyGlobal(
        headers: MutableMap<String, String>,
        removeIdentifying: Boolean,
        configuredIdentity: String?,
    ) {
        if (removeIdentifying) {
            headers[HEADER_REQUESTED_WITH] = ""
        } else {
            putConfiguredIdentityOrRemove(headers, configuredIdentity)
        }
    }

    /**
     * Per-navigation decision: the global [removeIdentifying]
     * decision, adjusted by the site-compatibility exceptions for
     * [url]. [configuredIdentity] is the identity to send when a
     * site is exempt from removal (null/blank = remove the header).
     */
    fun applyForNavigation(
        headers: MutableMap<String, String>,
        url: String,
        removeIdentifying: Boolean,
        configuredIdentity: String?,
    ) {
        val host = hostOf(url)
        if (removeIdentifying) {
            if (isSport5Exception(host)) {
                putConfiguredIdentityOrRemove(headers, configuredIdentity)
            } else {
                headers[HEADER_REQUESTED_WITH] = ""
            }
        } else {
            if (isKissanimeException(host)) {
                headers[HEADER_REQUESTED_WITH] = ""
            }
            // Otherwise the header is left alone — the WebView sends
            // the package name.
        }
    }

    private fun putConfiguredIdentityOrRemove(
        headers: MutableMap<String, String>,
        configuredIdentity: String?,
    ) {
        if (configuredIdentity.isNullOrEmpty()) {
            headers.remove(HEADER_REQUESTED_WITH)
        } else {
            headers[HEADER_REQUESTED_WITH] = configuredIdentity
        }
    }

    /**
     * 1DM's `sport5.co.*` exception: the site keeps its configured
     * identity even when header removal is on (it breaks without
     * one). Matches the host itself or any of its subdomains.
     */
    fun isSport5Exception(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val lower = host.lowercase()
        return lower.startsWith("sport5.co.") || lower.contains(".sport5.co.")
    }

    /**
     * 1DM's `kissanime.ru` exception: the site is stripped even when
     * header removal is off. Matches the host itself or any of its
     * subdomains.
     */
    fun isKissanimeException(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val lower = host.lowercase()
        return lower == "kissanime.ru" || lower.contains(".kissanime.ru")
    }

    /** Host part of [url] (lower-cased), or null when unparseable. */
    fun hostOf(url: String): String? = runCatching {
        val afterScheme = url.substringAfter("://", "")
        val authority = afterScheme.substringBefore('/').substringBefore('?')
        val host = authority.substringAfter('@').substringBefore(':')
        host.lowercase().takeIf { it.isNotBlank() }
    }.getOrNull()
}
