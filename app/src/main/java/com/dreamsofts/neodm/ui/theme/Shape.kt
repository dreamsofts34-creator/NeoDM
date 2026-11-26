package com.dreamsofts.neodm.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Shape tokens from design-tokens.md.
 * Cards / panels 28dp (hero panel 26dp); search pill 31dp; action pills
 * 28dp; buttons 16dp; ext badge 13dp; icon buttons / switches 14dp;
 * bottom sheet 28dp top corners; tab switcher cards 22dp; settings
 * groups 22dp.
 */
val NeoDMShapes = Shapes(
    extraSmall = RoundedCornerShape(13.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Dark hero panel (speed / NeoNet): 26dp. */
val HeroPanelShape = RoundedCornerShape(26.dp)

/** Browser search pill: 31dp. */
val SearchPillShape = RoundedCornerShape(31.dp)

/** Action pills (Page grabber / Incognito): 28dp. */
val ActionPillShape = RoundedCornerShape(28.dp)

/** Bottom sheet: 28dp top corners only. */
val BottomSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
