package com.dreamsofts.neodm.neo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gesture-height field tests (spec 025 UX-11) — pure. */
class GestureHeightInputTest {

    @Test
    fun `valid heights are 0 to 999 dp`() {
        assertTrue(isValidGestureHeightInput("0"))
        assertTrue(isValidGestureHeightInput("200"))
        assertTrue(isValidGestureHeightInput("999"))
        assertFalse(isValidGestureHeightInput("1000"))
        assertFalse(isValidGestureHeightInput("-1"))
        assertFalse(isValidGestureHeightInput("abc"))
        assertFalse(isValidGestureHeightInput(""))
    }

    @Test
    fun `parse returns the height or null`() {
        assertEquals(0, parseGestureHeightDp("0"))
        assertEquals(200, parseGestureHeightDp("200"))
        assertEquals(999, parseGestureHeightDp("999"))
        assertNull(parseGestureHeightDp("1000"))
        assertNull(parseGestureHeightDp("-1"))
        assertNull(parseGestureHeightDp("abc"))
        assertNull(parseGestureHeightDp(""))
    }
}
