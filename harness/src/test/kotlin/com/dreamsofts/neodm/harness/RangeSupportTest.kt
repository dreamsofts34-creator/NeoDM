package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.RangeSupport.RangeDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Range-parser unit tests (T012): suffix ranges, open-ended ranges,
 * `If-Range` with strong vs weak vs stale ETag, out-of-range → 416.
 * Pure unit tests — no server involved.
 */
class RangeSupportTest {

    private val size = 10L * 1024 * 1024
    private val etagGen1 = RangeSupport.strongEtag(size, 1)
    private val lastModified = Instant.parse("2026-11-26T00:00:00Z")

    @Test
    fun `no Range header serves the full body`() {
        assertEquals(RangeDecision.Full, RangeSupport.parseRange(null, size))
    }

    @Test
    fun `closed range parses to 206 slice`() {
        assertEquals(
            RangeDecision.Serve(RangeSupport.ByteRange(0, 99)),
            RangeSupport.parseRange("bytes=0-99", size),
        )
    }

    @Test
    fun `open-ended range runs to the end of the file`() {
        assertEquals(
            RangeDecision.Serve(RangeSupport.ByteRange(100, size - 1)),
            RangeSupport.parseRange("bytes=100-", size),
        )
    }

    @Test
    fun `suffix range serves the last N bytes`() {
        assertEquals(
            RangeDecision.Serve(RangeSupport.ByteRange(size - 500, size - 1)),
            RangeSupport.parseRange("bytes=-500", size),
        )
    }

    @Test
    fun `suffix range larger than the file serves the whole file`() {
        assertEquals(
            RangeDecision.Serve(RangeSupport.ByteRange(0, size - 1)),
            RangeSupport.parseRange("bytes=-99999999", size),
        )
    }

    @Test
    fun `range starting at the file size is not satisfiable`() {
        assertEquals(
            RangeDecision.NotSatisfiable,
            RangeSupport.parseRange("bytes=$size-", size),
        )
    }

    @Test
    fun `range starting beyond the file is not satisfiable`() {
        assertEquals(
            RangeDecision.NotSatisfiable,
            RangeSupport.parseRange("bytes=99999999-", size),
        )
    }

    @Test
    fun `inverted range is not satisfiable`() {
        assertEquals(
            RangeDecision.NotSatisfiable,
            RangeSupport.parseRange("bytes=100-50", size),
        )
    }

    @Test
    fun `end beyond the file is clamped to the end`() {
        assertEquals(
            RangeDecision.Serve(RangeSupport.ByteRange(0, size - 1)),
            RangeSupport.parseRange("bytes=0-99999999", size),
        )
    }

    @Test
    fun `multiple ranges are ignored and serve the full body`() {
        assertEquals(RangeDecision.Full, RangeSupport.parseRange("bytes=0-99,200-299", size))
    }

    @Test
    fun `malformed range is ignored and serves the full body`() {
        assertEquals(RangeDecision.Full, RangeSupport.parseRange("bytes=abc", size))
        assertEquals(RangeDecision.Full, RangeSupport.parseRange("items=0-99", size))
    }

    @Test
    fun `If-Range with the matching strong ETag honors the range`() {
        assertTrue(RangeSupport.ifRangeAllows(etagGen1, etagGen1, lastModified))
    }

    @Test
    fun `If-Range with a stale strong ETag serves the full body`() {
        val stale = RangeSupport.strongEtag(size, 2)
        // Current generation is 1; a client holding generation 2 is stale.
        assertFalse(RangeSupport.ifRangeAllows(stale, etagGen1, lastModified))
    }

    @Test
    fun `If-Range with a weak ETag serves the full body`() {
        val weak = RangeSupport.weakEtag(size, 1)
        assertFalse(RangeSupport.ifRangeAllows(weak, etagGen1, lastModified))
    }

    @Test
    fun `If-Range with a weak ETag never honors the range even when the values match`() {
        assertFalse(
            RangeSupport.ifRangeAllows("W/$etagGen1", etagGen1, lastModified),
        )
    }

    @Test
    fun `If-Range with a date at or after Last-Modified honors the range`() {
        assertTrue(
            RangeSupport.ifRangeAllows(
                "Thu, 26 Nov 2026 00:00:00 GMT", etagGen1, lastModified,
            ),
        )
    }

    @Test
    fun `If-Range with a date before Last-Modified serves the full body`() {
        assertFalse(
            RangeSupport.ifRangeAllows(
                "Wed, 25 Nov 2026 00:00:00 GMT", etagGen1, lastModified,
            ),
        )
    }

    @Test
    fun `strong and weak ETags have the documented shapes`() {
        assertEquals("\"10485760-1\"", RangeSupport.strongEtag(size, 1))
        assertEquals("W/\"10485760-1\"", RangeSupport.weakEtag(size, 1))
    }
}
