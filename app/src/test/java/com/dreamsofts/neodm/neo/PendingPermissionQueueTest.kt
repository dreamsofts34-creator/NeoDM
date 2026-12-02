package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.SitePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 H (P-3, spec 022 deferred): the pending-request queue is
 * FIFO — one dialog at a time, each request answered exactly once,
 * and a teardown denies everything still queued (never left
 * hanging).
 */
class PendingPermissionQueueTest {

    private fun webRtc(origin: String, answered: MutableList<Boolean>) =
        PendingPermissionRequest.WebRtc(origin, listOf(SitePermission.CAMERA)) { answered += it }

    private fun geolocation(origin: String, answered: MutableList<Pair<Boolean, Boolean>>) =
        PendingPermissionRequest.Geolocation(origin) { granted, remember -> answered += granted to remember }

    @Test
    fun `first enqueue becomes the head, second waits`() {
        val queue = PendingPermissionQueue()
        assertTrue(queue.enqueue(webRtc("https://a.example/", mutableListOf())))
        assertFalse(queue.enqueue(webRtc("https://b.example/", mutableListOf())))
        assertEquals(2, queue.size)
        assertEquals("https://a.example/", queue.head()?.origin)
    }

    @Test
    fun `completing the head shows the next request`() {
        val queue = PendingPermissionQueue()
        queue.enqueue(webRtc("https://a.example/", mutableListOf()))
        queue.enqueue(geolocation("https://b.example/", mutableListOf()))
        val completed = queue.completeHead()
        assertEquals("https://a.example/", completed?.origin)
        assertEquals("https://b.example/", queue.head()?.origin)
        assertEquals(1, queue.size)
    }

    @Test
    fun `completeHead on an empty queue returns null`() {
        assertNull(PendingPermissionQueue().completeHead())
        assertNull(PendingPermissionQueue().head())
        assertTrue(PendingPermissionQueue().isEmpty)
    }

    @Test
    fun `mixed kinds queue in arrival order`() {
        val queue = PendingPermissionQueue()
        queue.enqueue(geolocation("https://geo.example/", mutableListOf()))
        queue.enqueue(webRtc("https://cam.example/", mutableListOf()))
        queue.enqueue(geolocation("https://geo2.example/", mutableListOf()))
        assertEquals("https://geo.example/", queue.completeHead()?.origin)
        assertEquals("https://cam.example/", queue.completeHead()?.origin)
        assertEquals("https://geo2.example/", queue.completeHead()?.origin)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun `denyAll fires every callback with its deny value`() {
        val queue = PendingPermissionQueue()
        val webRtcAnswered = mutableListOf<Boolean>()
        val geoAnswered = mutableListOf<Pair<Boolean, Boolean>>()
        queue.enqueue(webRtc("https://a.example/", webRtcAnswered))
        queue.enqueue(geolocation("https://b.example/", geoAnswered))
        queue.denyAll()
        assertEquals(listOf(false), webRtcAnswered)
        assertEquals(listOf(false to false), geoAnswered)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun `denyAll on an empty queue is a no-op`() {
        PendingPermissionQueue().denyAll()
    }
}
