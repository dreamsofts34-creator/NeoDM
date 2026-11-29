package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Motion switch (Phase 3.13, FR-3.13-06, contracts §13.4, T090).
 *
 * Decorative motion runs only when the system animator is on AND
 * Lite mode is off. The animator scale comes from
 * `Settings.Global.ANIMATOR_DURATION_SCALE` (0 = animator off,
 * e.g. "Remove animations" in developer options or the system's
 * animation scale); Lite mode is the `lite_mode` setting. A caller
 * that wants no motion passes `animationsEnabled(...) == false` and
 * skips its animated transitions.
 */
object MotionSettings {
    fun animationsEnabled(animatorScale: Float, liteMode: Boolean): Boolean =
        animatorScale > 0f && !liteMode
}

/**
 * Adaptive list+detail layout (Phase 3.13, FR-3.13-05, contracts §13.4, T090).
 *
 * - Expanded width (≥840dp): list + detail side by side, equal halves.
 * - Anything narrower: the phone layout, unchanged — list only.
 *
 * The width class comes from `WindowSizeClass.calculateFromSize` (the
 * caller owns the Activity/size measurement); this layout only decides
 * on the class, so it stays unit-testable on the JVM.
 */
@Composable
fun DownloadsAdaptiveLayout(
    widthSizeClass: WindowWidthSizeClass,
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (widthSizeClass == WindowWidthSizeClass.Expanded) {
        Row(modifier = modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f)) { list() }
            Box(modifier = Modifier.weight(1f)) { detail() }
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) { list() }
    }
}
