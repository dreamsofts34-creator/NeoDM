package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.BandwidthProfiles
import com.dreamsofts.neodm.network.DohResolver
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Calendar
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3.14 power-profile tests (spec 009 T104).
 *
 * T104 — the night profile lifts the cap at midnight and restores it
 * at 06:00; DoH resolves through the chosen endpoint (a local test
 * server speaking the DNS JSON API — no real network); a backup
 * restore returns QUEUED rows and the export contains no secret
 * (grep-proof: no credential, token, or cookie value survives).
 * Written now; executed in the combined Phase 3+4 gate
 * (compile-check only in this chunk).
 */
class PowerProfilesTest {

    private fun msAt(hour: Int, minute: Int = 0): Long =
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `night profile lifts the cap at midnight and restores it at 06-00`() {
        val dayCap = 1_048_576L
        val nightCap = 10_485_760L
        // 00:00 is inside the default 00:00–06:00 window.
        assertEquals(
            nightCap,
            BandwidthProfiles.effectiveCapAt(msAt(0), true, dayCap, nightCap, 0, 6),
        )
        assertEquals(
            nightCap,
            BandwidthProfiles.effectiveCapAt(msAt(5, 59), true, dayCap, nightCap, 0, 6),
        )
        // 06:00 is the window end (exclusive) — the day cap returns.
        assertEquals(
            dayCap,
            BandwidthProfiles.effectiveCapAt(msAt(6), true, dayCap, nightCap, 0, 6),
        )
        assertEquals(
            dayCap,
            BandwidthProfiles.effectiveCapAt(msAt(12), true, dayCap, nightCap, 0, 6),
        )
        // Profiles off: the day cap all day, even at midnight.
        assertEquals(
            dayCap,
            BandwidthProfiles.effectiveCapAt(msAt(2), false, dayCap, nightCap, 0, 6),
        )
        // A window that wraps midnight (22:00–06:00).
        assertEquals(
            nightCap,
            BandwidthProfiles.effectiveCapAt(msAt(23), true, dayCap, nightCap, 22, 6),
        )
        assertEquals(
            dayCap,
            BandwidthProfiles.effectiveCapAt(msAt(12), true, dayCap, nightCap, 22, 6),
        )
    }

    @Test
    fun `doh resolves through the chosen endpoint`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dns-query") { exchange ->
            val query = exchange.requestURI.query ?: ""
            assertTrue("the resolver must ask for an A record", query.contains("type=A"))
            val body = """{"Status":0,"Answer":[{"name":"example.com.","type":1,"TTL":300,"data":"93.184.216.34"}]}"""
                .toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/dns-query"
            val resolver = DohResolver(
                httpClient = OkHttpClient(),
                settingsSource = DohResolver.DohSettingsSource {
                    DohResolver.DohSettings(enabled = true, endpoint = endpoint)
                },
            )
            val addresses = resolver.lookup("example.com")
            assertEquals(listOf("93.184.216.34"), addresses.map { it.hostAddress })
            // Disabled: the system resolver answers (localhost resolves
            // without the endpoint ever being called).
            val off = DohResolver(
                httpClient = OkHttpClient(),
                settingsSource = DohResolver.DohSettingsSource {
                    DohResolver.DohSettings(enabled = false, endpoint = endpoint)
                },
            )
            assertTrue(off.lookup("localhost").isNotEmpty())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `backup restore returns queued rows and the export holds no secret`() {
        val queued = DownloadEntity(
            url = "https://example.com/a.bin",
            fileName = "a.bin",
            partPath = "",
            status = DownloadStatus.QUEUED,
            totalBytes = 1_048_576,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val done = DownloadEntity(
            url = "https://example.com/b.bin",
            fileName = "b.bin",
            partPath = "",
            status = DownloadStatus.COMPLETED,
            totalBytes = 2_097_152,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        val settings = mapOf(
            "theme_mode" to "dark",
            "proxy_credential_ref" to "proxy-alias-123",
            "ftp_password_hint" to "hunter2",
            "cookie_value" to "session=abc",
            "doh_endpoint" to "https://cloudflare-dns.com/dns-query",
        )
        val exported = BackupRestore.export(listOf(queued, done), settings, nowMs = 1_000L)
        assertFalse("no credential alias may leak", exported.contains("proxy-alias-123"))
        assertFalse("no password may leak", exported.contains("hunter2"))
        assertFalse("no cookie value may leak", exported.contains("session=abc"))
        assertTrue("the theme setting is safe to keep", exported.contains("dark"))
        assertTrue("the DoH endpoint is safe to keep", exported.contains("cloudflare-dns.com"))

        val restored = BackupRestore.restore(exported)
        assertEquals(1, restored.rows.size)
        assertEquals(DownloadStatus.QUEUED, restored.rows[0].status)
        assertEquals("https://example.com/a.bin", restored.rows[0].url)
        assertEquals(0, restored.rows[0].downloadedBytes)
        assertEquals("", restored.rows[0].partPath)
        assertEquals(1, restored.skipped.size)
        assertEquals("https://example.com/b.bin", restored.skipped[0].url)
        assertTrue(restored.skipped[0].reason.contains("Already downloaded"))

        // A duplicate of an existing queue row is skipped with a reason.
        val duplicate = BackupRestore.restore(exported, existingUrls = setOf("https://example.com/a.bin"))
        assertTrue(duplicate.rows.isEmpty())
        assertEquals(2, duplicate.skipped.size)
        assertTrue(duplicate.skipped.any { it.reason.contains("Already in the queue") })
    }
}
