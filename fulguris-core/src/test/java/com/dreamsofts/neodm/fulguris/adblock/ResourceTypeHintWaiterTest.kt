package com.dreamsofts.neodm.fulguris.adblock

import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Delta tests for the step 11 hint waiter (spec 025 Batch C, §7 —
 * Batch B's follow-up): the engine hint is used only once a
 * generation has completed (generation ≥ 0); before that, the
 * extension hint. The waiter never blocks — it checks the generation
 * and falls back.
 */
class ResourceTypeHintWaiterTest {

    @Test
    fun `no completed generation means the extension hint`() {
        val waiter = ResourceTypeHintWaiter({ -1 }) { ResourceTypeHint.SCRIPT }
        assertEquals(ResourceTypeHint.SCRIPT, waiter.awaitHint("https://cdn.example.com/app.js", 0))
        assertEquals(ResourceTypeHint.IMAGE, waiter.awaitHint("https://cdn.example.com/photo.png", 0))
        assertEquals(ResourceTypeHint.STYLESHEET, waiter.awaitHint("https://cdn.example.com/site.css", 0))
    }

    @Test
    fun `a completed generation uses the engine hint`() {
        val waiter = ResourceTypeHintWaiter({ 2 }) { url ->
            if (url.endsWith(".js")) ResourceTypeHint.SCRIPT else null
        }
        assertEquals(ResourceTypeHint.SCRIPT, waiter.awaitHint("https://cdn.example.com/app.js", 2))
        assertEquals(ResourceTypeHint.SCRIPT, waiter.awaitHint("https://cdn.example.com/app.js", 1))
        // The engine has no hint for the image — the extension hint wins.
        assertEquals(ResourceTypeHint.IMAGE, waiter.awaitHint("https://cdn.example.com/photo.png", 2))
    }

    @Test
    fun `a requested generation newer than the completed one falls back`() {
        val waiter = ResourceTypeHintWaiter({ 1 }) { ResourceTypeHint.SCRIPT }
        assertEquals(ResourceTypeHint.SCRIPT, waiter.awaitHint("https://cdn.example.com/app.js", 5))
        assertEquals(ResourceTypeHint.SCRIPT, waiter.awaitHint("https://cdn.example.com/app.js", 1))
    }

    @Test
    fun `hintFor uses the current completed generation`() {
        val generation = java.util.concurrent.atomic.AtomicLong(-1)
        val waiter = ResourceTypeHintWaiter({ generation.get() }) { ResourceTypeHint.SCRIPT }
        assertEquals(ResourceTypeHint.IMAGE, waiter.hintFor("https://cdn.example.com/photo.png"))
        generation.set(0)
        assertEquals(ResourceTypeHint.SCRIPT, waiter.hintFor("https://cdn.example.com/photo.png"))
    }
}
