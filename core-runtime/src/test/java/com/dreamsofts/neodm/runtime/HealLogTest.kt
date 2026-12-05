package com.dreamsofts.neodm.runtime

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * HealLog + diagnostics export tests (Phase 2.12, T092/T093,
 * contracts §8.7–§8.8, FR-1208–FR-1211, SC-12.5).
 *
 * Every heal is recorded with module, failure, action, and outcome;
 * the export re-redacts every value, so the zip can never contain a
 * URL, credential, token, cookie, or query-token; the honest-limits
 * note names every limit the spec lists. Written now; executed in the
 * combined Phase 2 gate.
 */
class HealLogTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("neodm-heallog-test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `every heal is recorded with module, failure, action and outcome`() = runTest {
        val recorded = mutableListOf<List<String?>>()
        val log = HealLog(sink = HealLogSink { module, event, action, outcome ->
            recorded.add(listOf(module, event, action, outcome))
        })
        log.log("core-engine", "STALL_DETECTED", "RECYCLE_CONNECTION", "RECOVERED")
        log.log("core-engine", "DB_CORRUPT", "REBUILD_FROM_SNAPSHOT", "RECOVERED: 2 restored")

        assertEquals(2, recorded.size)
        assertEquals(listOf("core-engine", "STALL_DETECTED", "RECYCLE_CONNECTION", "RECOVERED"), recorded[0])
        assertEquals(
            listOf("core-engine", "DB_CORRUPT", "REBUILD_FROM_SNAPSHOT", "RECOVERED: 2 restored"),
            recorded[1],
        )
    }

    @Test
    fun `a null sink drops writes silently, never throws`() = runTest {
        val log = HealLog(null)
        log.log("core-engine", "STALL_DETECTED", "RECYCLE_CONNECTION", "RECOVERED")
        // No sink, no crash — the assertion is that this returns.
    }

    @Test
    fun `a throwing sink never breaks the caller`() = runTest {
        val log = HealLog(sink = HealLogSink { _, _, _, _ -> throw IllegalStateException("injected: sink down") })
        log.log("core-engine", "STALL_DETECTED", "RECYCLE_CONNECTION", "RECOVERED")
    }

    // ---- Engine-power (2026-12-05): the export sink ----

    @Test
    fun `diagnostic lines reach the export sink as well as logcat`() {
        val logcatLines = mutableListOf<Pair<String, String>>()
        val exportedLines = mutableListOf<Pair<String, String>>()
        val log = HealLog(
            sink = null,
            logcat = { tag, message -> logcatLines.add(tag to message) },
            exportLog = { tag, message -> exportedLines.add(tag to message) },
        )
        log.logDiagnostic("NeoDM/download", "resume id=1 offset=524288 decision=RESUME_BY_SKIP")

        assertEquals(listOf("NeoDM/download" to "resume id=1 offset=524288 decision=RESUME_BY_SKIP"), logcatLines)
        assertEquals(listOf("NeoDM/download" to "resume id=1 offset=524288 decision=RESUME_BY_SKIP"), exportedLines)
    }

    @Test
    fun `a throwing export sink never blocks logcat or the caller`() {
        val logcatLines = mutableListOf<String>()
        val log = HealLog(
            sink = null,
            logcat = { _, message -> logcatLines.add(message) },
            exportLog = { _, _ -> throw IllegalStateException("injected: export down") },
        )
        log.logDiagnostic("NeoDM/download", "resume id=1 offset=524288 decision=RESUME_BY_SKIP")

        assertEquals(listOf("resume id=1 offset=524288 decision=RESUME_BY_SKIP"), logcatLines)
    }

    @Test
    fun `a throwing logcat never blocks the export sink`() {
        val exportedLines = mutableListOf<String>()
        val log = HealLog(
            sink = null,
            logcat = { _, _ -> throw IllegalStateException("injected: logcat down") },
            exportLog = { _, message -> exportedLines.add(message) },
        )
        log.logDiagnostic("NeoDM/download", "resume id=1 offset=524288 decision=RESUME_BY_SKIP")

        assertEquals(listOf("resume id=1 offset=524288 decision=RESUME_BY_SKIP"), exportedLines)
    }

    @Test
    fun `export lines are redacted like logcat lines`() {
        val exportedLines = mutableListOf<String>()
        val log = HealLog(
            sink = null,
            logcat = null,
            exportLog = { _, message -> exportedLines.add(message) },
        )
        log.logDiagnostic("NeoDM/download", "probe https://example.test/f.bin?token=abc123 status=200")

        assertEquals(1, exportedLines.size)
        assertFalse(exportedLines[0].contains("example.test"))
        assertFalse(exportedLines[0].contains("abc123"))
        assertTrue(exportedLines[0].contains("[redacted-url]"))
    }

    @Test
    fun `urls and credential parameters are redacted at write time`() {
        val redacted = HealLog.redact(
            "refresh failed for https://example.test/f.bin?token=abc123&sig=deadbeef",
        )
        assertFalse(redacted.contains("example.test"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("deadbeef"))
        assertTrue(redacted.contains("[redacted-url]"))
    }

    @Test
    fun `a bare token parameter without a url is redacted too`() {
        val redacted = HealLog.redact("refresh failed: token=abc123")
        assertFalse(redacted.contains("abc123"))
        assertTrue(redacted.contains("token=[redacted]"))
    }

    @Test
    fun `the diagnostics export contains no secret`() {
        val output = File(dir, "diagnostics.zip")
        val entries = listOf(
            HealLogExportEntry(
                ts = 1_000_000L,
                module = "core-engine",
                event = "LINK_REFRESH_FAILED",
                action = "REFRESH",
                outcome = "FAILED: https://example.test/f.bin?token=abc123",
            ),
            HealLogExportEntry(
                ts = 1_001_000L,
                module = "core-runtime",
                event = "DB_REBUILD",
                action = "REBUILD_FROM_SNAPSHOT",
                outcome = "RECOVERED: 2 restored",
            ),
        )
        DiagnosticsExport.export(
            outputFile = output,
            healEntries = entries,
            moduleLines = listOf("core-engine: OK", "core-runtime: OK"),
            appInfo = "NeoDM (debug), Android API 36",
        )
        assertTrue(output.exists())
        val text = ZipFile(output).use { zip ->
            zip.entries().toList().joinToString("\n") { entry ->
                zip.getInputStream(entry).readAllBytes().toString(Charsets.UTF_8)
            }
        }
        assertFalse(text.contains("example.test"))
        assertFalse(text.contains("abc123"))
        assertFalse(text.contains("token="))
        assertTrue(text.contains("[redacted-url]"))
        assertTrue(text.contains("RECOVERED: 2 restored"))
    }

    @Test
    fun `the export carries the heal log, module health, limits and app info`() {
        val output = File(dir, "diagnostics.zip")
        DiagnosticsExport.export(
            outputFile = output,
            healEntries = listOf(
                HealLogExportEntry(1_000_000L, "core-engine", "STALL_DETECTED", "RECYCLE_CONNECTION", "RECOVERED"),
            ),
            moduleLines = listOf("core-engine: OK"),
            appInfo = "NeoDM (debug), Android API 36",
        )
        val names = ZipFile(output).use { zip -> zip.entries().toList().map { it.name } }
        assertEquals(
            listOf(
                DiagnosticsExport.HEAL_LOG_ENTRY_NAME,
                DiagnosticsExport.MODULES_ENTRY_NAME,
                DiagnosticsExport.LIMITS_ENTRY_NAME,
                DiagnosticsExport.APP_INFO_ENTRY_NAME,
            ),
            names,
        )
        val limits = ZipFile(output).use { zip ->
            zip.getInputStream(zip.getEntry(DiagnosticsExport.LIMITS_ENTRY_NAME))
                .readAllBytes().toString(Charsets.UTF_8)
        }
        assertEquals(HonestLimits.TEXT, limits.trim())
    }

    @Test
    fun `the honest-limits note names every limit the spec lists`() {
        val text = HonestLimits.TEXT
        assertTrue(text.contains("OS force-stop"))
        assertTrue(text.contains("Doze"))
        assertTrue(text.contains("bad storage"))
        assertTrue(text.contains("wrong credentials"))
    }

    @Test
    fun `the honest-limits note says what self-heal does`() {
        val text = HonestLimits.TEXT
        assertTrue(text.contains("retries a stalled download"))
        assertTrue(text.contains("rebuilds a corrupt database"))
        assertTrue(text.contains("resumes a download when disk space returns"))
    }
}
