package com.dreamsofts.neodm.neo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Navigation-gesture override detector tests (spec 025 UX-11).
 * Pure — no Android: the detector takes pixel coordinates + a
 * density, so the tests drive it with a density of 2 (1 dp = 2 px).
 */
class GestureOverrideDetectorTest {

    private val density = 2f
    private val widthPx = 1080f

    private fun config(
        leftEnabled: Boolean = true,
        leftHeightDp: Int = 200,
        rightEnabled: Boolean = true,
        rightHeightDp: Int = 200,
    ) = GestureOverrideConfig(leftEnabled, leftHeightDp, rightEnabled, rightHeightDp)

    private fun swipe(detector: GestureOverrideDetector, xPx: Float, yStartPx: Float, yEndPx: Float): GestureAction {
        detector.onDown(xPx, yStartPx, widthPx)
        detector.onMove(xPx, yEndPx)
        return detector.onUp(xPx, yEndPx)
    }

    @Test
    fun `left edge swipe down goes back, right edge goes forward`() {
        val detector = GestureOverrideDetector(config(), density)
        // Left edge (x = 10 px = 5 dp), starting at the top, 100 dp down.
        assertEquals(GestureAction.BACK, swipe(detector, 10f, 0f, 200f))
        // Right edge (x = width - 10 px), same swipe.
        assertEquals(GestureAction.FORWARD, swipe(detector, widthPx - 10f, 0f, 200f))
    }

    @Test
    fun `a swipe starting below the edge height is ignored`() {
        val detector = GestureOverrideDetector(config(leftHeightDp = 200, rightHeightDp = 200), density)
        // 200 dp = 400 px; starting at 500 px is below the strip.
        assertFalse(detector.onDown(10f, 500f, widthPx))
        assertEquals(GestureAction.NONE, detector.onUp(10f, 700f))
    }

    @Test
    fun `a disabled edge and a zero height never track`() {
        val off = GestureOverrideDetector(config(leftEnabled = false), density)
        assertFalse(off.onDown(10f, 0f, widthPx))
        val zeroHeight = GestureOverrideDetector(config(leftHeightDp = 0), density)
        assertFalse(zeroHeight.onDown(10f, 0f, widthPx))
    }

    @Test
    fun `a short swipe, a sideways swipe and an upward swipe are none`() {
        val detector = GestureOverrideDetector(config(), density)
        // 20 dp down — under the 48 dp minimum.
        assertEquals(GestureAction.NONE, swipe(detector, 10f, 0f, 40f))
        // 100 dp down but 50 dp sideways — over the 24 dp drift limit.
        detector.onDown(10f, 0f, widthPx)
        detector.onMove(110f, 200f)
        assertEquals(GestureAction.NONE, detector.onUp(110f, 200f))
        // Upward (negative travel).
        assertEquals(GestureAction.NONE, swipe(detector, 10f, 200f, 0f))
    }

    @Test
    fun `a touch starting mid-screen is not tracked`() {
        val detector = GestureOverrideDetector(config(), density)
        assertFalse(detector.onDown(widthPx / 2f, 0f, widthPx))
        assertEquals(GestureAction.NONE, detector.onUp(widthPx / 2f, 200f))
    }

    @Test
    fun `a cancelled gesture forgets the swipe`() {
        val detector = GestureOverrideDetector(config(), density)
        assertTrue(detector.onDown(10f, 0f, widthPx))
        detector.onCancel()
        assertEquals(GestureAction.NONE, detector.onUp(10f, 200f))
    }

    @Test
    fun `a swipe that turns back up before release is abandoned`() {
        val detector = GestureOverrideDetector(config(), density)
        detector.onDown(10f, 0f, widthPx)
        detector.onMove(10f, 200f)
        assertEquals(GestureAction.NONE, detector.onUp(10f, 0f))
    }
}
