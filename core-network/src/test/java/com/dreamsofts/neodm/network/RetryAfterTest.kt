package com.dreamsofts.neodm.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Phase 2.4 (T010): `RetryAfter.parse` is unjittered and capped at 300 s.
 * Decimal-seconds and HTTP-date forms, over-long values capped, unparseable
 * headers return null and never crash.
 */
class RetryAfterTest {

    private val now = 1_735_689_600_000L // Wed, 01 Jan 2025 00:00:00 GMT

    @Test
    fun `decimal seconds are returned exactly and unjittered`() {
        assertEquals(5_000L, RetryAfter.parse("5", now))
        assertEquals(0L, RetryAfter.parse("0", now))
        assertEquals(10_000L, RetryAfter.parse(" 10 ", now))
    }

    @Test
    fun `over-long values are capped at 300 seconds`() {
        assertEquals(300_000L, RetryAfter.parse("600", now))
        assertEquals(300_000L, RetryAfter.parse("3600", now))
        assertEquals(300_000L, RetryAfter.parse("999999", now))
    }

    @Test
    fun `http-date form is the distance to the date capped at 300 seconds`() {
        assertEquals(10_000L, RetryAfter.parse("Wed, 01 Jan 2025 00:00:10 GMT", now))
        assertEquals(300_000L, RetryAfter.parse("Wed, 01 Jan 2025 01:00:00 GMT", now))
        // A date in the past waits 0, never negative.
        assertEquals(0L, RetryAfter.parse("Tue, 31 Dec 2024 23:59:50 GMT", now))
    }

    @Test
    fun `unparseable headers return null and never crash`() {
        assertNull(RetryAfter.parse(null, now))
        assertNull(RetryAfter.parse("", now))
        assertNull(RetryAfter.parse("   ", now))
        assertNull(RetryAfter.parse("soon", now))
        assertNull(RetryAfter.parse("5x", now))
        assertNull(RetryAfter.parse("-5", now))
        assertNull(RetryAfter.parse("not a date", now))
    }

    @Test
    fun `the cap constant is 300 seconds`() {
        assertEquals(300_000L, RetryAfter.CAP_MS)
    }
}
