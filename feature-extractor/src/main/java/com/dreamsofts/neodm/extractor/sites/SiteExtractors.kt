package com.dreamsofts.neodm.extractor.sites

import com.dreamsofts.neodm.extractor.ExtractContext
import com.dreamsofts.neodm.extractor.ExtractResult
import com.dreamsofts.neodm.extractor.Extractor
import com.dreamsofts.neodm.extractor.ExtractorRegistry
import com.dreamsofts.neodm.extractor.FetchResult
import com.dreamsofts.neodm.extractor.ManifestFetcher
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Site-extractor framework (Phase 5.6, FR-539/FR-543, T137): one small
 * [Extractor] per site, registered by URL pattern. A site extractor
 * talks to the site's public JSON API through the shared fetch seam
 * ([ManifestFetcher] — extraction input, never a download, G-7) and
 * parses the response with [Json.parseToJsonElement] (no codegen, no
 * new plugin; `kotlinx.serialization-json` is already in the tree).
 *
 * Adding a site is one extractor + its tests (+ its site-gate record):
 * the core engine, the [Extractor] interface, and this framework do
 * not change. A site's API change breaks only its own extractor
 * (FR-542) — each extractor owns its URL pattern, its API URL, and
 * its response parsing, and shares nothing mutable with the others.
 */
abstract class JsonApiSiteExtractor(
    protected val fetcher: ManifestFetcher,
    protected val json: Json = Json { ignoreUnknownKeys = true },
) : Extractor {

    /** The host this extractor serves, e.g. `"archive.org"`. */
    protected abstract val host: String

    /**
     * True when [url] is a page this extractor handles. Pure URL
     * parsing — no fetch, no side effect.
     */
    protected abstract fun matches(url: String): Boolean

    /** The public API URL for the page [url]. Only called after [matches]. */
    protected abstract fun apiUrl(url: String): String

    /**
     * Parses the API response for the page [pageUrl] into a result.
     * `protected open` so the maintenance drill (5.7) can demonstrate
     * a one-extractor fix as a subclass override; production code
     * never overrides it outside the extractor's own file.
     */
    protected open fun parseResponse(pageUrl: String, jsonText: String): ExtractResult {
        return ExtractResult.Error("no parser for this site")
    }

    final override fun supports(url: String): Boolean =
        try {
            matches(url)
        } catch (_: Exception) {
            false
        }

    final override suspend fun extract(
        url: String,
        context: ExtractContext,
    ): ExtractResult {
        if (!matches(url)) {
            return ExtractResult.NotSupported("not a $host URL: $url")
        }
        return when (val fetched = fetcher.fetchText(apiUrl(url), context)) {
            is FetchResult.Err -> ExtractResult.Error(fetched.reason)
            is FetchResult.Ok -> try {
                parseResponse(url, fetched.text)
            } catch (e: Exception) {
                // A malformed API response is a typed error, never a
                // crash (contracts §9.6) — and never swallowed
                // cancellation: the fetch seam throws nothing here.
                ExtractResult.Error("invalid $host response: ${e.message}")
            }
        }
    }

    /** Parses [jsonText] into an object, or returns null when it is not JSON. */
    protected fun parseObject(jsonText: String): JsonObject? =
        try {
            json.parseToJsonElement(jsonText).jsonObject
        } catch (_: Exception) {
            null
        }

    protected companion object {
        /** Parses [url] into a [URI], or null when it is not a URL. */
        fun uriOf(url: String): URI? =
            try {
                URI(url)
            } catch (_: Exception) {
                null
            }

        /**
         * True when [uri]'s host is [host], allowing an optional `www.`
         * prefix. Scheme must be http(s) — a site page is never a
         * `file:` / `blob:` URL.
         */
        fun hostMatches(uri: URI, host: String): Boolean {
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val actual = uri.host?.lowercase() ?: return false
            return actual == host || actual == "www.$host"
        }

        /** The path segments of [uri], without empty segments. */
        fun pathSegments(uri: URI): List<String> =
            (uri.rawPath ?: "").split("/").filter { it.isNotEmpty() }
    }
}

/** Lenient JSON access helpers — the public APIs are loosely typed. */
internal fun JsonObject.stringOrNull(name: String): String? {
    val value = this[name] as? JsonPrimitive ?: return null
    return if (value.isString) value.content else null
}

internal fun JsonObject.longOrNull(name: String): Long? {
    val value = this[name] as? JsonPrimitive ?: return null
    return try {
        value.content.toLong()
    } catch (_: NumberFormatException) {
        null
    }
}

/** A member that may be a string or a list of strings (e.g. a format). */
internal fun JsonObject.stringListOrNull(name: String): List<String>? {
    return when (val value = this[name]) {
        is JsonPrimitive -> if (value.isString) listOf(value.content) else null
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        else -> null
    }
}

internal fun JsonObject.objectOrNull(name: String): JsonObject? =
    this[name] as? JsonObject

internal fun JsonObject.arrayOrNull(name: String): JsonArray? =
    this[name] as? JsonArray

/**
 * The site extractors (Phase 5.6, FR-539/FR-540, T137/T138): the
 * registry helper. Registration order is the precedence — site
 * extractors before the generic manifest extractor, which claims
 * every http(s) URL and must come last (see
 * `AppModule.provideExtractor`).
 */
object SiteExtractors {

    /** All first sites, in registration order. */
    fun all(fetcher: ManifestFetcher): List<Extractor> =
        listOf(
            ArchiveOrgExtractor(fetcher),
            WikimediaCommonsExtractor(fetcher),
            FramatubeExtractor(fetcher),
        )

    /** Registers every site extractor into [registry]. Startup-only. */
    fun registerInto(registry: ExtractorRegistry, fetcher: ManifestFetcher) {
        all(fetcher).forEach { registry.register(it) }
    }
}
