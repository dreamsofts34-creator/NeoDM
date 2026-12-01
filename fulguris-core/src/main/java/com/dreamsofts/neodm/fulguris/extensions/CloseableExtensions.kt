package com.dreamsofts.neodm.fulguris.extensions

import android.util.Log
import java.io.Closeable

/**
 * Close a [Closeable] and absorb any exceptions within [block], logging them when they occur.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.extensions; unchanged apart from the
 * package.
 */
inline fun <T : Closeable, R> T.safeUse(block: (T) -> R): R? {
    return try {
        this.use(block)
    } catch (throwable: Throwable) {
        Log.e("Closeable", "Unable to parse results", throwable)
        null
    }
}
