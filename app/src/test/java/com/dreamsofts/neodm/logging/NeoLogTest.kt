package com.dreamsofts.neodm.logging

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spec 017 (§4): the debug-log capture tests — ring buffer, file
 * rotation, export header, filtering. Plain JUnit: the logger never
 * touches Android APIs on this path (logcat is guarded, Build only
 * runs inside [NeoLog.deviceInfo], which these tests never call).
 */
class NeoLogTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neolog-test").toFile()
        NeoLog.initForTest(tempDir)
    }

    @After
    fun tearDown() {
        NeoLog.initForTest(null)
        tempDir.deleteRecursively()
    }

    @Test
    fun `ring buffer keeps only the last 500 lines`() {
        repeat(520) { i -> NeoLog.i(LogTags.DOWNLOAD, "line $i") }
        assertEquals(500, NeoLog.size())
        val entries = NeoLog.entries()
        assertEquals("line 20", entries.first().message)
        assertEquals("line 519", entries.last().message)
    }

    @Test
    fun `filterEntries filters by level`() {
        val entries = listOf(
            LogEntry(1, LogLevel.INFO, "download", "started"),
            LogEntry(2, LogLevel.ERROR, "download", "failed"),
            LogEntry(3, LogLevel.ERROR, "browser", "crashed"),
        )
        val filtered = NeoLog.filterEntries(entries, LogLevel.ERROR, null, "")
        assertEquals(2, filtered.size)
        assertTrue(filtered.all { it.level == LogLevel.ERROR })
    }

    @Test
    fun `filterEntries filters by tag and query`() {
        val entries = listOf(
            LogEntry(1, LogLevel.INFO, "download", "Started: a.mp4"),
            LogEntry(2, LogLevel.INFO, "download", "Completed: b.mp4"),
            LogEntry(3, LogLevel.INFO, "network", "wifi=true"),
        )
        assertEquals(2, NeoLog.filterEntries(entries, null, "download", "").size)
        assertEquals(1, NeoLog.filterEntries(entries, null, null, "a.mp4").size)
        assertEquals(1, NeoLog.filterEntries(entries, null, null, "WIFI").size)
        assertEquals(0, NeoLog.filterEntries(entries, null, "browser", "").size)
    }

    @Test
    fun `hostOf returns the host only, never query or path`() {
        assertEquals("www.google.com", NeoLog.hostOf("https://www.google.com/search?q=example&token=secret"))
        assertEquals("example.com", NeoLog.hostOf("https://example.com:8080/a/b?x=1#frag"))
        assertEquals("-", NeoLog.hostOf("about:blank"))
        assertEquals("-", NeoLog.hostOf(""))
        assertEquals("-", NeoLog.hostOf("not a url :::"))
    }

    @Test
    fun `file rotation keeps two files under the cap`() {
        NeoLog.initForTest(tempDir, maxFileBytes = 512)
        repeat(50) { i -> NeoLog.i(LogTags.DOWNLOAD, "rotation line $i " + "x".repeat(40)) }
        val current = File(tempDir, "neodm-log.txt")
        val backup = File(tempDir, "neodm-log.1.txt")
        assertTrue(current.exists())
        assertTrue(backup.exists())
        // Each file stays near the cap (one line over, at most).
        assertTrue(current.length() <= 512 + 120)
        assertTrue(backup.length() <= 512 + 120)
        // The newest line survives in the current file.
        assertTrue(current.readText().contains("rotation line 49"))
    }

    @Test
    fun `export header carries device and app info`() {
        val info = DeviceInfo(
            appVersion = "1.0.0-beta.1",
            versionCode = 1000003,
            androidVersion = "11",
            apiLevel = 30,
            deviceModel = "Xiaomi M2003J15SC",
            abi = "arm64-v8a",
        )
        val header = NeoLog.formatHeader(info, exportedAtMillis = 1_764_554_400_000L)
        assertTrue(header.contains("NeoDM 1.0.0-beta.1 (build 1000003)"))
        assertTrue(header.contains("Android 11 (API 30)"))
        assertTrue(header.contains("Device: Xiaomi M2003J15SC"))
        assertTrue(header.contains("ABI: arm64-v8a"))
        // The exported timestamp uses the system zone, so only its
        // shape is asserted, never the exact hour.
        assertTrue(header.contains(Regex("Exported: \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")))
    }

    @Test
    fun `export header carries the WebView version when known (spec 023 B-03)`() {
        val info = DeviceInfo(
            appVersion = "1.0.0-beta.1",
            versionCode = 1000003,
            androidVersion = "11",
            apiLevel = 30,
            deviceModel = "Xiaomi M2003J15SC",
            abi = "arm64-v8a",
            webViewVersion = "131.0.6778.39",
        )
        val header = NeoLog.formatHeader(info, exportedAtMillis = 1_764_554_400_000L)
        assertTrue(header.contains("WebView: 131.0.6778.39"))
    }

    @Test
    fun `export header omits the WebView line when unknown (spec 023 B-03)`() {
        val info = DeviceInfo(
            appVersion = "1.0.0-beta.1",
            versionCode = 1000003,
            androidVersion = "11",
            apiLevel = 30,
            deviceModel = "Xiaomi M2003J15SC",
            abi = "arm64-v8a",
        )
        val header = NeoLog.formatHeader(info, exportedAtMillis = 1_764_554_400_000L)
        assertTrue(!header.contains("WebView:"))
    }

    @Test
    fun `export header carries the WebView settings snapshot when known (spec 025 Batch A)`() {
        val info = DeviceInfo(
            appVersion = "1.0.0-beta.5",
            versionCode = 1000007,
            androidVersion = "11",
            apiLevel = 30,
            deviceModel = "Xiaomi M2003J15SC",
            abi = "arm64-v8a",
            webViewSettings = WebViewSettingsSnapshot(
                mixedContentMode = "NEVER_ALLOW",
                mediaPlaybackRequiresUserGesture = true,
                thirdPartyCookies = true,
                userAgent = "Mozilla/5.0 (Linux; Android 11) Chrome/126.0.0.0 Mobile Safari/537.36",
            ),
        )
        val header = NeoLog.formatHeader(info, exportedAtMillis = 1_764_554_400_000L)
        assertTrue(
            header.contains(
                "WebView settings: mixed-content=NEVER_ALLOW, gesture=true, " +
                    "third-party-cookies=true, UA=Mozilla/5.0 (Linux; Android 11) Chrome/126.0.0.0 Mobile Safari/537.36",
            ),
        )
    }

    @Test
    fun `export header carries the service-worker bridge flag when installed (spec 025 Batch E)`() {
        val info = DeviceInfo(
            appVersion = "1.0.0-beta.5",
            versionCode = 1000007,
            androidVersion = "11",
            apiLevel = 30,
            deviceModel = "Xiaomi M2003J15SC",
            abi = "arm64-v8a",
            webViewSettings = WebViewSettingsSnapshot(
                mixedContentMode = "NEVER_ALLOW",
                mediaPlaybackRequiresUserGesture = true,
                thirdPartyCookies = true,
                userAgent = "Mozilla/5.0 (Linux; Android 11) Chrome/126.0.0.0 Mobile Safari/537.36",
                serviceWorkerBridgeInstalled = true,
            ),
        )
        val header = NeoLog.formatHeader(info, exportedAtMillis = 1_764_554_400_000L)
        assertTrue(header.contains("sw-bridge=true"))
        // And the default (not installed) still reads false.
        val absent = WebViewSettingsSnapshot(
            mixedContentMode = "NEVER_ALLOW",
            mediaPlaybackRequiresUserGesture = true,
            thirdPartyCookies = true,
            userAgent = "UA",
        )
        assertTrue(absent.format().contains("sw-bridge=false"))
    }

    @Test
    fun `export header omits the WebView settings line when unknown (spec 025 Batch A)`() {
        val info = DeviceInfo(
            appVersion = "1.0.0-beta.5",
            versionCode = 1000007,
            androidVersion = "11",
            apiLevel = 30,
            deviceModel = "Xiaomi M2003J15SC",
            abi = "arm64-v8a",
        )
        val header = NeoLog.formatHeader(info, exportedAtMillis = 1_764_554_400_000L)
        assertTrue(!header.contains("WebView settings:"))
    }

    @Test
    fun `export text lists entries in order after the header`() {
        val info = DeviceInfo("1.0.0-beta.1", 1000003, "11", 30, "Xiaomi M2003J15SC", "arm64-v8a")
        NeoLog.i(LogTags.DOWNLOAD, "first line")
        NeoLog.e(LogTags.DOWNLOAD, "second line")
        val text = NeoLog.exportText(info)
        assertTrue(text.startsWith("NeoDM 1.0.0-beta.1"))
        val first = text.indexOf("first line")
        val second = text.indexOf("second line")
        assertTrue(first in 0 until second)
        assertTrue(text.contains("I/download: first line"))
        assertTrue(text.contains("E/download: second line"))
    }

    @Test
    fun `log line format is time level-tag message`() {
        val entry = LogEntry(1_764_554_400_000L, LogLevel.INFO, "download", "hello")
        val line = entry.format()
        assertTrue(line.matches(Regex("\\d{2}:\\d{2}:\\d{2}\\.\\d{3} I/download: hello")))
    }

    @Test
    fun `log file name has the neodm-logs date time shape`() {
        assertTrue(NeoLog.logFileName(1_764_554_400_000L).matches(Regex("neodm-logs-\\d{8}-\\d{6}\\.txt")))
    }

    @Test
    fun `clear empties the buffer and the files`() {
        NeoLog.i(LogTags.UI, "something")
        assertEquals(1, NeoLog.size())
        NeoLog.clear()
        assertEquals(0, NeoLog.size())
        assertTrue(NeoLog.entries().isEmpty())
        val current = File(tempDir, "neodm-log.txt")
        assertTrue(!current.exists() || current.length() == 0L)
    }

    @Test
    fun `sanitizeUrl drops query and fragment`() {
        assertEquals(
            "https://example.com/f.mp4",
            NeoLog.sanitizeUrl("https://example.com/f.mp4?token=secret123#part"),
        )
        assertEquals(
            "https://example.com/f.mp4",
            NeoLog.sanitizeUrl("https://example.com/f.mp4"),
        )
    }
}
