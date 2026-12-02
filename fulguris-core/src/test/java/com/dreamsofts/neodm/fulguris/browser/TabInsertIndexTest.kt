package com.dreamsofts.neodm.fulguris.browser

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 H (§12): the explicit-index insert clamp — an index
 * inside the list inserts there; anything else appends.
 */
@RunWith(RobolectricTestRunner::class)
class TabInsertIndexTest {

    @Test
    fun `in-range index inserts there`() {
        assertEquals(1, clampTabInsertIndex(1, 3))
        assertEquals(0, clampTabInsertIndex(0, 3))
        assertEquals(2, clampTabInsertIndex(2, 3))
    }

    @Test
    fun `negative index appends`() {
        assertEquals(3, clampTabInsertIndex(-1, 3))
    }

    @Test
    fun `index at size appends`() {
        assertEquals(3, clampTabInsertIndex(3, 3))
    }

    @Test
    fun `index beyond size appends`() {
        assertEquals(3, clampTabInsertIndex(9, 3))
    }

    @Test
    fun `empty list appends at zero`() {
        assertEquals(0, clampTabInsertIndex(0, 0))
        assertEquals(0, clampTabInsertIndex(-1, 0))
        assertEquals(0, clampTabInsertIndex(5, 0))
    }
}
