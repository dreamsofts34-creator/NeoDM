package com.dreamsofts.neodm.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Phase 2.4 (T005): `HostWaitRegistry` unit tests — record/max/gate.
 * Pure Kotlin, no server.
 */
class HostWaitRegistryTest {

    @Test
    fun `record then waitUntil returns the not-before instant`() {
        var clock = 1_700_000_000_000L
        val registry = HostWaitRegistry(nowMs = { clock })
        assertNull(registry.waitUntil("example.com"))
        registry.record("Example.COM", 5_000)
        assertEquals(1_700_000_005_000L, registry.waitUntil("example.com"))
        assertEquals(1_700_000_005_000L, registry.waitUntil("EXAMPLE.com"))
        assertEquals(5_000L, registry.waitMs("example.com"))
        clock += 5_000
        assertEquals(0L, registry.waitMs("example.com"))
    }

    @Test
    fun `record keeps the max - a shorter wait never shrinks an earlier one`() {
        var clock = 1_700_000_000_000L
        val registry = HostWaitRegistry(nowMs = { clock })
        registry.record("example.com", 10_000)
        registry.record("example.com", 5_000)
        assertEquals(1_700_000_010_000L, registry.waitUntil("example.com"))
        registry.record("example.com", 20_000)
        assertEquals(1_700_000_020_000L, registry.waitUntil("example.com"))
    }

    @Test
    fun `hosts are independent and keyed lower-cased`() {
        val registry = HostWaitRegistry(nowMs = { 1_700_000_000_000L })
        registry.record("a.example.com", 5_000)
        registry.record("b.example.com", 9_000)
        assertEquals(5_000L, registry.waitMs("A.EXAMPLE.COM"))
        assertEquals(9_000L, registry.waitMs("b.example.com"))
        assertNull(registry.waitMs("c.example.com"))
    }

    @Test
    fun `non-positive waits record nothing`() {
        val registry = HostWaitRegistry(nowMs = { 1_700_000_000_000L })
        registry.record("example.com", 0)
        registry.record("example.com", -5_000)
        assertNull(registry.waitUntil("example.com"))
    }

    @Test
    fun `hostOf lower-cases the URL host and rejects malformed URLs`() {
        assertEquals("example.com", HostWaitRegistry.hostOf("https://Example.COM:8443/x/file.bin"))
        assertEquals("127.0.0.1", HostWaitRegistry.hostOf("http://127.0.0.1:18080/range-ok/file.bin"))
        assertNull(HostWaitRegistry.hostOf("not a url"))
    }
}
