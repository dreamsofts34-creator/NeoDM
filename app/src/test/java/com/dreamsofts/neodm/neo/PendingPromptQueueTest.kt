package com.dreamsofts.neodm.neo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 H (§15) + 2026-12-03 gap audit C1/C2: the pending-prompt
 * queue — FIFO, one dialog at a time. A second request arriving
 * while one is showing waits its turn instead of clobbering the
 * first (the old single slots dropped the first request's callback
 * / transport entirely).
 */
class PendingPromptQueueTest {

    @Test
    fun `first enqueue becomes the head`() {
        val queue = PendingPromptQueue<String>()
        assertTrue(queue.enqueue("first"))
        assertEquals("first", queue.head())
        assertEquals(1, queue.size)
        assertFalse(queue.isEmpty)
    }

    @Test
    fun `second enqueue waits behind the head`() {
        val queue = PendingPromptQueue<String>()
        assertTrue(queue.enqueue("first"))
        assertFalse(queue.enqueue("second"))
        assertEquals("first", queue.head())
        assertEquals(2, queue.size)
    }

    @Test
    fun `completing the head shows the next request in order`() {
        val queue = PendingPromptQueue<String>()
        queue.enqueue("first")
        queue.enqueue("second")
        queue.enqueue("third")
        assertEquals("first", queue.completeHead())
        assertEquals("second", queue.head())
        assertEquals("second", queue.completeHead())
        assertEquals("third", queue.head())
        assertEquals("third", queue.completeHead())
        assertNull(queue.head())
        assertNull(queue.completeHead())
        assertTrue(queue.isEmpty)
    }

    @Test
    fun `queue works for dialog entries, not just strings`() {
        val queue = PendingPromptQueue<PendingJsDialog>()
        var firstAnswer: String? = "unanswered"
        var secondAnswer: String? = "unanswered"
        queue.enqueue(PendingJsDialog("alert", "https://a.example/", "First", "") { firstAnswer = it })
        queue.enqueue(PendingJsDialog("alert", "https://b.example/", "Second", "") { secondAnswer = it })
        queue.completeHead()?.onResult?.invoke("")
        assertEquals("", firstAnswer)
        assertEquals("unanswered", secondAnswer)
        assertEquals("Second", queue.head()?.message)
    }
}
