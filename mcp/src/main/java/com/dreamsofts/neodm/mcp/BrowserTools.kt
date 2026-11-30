package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.browser.BrowserEngine
import com.dreamsofts.neodm.browser.SniffedMedia
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Phase 7.6 (T084, FR-751–FR-757, contracts §11): the 4 browser tools.
 *
 * Exactly `browser_open`, `browser_navigate`, `browser_extract_links`,
 * `browser_extract_media` — driving the `:feature-browser` engine
 * ([BrowserEngine]). Page-content reading, form interaction, and
 * clicking are refused by construction: those tools do not exist, and
 * the registry answers "unknown tool" for them.
 *
 * - Lazy start: the browser opens on first use; a single implicit tab
 *   is the v1.2 scope (no tab management tools, no tab id in results).
 * - `browser_extract_links` harvests `<a href>` via the engine's
 *   JS-evaluate link-harvest method (GO decision — the sniffer cannot
 *   see DOM links). `browser_extract_media` rides on the 4.3 sniffer
 *   (`sniffedMedia`).
 * - Results map to `add_download`: the extracted URLs are the input
 *   the client passes to `add_download` (which tags `SourceType.MCP`
 *   via `CommandSchema.toEnqueueRequest`). Extraction never enqueues
 *   by itself — one extract call must never start dozens of
 *   downloads.
 * - No engine, no tools (FR-755): when [engine] is null, every tool
 *   refuses with "browser not ready" — never a half-built engine.
 *   The engine is null in the app graph until a remote-engine proxy
 *   lands (T085 record, `compile-7-6.md`); the tools + tests prove the
 *   logic against a fake in the meantime.
 */
class BrowserTools(
    private val engine: BrowserEngine?,
) : ExtraToolSet {

    companion object {
        const val BROWSER_OPEN = "browser_open"
        const val BROWSER_NAVIGATE = "browser_navigate"
        const val BROWSER_EXTRACT_LINKS = "browser_extract_links"
        const val BROWSER_EXTRACT_MEDIA = "browser_extract_media"

        val TOOL_NAMES = listOf(
            BROWSER_OPEN,
            BROWSER_NAVIGATE,
            BROWSER_EXTRACT_LINKS,
            BROWSER_EXTRACT_MEDIA,
        )

        private val DESCRIPTIONS = mapOf(
            BROWSER_OPEN to
                "Open a URL in the phone's in-app browser (lazy start, one implicit tab).",
            BROWSER_NAVIGATE to
                "Navigate the in-app browser's implicit tab to a URL.",
            BROWSER_EXTRACT_LINKS to
                "List the hyperlinks on the current page (href + text). Page-text reading, forms, and clicking are out of scope and refused.",
            BROWSER_EXTRACT_MEDIA to
                "List the media the browser observed on the current page (direct files + playlists).",
        )
    }

    /** The single implicit tab (null until the first open/navigate). */
    private var tabId: String? = null

    override fun tools(): List<ExtraRegisteredTool> =
        TOOL_NAMES.map { name ->
            ExtraRegisteredTool(
                toolName = name,
                description = DESCRIPTIONS.getValue(name),
                schema = schemaFor(name),
            )
        }

    override fun categoryFor(toolName: String): McpPermissionCategory? =
        if (toolName in TOOL_NAMES) McpPermissionCategory.BROWSER else null

    override suspend fun execute(
        toolName: String,
        args: JsonObject,
        callerId: String,
    ): JsonObject {
        val eng = engine ?: throw ToolCallException(
            "browser not ready — the in-app browser engine is not available yet",
        )
        return when (toolName) {
            BROWSER_OPEN -> {
                val url = requireHttpUrl(args, toolName)
                tabId = eng.openTab(url)
                buildJsonObject { put("url", url) }
            }
            BROWSER_NAVIGATE -> {
                val url = requireHttpUrl(args, toolName)
                val existing = tabId
                if (existing == null) {
                    // Lazy start: the first navigate opens the
                    // implicit tab at the URL (openTab already loads
                    // it — no second load).
                    tabId = eng.openTab(url)
                } else {
                    eng.loadUrl(existing, url)
                }
                buildJsonObject { put("url", url) }
            }
            BROWSER_EXTRACT_LINKS -> {
                val tab = tabId ?: return buildJsonObject {
                    putJsonArray("links") {}
                }
                val links = eng.extractLinks(tab)
                buildJsonObject {
                    putJsonArray("links") {
                        for (link in links) {
                            add(buildJsonObject {
                                put("url", link.url)
                                put("text", link.text)
                            })
                        }
                    }
                }
            }
            BROWSER_EXTRACT_MEDIA -> {
                val tab = tabId ?: return buildJsonObject {
                    putJsonArray("media") {}
                }
                val media = eng.sniffedMedia(tab)
                buildJsonObject {
                    putJsonArray("media") {
                        for (entry in media) {
                            add(mediaJson(entry))
                        }
                    }
                }
            }
            else -> throw ToolCallException("unknown tool: $toolName")
        }
    }

    private fun mediaJson(entry: SniffedMedia): JsonObject =
        buildJsonObject {
            put("url", entry.url)
            put("mimeType", entry.mimeType)
            put("contentLength", entry.contentLength)
            put("source", entry.source.name)
        }

    private fun requireHttpUrl(args: JsonObject, toolName: String): String {
        val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw ToolCallException("$toolName needs an http(s) URL")
        }
        return url
    }

    private fun schemaFor(toolName: String): JsonObject =
        when (toolName) {
            BROWSER_OPEN, BROWSER_NAVIGATE -> buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("url") {
                        put("type", "string")
                        put("description", "URL to open")
                    }
                }
                putJsonArray("required") { add("url") }
                put("additionalProperties", false)
            }
            BROWSER_EXTRACT_LINKS, BROWSER_EXTRACT_MEDIA -> buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {}
                putJsonArray("required") {}
                put("additionalProperties", false)
            }
            else -> throw IllegalArgumentException("unknown browser tool: $toolName")
        }
}
