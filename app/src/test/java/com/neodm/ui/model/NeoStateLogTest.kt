package com.neodm.ui.model

import com.dreamsofts.neodm.logging.LogLevel
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Spec 017 (§2/§4): the download-event and network-change lines
 * [NeoState] writes into the debug log. Plain JUnit — NeoState is a
 * plain class and the logger runs memory-only here.
 */
class NeoStateLogTest {

    @Before
    fun setUp() {
        NeoLog.initForTest(null)
    }

    @After
    fun tearDown() {
        NeoLog.initForTest(null)
    }

    private fun row(id: Long, name: String, status: DlStatus, progress: Float = 0f) =
        Download(id, name, "MP4", 100f, progress, status)

    private fun messages(tag: String = LogTags.DOWNLOAD): List<String> =
        NeoLog.entries().filter { it.tag == tag }.map { it.message }

    @Test
    fun `first load seeds silently and logs the count`() {
        val state = NeoState()
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Waiting)))
        assertEquals(listOf("Downloads loaded: 1"), messages())
        assertTrue(messages().none { it.startsWith("Added:") })
    }

    @Test
    fun `transitions log started progress and completed`() {
        val state = NeoState()
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Waiting)))
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Running, 0f)))
        assertTrue(messages().contains("Started: a.mp4"))
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Running, 50f)))
        assertTrue(messages().contains("a.mp4: 50%"))
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Done, 100f)))
        assertTrue(messages().contains("Completed: a.mp4"))
    }

    @Test
    fun `a new row after seeding logs Added`() {
        val state = NeoState()
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Waiting)))
        state.updateDownloads(
            listOf(row(1, "a.mp4", DlStatus.Waiting), row(2, "b.mp4", DlStatus.Waiting)),
        )
        assertTrue(messages().contains("Added: b.mp4 (MP4)"))
    }

    @Test
    fun `running to paused logs a warn Stopped line`() {
        val state = NeoState()
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Running, 10f)))
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Paused, 10f)))
        val stopped = NeoLog.entries().firstOrNull { it.message.startsWith("Stopped:") }
        assertTrue(stopped != null)
        assertEquals(LogLevel.WARN, stopped!!.level)
        assertEquals("Stopped: a.mp4 (was Running, now Paused)", stopped.message)
    }

    @Test
    fun `network change logs once and dedupes unchanged state`() {
        val state = NeoState()
        state.updateDualEffective()
        state.updateDualEffective()
        val network = messages(LogTags.NETWORK)
        assertEquals(1, network.size)
        assertEquals("Network: wifi=false cellular=false active=NONE roaming=false", network[0])
        state.wifiAvailable = true
        state.activeIsWifi = true
        state.updateDualEffective()
        assertEquals(2, messages(LogTags.NETWORK).size)
    }

    @Test
    fun `a removed row is pruned and re-added rows log Added again`() {
        val state = NeoState()
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Waiting), row(2, "b.mp4", DlStatus.Waiting)))
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Waiting)))
        state.updateDownloads(listOf(row(1, "a.mp4", DlStatus.Waiting), row(2, "b.mp4", DlStatus.Waiting)))
        assertEquals(1, messages().count { it == "Added: b.mp4 (MP4)" })
    }
}
