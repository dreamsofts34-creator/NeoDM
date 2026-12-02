package com.dreamsofts.neodm.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 025 G2 (§26): per-part percents (1DM's `DownloadInfo.percents`).
 * Pure JVM tests — no Android, no engine.
 */
class PartPercentsTest {

    private fun part(
        index: Int,
        start: Long,
        end: Long?,
        downloaded: Long,
        done: Boolean = false,
    ) = PartPercents.PartInput(index, start, end, downloaded, done)

    @Test
    fun `two equal parts split the percent`() {
        val out = PartPercents.compute(
            listOf(
                part(0, 0, 99, 50),
                part(1, 100, 199, 100),
            ),
            totalBytes = 200,
        )
        assertEquals(0.5f, out[0]!!, 0.001f)
        assertEquals(1f, out[1]!!, 0.001f)
    }

    @Test
    fun `open-ended last part uses the total`() {
        val out = PartPercents.compute(
            listOf(
                part(0, 0, 99, 100, done = true),
                part(1, 100, null, 25),
            ),
            totalBytes = 200,
        )
        assertEquals(1f, out[0]!!, 0.001f)
        assertEquals(0.25f, out[1]!!, 0.001f)
    }

    @Test
    fun `unknown total omits the open-ended part, never fabricates`() {
        val out = PartPercents.compute(
            listOf(
                part(0, 0, 99, 100, done = true),
                part(1, 100, null, 25),
            ),
            totalBytes = null,
        )
        assertEquals(mapOf(0 to 1f), out)
    }

    @Test
    fun `done part reads 1 even with an unknown length`() {
        val out = PartPercents.compute(
            listOf(part(0, 0, null, 0, done = true)),
            totalBytes = null,
        )
        assertEquals(1f, out[0]!!, 0.001f)
    }

    @Test
    fun `percent clamps to 0-1 when bytes overshoot the length`() {
        val out = PartPercents.compute(
            listOf(part(0, 0, 99, 150)),
            totalBytes = 100,
        )
        assertEquals(1f, out[0]!!, 0.001f)
    }

    @Test
    fun `zero-length part is omitted`() {
        val out = PartPercents.compute(
            listOf(part(0, 100, 99, 0)),
            totalBytes = 200,
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `keys come back in segment order`() {
        val out = PartPercents.compute(
            listOf(
                part(2, 200, 299, 0),
                part(0, 0, 99, 0),
                part(1, 100, 199, 0),
            ),
            totalBytes = 300,
        )
        assertEquals(listOf(0, 1, 2), out.keys.toList())
    }

    @Test
    fun `empty input is empty`() {
        assertTrue(PartPercents.compute(emptyList(), totalBytes = 100).isEmpty())
    }
}
