package com.dreamsofts.neodm.fulguris.extensions

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog

/**
 * Forked from Fulguris into NeoDM (spec 019): only the default-favicon
 * helper the tab header uses is carried over (the rest of Fulguris's
 * ContextExtensions — theme, drawables, orientation — is not needed by
 * the fork).
 */
fun Context.createDefaultFavicon(): Bitmap {
    FulgurisLog.v("createDefaultFavicon")
    val drawable = ContextCompat.getDrawable(this, R.drawable.ic_web)
        ?: throw IllegalStateException("ic_web drawable missing")
    return drawable.toBitmap()
}
