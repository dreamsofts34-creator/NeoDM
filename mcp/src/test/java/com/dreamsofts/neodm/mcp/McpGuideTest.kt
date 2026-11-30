package com.dreamsofts.neodm.mcp

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 7.3 (T055, FR-728, SC-7.3): the client-compatibility guide
 * exists and states the two hard limits — Claude.ai / Claude Desktop
 * custom connectors cannot reach the LAN server, and the `mcp-remote`
 * stdio bridge is the way in for them — plus the TLS two-mode guide.
 * Content assertion, not a live client test (no Claude client runs
 * in this sandbox).
 */
class McpGuideTest {

    private fun guideText(): String {
        val root = generateSequence(java.io.File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root (settings.gradle.kts) not found above user.dir")
        val guide = java.io.File(root, "mcp/src/main/assets/mcp-clients.md")
        assertTrue("guide missing: ${guide.path}", guide.isFile)
        return guide.readText()
    }

    @Test
    fun `guide states Claude ai and Desktop cannot reach the LAN server`() {
        val text = guideText()
        assertTrue(text.contains("Claude.ai"))
        assertTrue(text.contains("Claude Desktop"))
        assertTrue(text.contains("cannot", ignoreCase = true))
        assertTrue(text.contains("private IP", ignoreCase = true))
    }

    @Test
    fun `guide documents the mcp-remote stdio bridge`() {
        val text = guideText()
        assertTrue(text.contains("mcp-remote"))
        assertTrue(text.contains("stdio", ignoreCase = true))
    }

    @Test
    fun `guide covers the documented clients and both TLS modes`() {
        val text = guideText()
        assertTrue(text.contains("Claude Code"))
        assertTrue(text.contains("--transport http"))
        assertTrue(text.contains("Cursor"))
        assertTrue(text.contains("MCP Inspector"))
        assertTrue(text.contains("NODE_EXTRA_CA_CERTS"))
        assertTrue(text.contains("LAN-only HTTP", ignoreCase = true))
        assertTrue(text.contains("warning", ignoreCase = true))
    }
}
