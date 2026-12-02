package com.dreamsofts.neodm.neo

/**
 * The navigation-gesture override detector (spec 025 UX-11) — pure,
 * JVM-testable: a per-edge top-to-bottom swipe state machine.
 *
 * 1DM's dialog, restated: each edge has a "from top to bottom"
 * switch (on/off) and a "height (dp)" number field (hint 200). The
 * reading: the override zone is a top-anchored strip of [heightDp]
 * on that edge; a swipe that starts inside the strip and travels
 * down goes back (left edge) / forward (right edge). A 0 height
 * disables that edge.
 *
 * The detector is fed MotionEvent-shaped calls ([onDown] / [onMove]
 * / [onUp]) and returns the action for a completed gesture. It never
 * consumes the touch — the host's listener always returns false, so
 * scrolling and taps are unaffected.
 */

/** Which edge a swipe started from. */
enum class GestureEdge { LEFT, RIGHT }

/** The detector's verdict for a gesture. */
enum class GestureAction { BACK, FORWARD, NONE }

/** The override settings, per edge (the Settings → Advanced rows). */
data class GestureOverrideConfig(
    val leftEnabled: Boolean,
    val leftHeightDp: Int,
    val rightEnabled: Boolean,
    val rightHeightDp: Int,
)

class GestureOverrideDetector(
    private val config: GestureOverrideConfig,
    density: Float = 1f,
) {
    companion object {
        /** The edge strip's width (the system back-gesture zone). */
        const val EDGE_WIDTH_DP: Float = 24f

        /** The downward travel that counts as a swipe. */
        const val MIN_TRAVEL_DP: Float = 48f

        /** The horizontal drift that still counts as a straight swipe. */
        const val MAX_DRIFT_DP: Float = 24f
    }

    private val scale: Float = if (density > 0f) density else 1f
    private var trackingEdge: GestureEdge? = null
    private var startX = 0f
    private var startY = 0f

    /**
     * A touch started: true when the touch is inside an enabled
     * edge's zone (tracking starts). The zone is the edge strip
     * (24 dp wide) down to the edge's height from the top.
     */
    fun onDown(xPx: Float, yPx: Float, widthPx: Float): Boolean {
        val edgeWidthPx = EDGE_WIDTH_DP * scale
        val edge = when {
            xPx <= edgeWidthPx && config.leftEnabled && config.leftHeightDp > 0 &&
                yPx <= config.leftHeightDp * scale -> GestureEdge.LEFT
            xPx >= widthPx - edgeWidthPx && config.rightEnabled && config.rightHeightDp > 0 &&
                yPx <= config.rightHeightDp * scale -> GestureEdge.RIGHT
            else -> null
        }
        trackingEdge = edge
        startX = xPx
        startY = yPx
        return edge != null
    }

    /**
     * A touch moved: the verdict so far (NONE until the swipe has
     * travelled far enough down in a straight line). The host only
     * acts on [onUp]'s verdict — a swipe that turns back up before
     * release is abandoned, not fired mid-drag.
     */
    fun onMove(xPx: Float, yPx: Float): GestureAction {
        val edge = trackingEdge ?: return GestureAction.NONE
        val travelDp = (yPx - startY) / scale
        val driftDp = kotlin.math.abs(xPx - startX) / scale
        if (travelDp < MIN_TRAVEL_DP || driftDp > MAX_DRIFT_DP) return GestureAction.NONE
        return when (edge) {
            GestureEdge.LEFT -> GestureAction.BACK
            GestureEdge.RIGHT -> GestureAction.FORWARD
        }
    }

    /** A touch ended: the gesture's action (NONE when it never qualified), then resets. */
    fun onUp(xPx: Float, yPx: Float): GestureAction {
        val action = onMove(xPx, yPx)
        trackingEdge = null
        return action
    }

    /** A touch was cancelled: forget the gesture. */
    fun onCancel() {
        trackingEdge = null
    }
}
