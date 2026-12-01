package com.dreamsofts.neodm.fulguris.utils

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.ColorInt

/**
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.utils; only the colour helpers the
 * favicon model uses are carried over.
 */

/**
 * Scale given bitmap to one pixel to get a rough average color.
 */
@ColorInt
fun getFilteredColor(bitmap: Bitmap?): Int {
    val newBitmap = Bitmap.createScaledBitmap(bitmap!!, 1, 1, false)
    val color = newBitmap.getPixel(0, 0)
    newBitmap.recycle()
    return color
}

/**
 * Format a colour as an HTML hex string.
 */
fun htmlColor(@ColorInt aColor: Int): String {
    // Not sure why that ain't working the same with alpha, probably bits offset issues
    return java.lang.String.format("#%06X", 0xFFFFFF and aColor)
}
