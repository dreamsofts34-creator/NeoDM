package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.automation.CommandSchema
import com.dreamsofts.neodm.browser.BrowserDownloadListener
import com.dreamsofts.neodm.browser.BrowserEngine
import com.dreamsofts.neodm.browser.BrowserProfile
import com.dreamsofts.neodm.browser.PageLink
import com.dreamsofts.neodm.browser.SniffedMedia
import com.dreamsofts.neodm.browser.SniffedMediaSource
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 7.6 (T083, SC-7.6): the browser tools.
 *
 * Runs on the JVM against a fake `BrowserEngine` (no WebView): open →
 * navigate → extract links/media → `add_download` with
 * `SourceType.MCP`; Browser permission OFF → refused; page-text read /
 * form / click → refused (those tools do not exist); no `BrowserEngine`
 * → "browser not ready"; empty page → empty list, not an error.
 */
class McpBrowserTest {

    private class FakeBrowserEngine(
        var links: List<PageLink> = listOf(
            PageLink("https://example.com/file.zip", "file.zip"),
            PageLink("https://example.com/setup.exe", "setup"),
        ),
        var media: List<SniffedMedia> = listOf(
            SniffedMedia(
                "https://example.com/video.mp4",
                "video/mp4",
                1_024L,
                SniffedMediaSource.DIRECT,
            ),
        ),
    ) : BrowserEngine {
        val opened = mutableListOf<String>()
        val navigated = mutableListOf<Pair<String, String>>()
        var tabsOpened = 0

        override fun openTab(url: String?, profile: BrowserProfile): String {
            tabsOpened++
            val id = "tab-$tabsOpened"
            opened += id
            if (url != null) navigated += id to url
            return id
        }

        override fun loadUrl(tabId: String, url: String) {
            navigated += tabId to url
        }

        override fun setDownloadListener(listener: BrowserDownloadListener?) = Unit
        override fun cookiesFor(url: String): String? = null
        override fun sniffedMedia(tabId: String): List<SniffedMedia> = media
        override suspend fun extractLinks(tabId: String): List<PageLink> = links
        override fun suspendTab(tabId: String) = Unit
        override fun closeTab(tabId: String) = Unit
        override fun restoreTab(tabId: String) = Unit
        override fun goBack(tabId: String): Boolean = false
        override fun goForward(tabId: String): Boolean = false
        override fun reload(tabId: String) = Unit
        override fun findInPage(tabId: String, query: String) = Unit
        override fun findNext(tabId: String) = Unit
        override fun findPrevious(tabId: String) = Unit
        override fun clearFind(tabId: String) = Unit
        override fun setDesktopMode(tabId: String, enabled: Boolean) = Unit
    }

    private fun args(url: String): JsonObject = buildJsonObject { put("url", url) }

    private fun registryWith(
        engine: BrowserEngine?,
        allowed: Boolean = true,
    ): Triple<McpToolRegistry, FakeMcpCommands, RecordingAuditLogger> {
        val commands = FakeMcpCommands()
        val audit = RecordingAuditLogger()
        val registry = McpToolRegistry(
            commands = commands,
            permissionGate = FakePermissionGate(allowed),
            audit = audit,
            freeDiskBytes = { 0L },
            extraTools = BrowserTools(engine),
        )
        return Triple(registry, commands, audit)
    }

    @Test
    fun `open navigate extract then add_download with SourceType MCP`() = runTest {
        val engine = FakeBrowserEngine()
        val (registry, commands) = registryWith(engine)
        val opened = registry.callByName("browser_open", args("https://example.com/"), "d1")
        assertEquals(
            "https://example.com/",
            opened["url"]?.jsonPrimitive?.content,
        )
        assertEquals(1, engine.tabsOpened)
        // Navigate reuses the implicit tab — no second tab opens.
        registry.callByName("browser_navigate", args("https://example.com/page"), "d1")
        assertEquals(1, engine.tabsOpened)

        val links = registry.callByName("browser_extract_links", JsonObject(emptyMap()), "d1")
        val linkUrls = links["links"]!!.jsonArray.map {
            it.jsonObject["url"]?.jsonPrimitive?.content
        }
        assertEquals(
            listOf("https://example.com/file.zip", "https://example.com/setup.exe"),
            linkUrls,
        )
        val media = registry.callByName("browser_extract_media", JsonObject(emptyMap()), "d1")
        assertEquals(
            "https://example.com/video.mp4",
            media["media"]!!.jsonArray[0].jsonObject["url"]?.jsonPrimitive?.content,
        )

        // The extracted URL maps to add_download with SourceType.MCP
        // (the client picks a link and adds it — extraction never
        // enqueues by itself).
        val id = commands.add(
            EnqueueRequest(url = linkUrls[0]!!, sourceType = SourceType.MCP),
        )
        assertEquals(1L, id)
        assertEquals(SourceType.MCP, commands.added[0].sourceType)
    }

    @Test
    fun `Browser permission OFF refuses every browser tool`() = runTest {
        val (registry, _, audit) = registryWith(FakeBrowserEngine(), allowed = false)
        for (tool in listOf("browser_open", "browser_navigate", "browser_extract_links", "browser_extract_media")) {
            try {
                registry.callByName(tool, args("https://example.com/"), "d1")
                fail("$tool must refuse when the Browser category is OFF")
            } catch (e: ToolCallException) {
                assertTrue(e.message!!.contains("BROWSER"))
            }
        }
        assertEquals(4, audit.entries.count { it.outcome == AuditOutcome.DENIED })
        assertTrue(audit.entries.all { it.tool.startsWith("browser_") })
    }

    @Test
    fun `page-text read form click are refused - those tools do not exist`() = runTest {
        val (registry) = registryWith(FakeBrowserEngine())
        for (tool in listOf("browser_read_text", "browser_fill_form", "browser_click", "browser_get_text")) {
            try {
                registry.callByName(tool, JsonObject(emptyMap()), "d1")
                fail("$tool must not exist")
            } catch (e: ToolCallException) {
                assertTrue(e.message!!.contains("unknown tool"))
            }
        }
    }

    @Test
    fun `no BrowserEngine - browser not ready`() = runTest {
        val (registry) = registryWith(null)
        for (tool in listOf("browser_open", "browser_navigate", "browser_extract_links", "browser_extract_media")) {
            try {
                registry.callByName(tool, args("https://example.com/"), "d1")
                fail("$tool must refuse without an engine")
            } catch (e: ToolCallException) {
                assertTrue(e.message!!.contains("browser not ready"))
            }
        }
    }

    @Test
    fun `empty page - empty list, not an error`() = runTest {
        val engine = FakeBrowserEngine(links = emptyList(), media = emptyList())
        val (registry) = registryWith(engine)
        registry.callByName("browser_open", args("https://example.com/empty"), "d1")
        val links = registry.callByName("browser_extract_links", JsonObject(emptyMap()), "d1")
        assertEquals(0, links["links"]!!.jsonArray.size)
        val media = registry.callByName("browser_extract_media", JsonObject(emptyMap()), "d1")
        assertEquals(0, media["media"]!!.jsonArray.size)
    }

    @Test
    fun `browser tools are registered with the baseline tools`() {
        val (registry) = registryWith(FakeBrowserEngine())
        val names = registry.registeredTools().map { it.tool.toolName } +
            registry.registeredExtraTools().map { it.toolName }
        assertEquals(
            listOf(
                "list_downloads", "add_download", "pause_downloads",
                "resume_downloads", "remove_downloads", "start_queue",
                "stop_queue", "browser_open", "browser_navigate",
                "browser_extract_links", "browser_extract_media",
            ),
            names,
        )
        // The schemas are JSON Schemas (same shape as CommandSchema's).
        val open = registry.registeredExtraTools().first { it.toolName == "browser_open" }
        assertEquals(listOf("url"), open.schema["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            listOf("url"),
            open.schema["properties"]!!.jsonObject.keys.toList(),
        )
        assertEquals(
            CommandSchema.schemaFor(
                com.dreamsofts.neodm.automation.McpTool.LIST_DOWNLOADS,
            )["type"]?.jsonPrimitive?.content,
            open.schema["type"]?.jsonPrimitive?.content,
        )
    }
}
