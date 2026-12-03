package com.dreamsofts.neodm.network

import okhttp3.ConnectionPool
import okhttp3.Protocol
import java.util.Optional
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkModuleTest {
    @Test
    fun moduleNameIsCoreNetwork() {
        assertEquals("core-network", NetworkModule.MODULE_NAME)
    }

    @Test
    fun moduleLivesInItsOwnPackage() {
        assertEquals("com.dreamsofts.neodm.network", NetworkModule::class.java.packageName)
    }

    /**
     * T009 (FR-007/FR-008, research Decision 10): the sized download
     * client is HTTP/1.1-only with a dispatcher sized to the worker pool
     * (512 total / 128 per host) and a connection pool sized to the
     * worker pool (128 idle, 5 min keep-alive).
     */
    @Test
    fun `download client is HTTP-1-1 only with dispatcher and pool sized to the worker pool`() {
        // Lane 4A compile unblock (2026-11-28 ~02:15 PKT): Phase 3's DoH
        // wiring changed `provideDownloadClient` to take a required
        // `Optional<Dns>` (Hilt optional binding); this Phase 1 test
        // still called it with no argument. Passing `Optional.empty()`
        // (no DoH override = system resolver) restores the test's
        // original intent — no behaviour change. Phase 3 lane: please
        // review.
        val client = NetworkModule.provideDownloadClient(Optional.empty())
        assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
        assertEquals(512, client.dispatcher.maxRequests)
        assertEquals(128, client.dispatcher.maxRequestsPerHost)
        assertEquals(128, maxIdleConnections(client.connectionPool))
    }

    /**
     * CI-fix-30 (F09): the probe client is HTTP/1.1-only, aligned
     * with the download client's proven-working config — the probe
     * used the default protocols (incl. HTTP/2) and threw IOException
     * / NETWORK_ERROR against hosts the download client reaches.
     */
    @Test
    fun `probe client is HTTP-1-1 only like the download client`() {
        val client = NetworkModule.provideProbeClient(Optional.empty())
        assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
    }

    /**
     * OkHttp 5.4.0 exposes no public getter for the pool's max idle
     * connections (verified against the 5.4.0 jar: `ConnectionPool`
     * exposes only `idleConnectionCount`/`connectionCount`/`evictAll`;
     * the number lives in the private `maxIdleConnections` field of the
     * private `delegate` `RealConnectionPool`), so the number is pinned
     * reflectively. Test-only; production code never touches internals.
     */
    private fun maxIdleConnections(pool: ConnectionPool): Int {
        val delegateField = ConnectionPool::class.java
            .getDeclaredField("delegate").apply { isAccessible = true }
        val delegate = delegateField.get(pool)
        val maxIdleField = delegate.javaClass
            .getDeclaredField("maxIdleConnections").apply { isAccessible = true }
        return maxIdleField.getInt(delegate)
    }
}
