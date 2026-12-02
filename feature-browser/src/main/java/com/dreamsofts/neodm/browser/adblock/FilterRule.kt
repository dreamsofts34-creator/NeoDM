package com.dreamsofts.neodm.browser.adblock

/**
 * Filter rules (spec 025 Batch C, §7): the rule model of NeoDM's
 * own ad-block engine, written from the Adblock Plus filter syntax
 * (the public list format) and 1DM's rule behaviour as mapped in
 * FEATURE_MAP §7. Clean-room: every name, every line of code here is
 * ours; the syntax is the public ABP format, the behaviour is
 * re-implemented from the blueprint, never copied.
 *
 * Rule kinds:
 * - [DomainRule] — `||host^` (with optional `$options`).
 * - [UrlPatternRule] — `*ads*`, `|http://…`, plain patterns.
 * - [RegexRule] — `/pattern/`.
 * - [HostsRule] — a bare hostname (hosts-file line, also the shape of
 *   our own `neodm-blocklist.txt`).
 * - [LoadUrlRule] — a pattern with `$loadurl=TARGET`: at main-frame
 *   navigation time the ad redirect is answered with the target
 *   instead of loading (FEATURE_MAP §7.3, §2 step 13). The `$loadurl`
 *   option is NeoDM's own spelling of the loadurl rule type.
 * - [CosmeticRule] — `domain##selector` / `##selector` / `#@#` exception.
 *
 * `$redirect=NAME` is not a separate rule kind: it rides on a domain
 * or URL rule's [RuleOptions.redirect] and names a resource in the
 * [ScriptletCatalog] (our own `noop.*` stubs), returned instead of the
 * blocked resource.
 */
enum class FilterResourceType {
    DOCUMENT, SCRIPT, IMAGE, STYLESHEET, MEDIA, FONT, XHR, SUBDOCUMENT, POPUP, WEBSOCKET, OTHER;

    companion object {
        fun fromOption(token: String): FilterResourceType? = when (token) {
            "document" -> DOCUMENT
            "script" -> SCRIPT
            "image" -> IMAGE
            "stylesheet" -> STYLESHEET
            "media" -> MEDIA
            "font" -> FONT
            "xmlhttprequest" -> XHR
            "subdocument" -> SUBDOCUMENT
            "popup" -> POPUP
            "websocket" -> WEBSOCKET
            "other" -> OTHER
            else -> null
        }
    }
}

/** The `$…` options on a rule (ABP syntax, subset 1DM supports). */
data class RuleOptions(
    /** `$domain=a.com|b.com` — empty = any page. */
    val domains: Set<String> = emptySet(),
    /** `$domain=~a.com` — pages the rule must NOT apply to. */
    val notDomains: Set<String> = emptySet(),
    /** `$third-party` / `$~third-party` — null = either. */
    val thirdParty: Boolean? = null,
    /** `$script`, `$image`, … — empty = any resource type. */
    val types: Set<FilterResourceType> = emptySet(),
    /** `$~script`, … — resource types the rule must NOT apply to. */
    val notTypes: Set<FilterResourceType> = emptySet(),
    val matchCase: Boolean = false,
    /** `$important` — beats an exception rule. */
    val important: Boolean = false,
    /** `$redirect=noopjs` — the catalog resource to return. */
    val redirect: String? = null,
    /** `$loadurl=TARGET` — the loadurl/skip target (see [LoadUrlRule]). */
    val loadUrl: String? = null,
    /** `$badfilter` — the rule disables its twin (see [FilterEngine]). */
    val badFilter: Boolean = false,
    /** `$document` — the rule applies to the whole document. */
    val document: Boolean = false,
    /** `$popup` — the rule applies to popups. */
    val popup: Boolean = false,
) {
    companion object {
        val NONE = RuleOptions()
    }
}

/** One parsed filter rule. [sourceText] is the original list line. */
sealed interface FilterRule {
    val isException: Boolean
    val options: RuleOptions
    val sourceText: String

    /** The request-level match, ignoring the options. */
    fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean

    /** Full match: request + options (domain, third-party, type). */
    fun matches(url: String, pageUrl: String, type: FilterResourceType, isThirdParty: Boolean): Boolean {
        if (!matchesRequest(url, pageUrl, type)) return false
        val o = options
        val pageHost = hostOf(pageUrl)
        if (o.domains.isNotEmpty() && (pageHost == null || o.domains.none { matchesHost(it, pageHost) })) return false
        if (pageHost != null && o.notDomains.any { matchesHost(it, pageHost) }) return false
        if (o.thirdParty != null && o.thirdParty != isThirdParty) return false
        if (o.types.isNotEmpty() && type !in o.types) return false
        if (type in o.notTypes) return false
        return true
    }
}

/** `||host^` — matches the host or any of its subdomains. */
data class DomainRule(
    val host: String,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean {
        val urlHost = hostOf(url) ?: return false
        return matchesHost(host, urlHost)
    }
}

/** A URL pattern (`*ads*`, `|http://…`, `/path?x=` …) — `*` is a wildcard. */
data class UrlPatternRule(
    val pattern: String,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    /** Lazily compiled — the pattern is compiled once, on first use. */
    private val regex: Regex by lazy { patternToRegex(pattern, options.matchCase) }

    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean =
        regex.containsMatchIn(if (options.matchCase) url else url.lowercase())
}

/** `/regex/` — a raw regular expression over the URL. */
data class RegexRule(
    val regex: Regex,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean =
        regex.containsMatchIn(url)
}

/** A bare hostname (hosts-file line). Matches the host or subdomains. */
data class HostsRule(
    val host: String,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean {
        val urlHost = hostOf(url) ?: return false
        return matchesHost(host, urlHost)
    }
}

/**
 * A loadurl/skip rule: a URL pattern plus the target the navigation
 * is answered with instead of the ad redirect (FEATURE_MAP §7.3).
 * Evaluated for main-frame navigations only, by
 * [AdBlock.getUrlSkipTarget]. The pattern is a URL pattern in the
 * same sense as [UrlPatternRule].
 */
data class LoadUrlRule(
    val pattern: String,
    val target: String,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    private val regex: Regex by lazy { patternToRegex(pattern, options.matchCase) }

    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean =
        regex.containsMatchIn(if (options.matchCase) url else url.lowercase())
}

/** `domain##selector` / `##selector` — hide the selector on the page. */
data class CosmeticRule(
    /** Empty = generic (every page). */
    val domains: Set<String>,
    val selector: String,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean {
        if (domains.isEmpty()) return true
        val pageHost = hostOf(pageUrl) ?: return false
        return domains.any { matchesHost(it, pageHost) }
    }
}

/** The host of a URL, lower-cased, without port — null when unparseable. */
fun hostOf(url: String): String? {
    val rest = url.substringAfter("://", missingDelimiterValue = "")
    if (rest.isEmpty()) return null
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    val host = authority.substringBefore('@').substringAfterLast('@')
        .substringBefore(':')
        .trim()
        .lowercase()
        .trimEnd('.')
    return host.ifEmpty { null }
}

/** True when [urlHost] is [ruleHost] or a subdomain of it. */
fun matchesHost(ruleHost: String, urlHost: String): Boolean {
    val rule = ruleHost.lowercase().trimStart('.')
    val host = urlHost.lowercase()
    return host == rule || host.endsWith(".$rule")
}

/** True when the two URLs share a registrable host (same host or one is a subdomain of the other). */
fun isThirdParty(requestUrl: String, pageUrl: String): Boolean {
    val requestHost = hostOf(requestUrl) ?: return true
    val pageHost = hostOf(pageUrl) ?: return true
    if (requestHost == pageHost) return false
    // Same base domain (e.g. a.example.com vs b.example.com) counts as first-party.
    val requestBase = requestHost.split('.').takeLast(2).joinToString(".")
    val pageBase = pageHost.split('.').takeLast(2).joinToString(".")
    return requestBase != pageBase
}

/**
 * Converts an ABP URL pattern to a [Regex]: `*` → `.*`, `^` → a URL
 * separator class, `|` at the start anchors to the URL start, `||`
 * anchors to a domain boundary. Everything else is literal.
 */
fun patternToRegex(pattern: String, matchCase: Boolean): Regex {
    val sb = StringBuilder()
    var i = 0
    var anchoredStart = false
    var anchoredDomain = false
    if (pattern.startsWith("||")) {
        anchoredDomain = true
        i = 2
    } else if (pattern.startsWith("|")) {
        anchoredStart = true
        i = 1
    }
    val body = StringBuilder()
    while (i < pattern.length) {
        when (val c = pattern[i]) {
            '*' -> body.append(".*")
            '^' -> body.append("(?:[^A-Za-z0-9_.%\\-]|$)")
            else -> body.append(Regex.escape(c.toString()))
        }
        i++
    }
    var regex = body.toString()
    if (pattern.endsWith("|")) regex = regex.dropLast(Regex.escape("|").length) + "$"
    if (anchoredDomain) regex = "^[a-z][a-z0-9+\\-.]*://(?:[^/]*\\.)?" + regex
    else if (anchoredStart) regex = "^" + regex
    val options = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
    return Regex(regex, options)
}

/**
 * Parses one filter-list line into a rule, or null when the line is a
 * comment, a header, blank, or a rule kind this engine does not
 * support (unsupported lines are counted by [FilterCompiler], never
 * silently treated as a block).
 *
 * Supported: `||host^`, `/regex/`, `*pattern*`, `|url`, bare hostnames,
 * `##` / `#@#` cosmetics, `$options` (domain, third-party, resource
 * types, match-case, important, redirect, loadurl, badfilter,
 * document, popup), `@@` exceptions. NOT supported (null):
 * scriptlet-injection `#$#` rules (Batch D's userscript engine owns
 * script injection) and `:style()` / `:has()` procedural cosmetics.
 */
object FilterRuleParser {

    private val hostnameRegex = Regex("^[a-z0-9]([a-z0-9\\-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9\\-]*[a-z0-9])?)*$")

    private val knownOptionNames = setOf(
        "domain", "third-party", "script", "image", "stylesheet", "media", "font",
        "xmlhttprequest", "subdocument", "popup", "document", "websocket", "other",
        "match-case", "important", "redirect", "loadurl", "badfilter",
    )

    fun parseLine(line: String): FilterRule? {
        val raw = line.trim()
        if (raw.isEmpty() || raw.startsWith('!') || raw.startsWith('[')) return null
        // Cosmetic rules carry their own `##` / `#@#` separator.
        val cosmetic = parseCosmetic(raw)
        if (cosmetic != null) return cosmetic
        // `#$#` scriptlet injection is NOT parsed here (Batch D).
        if (raw.contains("#\$#")) return null
        // Procedural cosmetics (`:style(`, `:has(`) are not supported.
        if (raw.contains(":style(") || raw.contains(":has(")) return null

        var text = raw
        var isException = false
        if (text.startsWith("@@")) {
            isException = true
            text = text.substring(2)
        }
        val (pattern, options) = splitOptions(text)
        if (options.badFilter) {
            // A `$badfilter` rule disables its twin: it is recorded in
            // the bad-filters set, never added to the match sets.
            return BadFilterMarker(pattern, isException, options, raw)
        }
        if (options.loadUrl != null) {
            return LoadUrlRule(pattern, options.loadUrl, isException, options, raw)
        }
        if (pattern.startsWith("||")) {
            val host = pattern.substring(2).substringBefore('^').substringBefore('/').lowercase()
            if (host.isEmpty()) return null
            return DomainRule(host, isException, options, raw)
        }
        if (pattern.startsWith("/") && pattern.endsWith("/") && pattern.length > 2) {
            val regex = try {
                Regex(pattern.substring(1, pattern.length - 1), if (options.matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE))
            } catch (_: IllegalArgumentException) {
                return null
            }
            return RegexRule(regex, isException, options, raw)
        }
        if (hostnameRegex.matches(pattern.lowercase())) {
            return HostsRule(pattern.lowercase(), isException, options, raw)
        }
        if (pattern.isEmpty()) return null
        return UrlPatternRule(pattern, isException, options, raw)
    }

    private fun parseCosmetic(raw: String): CosmeticRule? {
        val marker = when {
            raw.contains("#@#") -> "#@#"
            raw.contains("##") -> "##"
            else -> return null
        }
        val idx = raw.indexOf(marker)
        val domainPart = raw.substring(0, idx).trim()
        val selector = raw.substring(idx + marker.length).trim()
        if (selector.isEmpty()) return null
        if (selector.contains(":style(") || selector.contains(":has(")) return null
        val domains = if (domainPart.isEmpty()) emptySet() else domainPart.split(',')
            .map { it.trim().lowercase().removePrefix("~") }
            .filter { it.isNotEmpty() }.toSet()
        return CosmeticRule(domains, selector, marker == "#@#", RuleOptions.NONE, raw)
    }

    /**
     * Splits `pattern$options` — the options start at the first `$`
     * whose remainder parses as a comma-separated option list. A `$`
     * inside the pattern itself (e.g. a query value) is left alone.
     */
    private fun splitOptions(text: String): Pair<String, RuleOptions> {
        var idx = text.indexOf('$')
        while (idx >= 0) {
            val rest = text.substring(idx + 1)
            val parsed = parseOptions(rest)
            if (parsed != null) return text.substring(0, idx) to parsed
            idx = text.indexOf('$', idx + 1)
        }
        return text to RuleOptions.NONE
    }

    private fun parseOptions(rest: String): RuleOptions? {
        if (rest.isEmpty()) return null
        val tokens = rest.split(',')
        var domains = emptySet<String>()
        var notDomains = emptySet<String>()
        var thirdParty: Boolean? = null
        val types = mutableSetOf<FilterResourceType>()
        val notTypes = mutableSetOf<FilterResourceType>()
        var matchCase = false
        var important = false
        var redirect: String? = null
        var loadUrl: String? = null
        var badFilter = false
        var document = false
        var popup = false
        for (rawToken in tokens) {
            val token = rawToken.trim()
            if (token.isEmpty()) return null
            val negated = token.startsWith('~')
            val name = token.removePrefix("~").substringBefore('=')
            val value = token.substringAfter('=', missingDelimiterValue = "")
            if (name !in knownOptionNames) return null
            when (name) {
                "domain" -> {
                    if (value.isEmpty()) return null
                    for (d in value.split('|')) {
                        if (d.startsWith('~')) notDomains += d.substring(1).lowercase()
                        else domains += d.lowercase()
                    }
                }
                "third-party" -> thirdParty = !negated
                "match-case" -> matchCase = true
                "important" -> important = true
                "redirect" -> redirect = value.ifEmpty { null } ?: return null
                "loadurl" -> loadUrl = value.ifEmpty { null } ?: return null
                "badfilter" -> badFilter = true
                "document" -> document = true
                "popup" -> popup = true
                else -> {
                    val type = FilterResourceType.fromOption(name) ?: return null
                    if (negated) notTypes += type else types += type
                }
            }
        }
        return RuleOptions(
            domains = domains, notDomains = notDomains, thirdParty = thirdParty,
            types = types, notTypes = notTypes, matchCase = matchCase,
            important = important, redirect = redirect, loadUrl = loadUrl,
            badFilter = badFilter, document = document, popup = popup,
        )
    }
}

/**
 * A `$badfilter` rule: it disables the identical rule in the base
 * engine. It is never a match rule itself — the compiler records its
 * source text in the bad-filters set and the engine skips any block
 * rule whose source text is in that set.
 */
data class BadFilterMarker(
    val pattern: String,
    override val isException: Boolean,
    override val options: RuleOptions,
    override val sourceText: String,
) : FilterRule {
    override fun matchesRequest(url: String, pageUrl: String, type: FilterResourceType): Boolean = false
}
