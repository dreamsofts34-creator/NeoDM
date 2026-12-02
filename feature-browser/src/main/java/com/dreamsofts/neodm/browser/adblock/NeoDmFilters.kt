package com.dreamsofts.neodm.browser.adblock

import android.content.Context

/**
 * NeoDM's own filter list (spec 025 Batch C, §7): the bundled
 * `neodm-filters.txt` asset (our own rules — see the asset header).
 * It is the 1DM-filters-equivalent: the base list that ships enabled
 * without any licence question, because we wrote it.
 */
object NeoDmFilters {
    const val ASSET_NAME: String = "neodm-filters.txt"

    /** The bundled list text. */
    fun loadAsset(context: Context): String =
        context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
}
