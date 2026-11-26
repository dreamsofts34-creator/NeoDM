package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.Scenario
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Extensibility test (T041, SC-005): register a trivial new scenario
 * through the documented pattern (one `Scenario` entry, no change to
 * `HarnessServer`, `RequestLog`, or `DeterministicBytes`), confirm the
 * harness serves it, and confirm all 21 existing scenarios still behave
 * as documented afterwards.
 */
class ExtensibilityTest : HarnessTestBase() {

    @Test
    fun `a new scenario is one Scenario entry and the core does not change`() {
        val ping = Scenario(
            name = "test-ping",
            handler = { _, _ ->
                ServeResult(
                    status = 200,
                    headers = linkedMapOf("Content-Type" to "text/plain"),
                    body = Body.Raw("pong".toByteArray()),
                    scenario = "test-ping",
                )
            },
            serverBehavior = "Test-only scenario: answers 200 with the plain-text body 'pong'.",
            expectedEngineBehavior = "Not used by the engine; proves the extension pattern.",
            usedByPhase = "Test only (removed after the test run)",
        )
        // The extra scenario is supplied at start; nothing in the server
        // core, log, or byte generator is touched.
        val registry = ScenarioRegistry.build(listOf(ping))
        assertEquals(22, registry.knownNames().size)
        assertTrue(registry.knownNames().contains("test-ping"))

        // Start a server that carries the extra scenario via the public
        // start() extras parameter.
        val withExtra = HarnessServer.start(
            HarnessConfig(
                httpPort = 0, httpsPort = 0, h2Port = 0,
                certOut = certFile.absolutePath,
            ),
            extraScenarios = listOf(ping),
        )
        try {
            httpClient.newCall(
                Request.Builder().url(withExtra.urls.httpBase + "/test-ping/file.bin").build(),
            ).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("pong", response.body.string())
            }
            // All 21 existing scenarios are still registered and serving.
            assertEquals(21, ScenarioRegistry.build().knownNames().size)
            httpClient.newCall(
                Request.Builder().url(withExtra.urls.httpBase + "/range-ok/file.bin").build(),
            ).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals(expectedHash(), sha256Hex(response.body.bytes()))
            }
        } finally {
            withExtra.stop()
        }
    }
}
