/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.favicon. Adaptations:
 * - RxJava is gone: `faviconForUrl` is a suspend function (IO
 *   dispatcher) and `cacheFaviconForUrl` is a plain function that
 *   launches its work into the model's own IO scope (fire-and-forget,
 *   as the Chrome client calls it synchronously).
 * - Palette is gone (its artifact is not in the local Gradle cache
 *   and the sandbox proxy cannot fetch it): the dominant colour is
 *   computed by a small manual downscale + histogram
 *   (`dominantColor`), and `palette.dominantSwatch != null` becomes
 *   "the bitmap has at least one opaque pixel". The dark-favicon
 *   inversion thresholds (0.02) and the "exclude white GitHub
 *   variant" behaviour are unchanged.
 * - The default letter bitmap size is 24dp (Fulguris's
 *   `material_grid_small_icon` dimen, inlined — the fork has no
 *   dimens).
 */

package com.dreamsofts.neodm.fulguris.favicon

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.LruCache
import androidx.annotation.ColorInt
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.extensions.invert
import com.dreamsofts.neodm.fulguris.extensions.isInvalid
import com.dreamsofts.neodm.fulguris.extensions.pad
import com.dreamsofts.neodm.fulguris.extensions.safeUse
import com.dreamsofts.neodm.fulguris.utils.DrawableUtils
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.utils.getFilteredColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Model that can fetch favicons
 * from URLs and also cache them.
 */
@Singleton
class FaviconModel @Inject constructor(
    private val application: Application
) {

    /**
     * The four letter-tile colours (blue, green, red, orange, in that
     * order). Normally loaded from the module's resources on first use;
     * a host or a test may supply them directly to avoid a resource
     * lookup. Kept as a settable property (not a constructor parameter)
     * so Hilt construction is unaffected.
     */
    var bookmarkColors: IntArray? = null

    /** Fire-and-forget IO work (favicon caching). Never cancelled. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val loaderOptions = BitmapFactory.Options()
    private val bookmarkIconSize = FileUtils.dpToPx(24f)
    private val faviconCache = object : LruCache<String, Bitmap>(FileUtils.megabytesToBytes(1).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /**
     * Retrieves a favicon from the memory cache.Bitmap may not be present if no bitmap has been
     * added for the URL or if it has been evicted from the memory cache.
     *
     * @param url the URL to retrieve the bitmap for.
     * @return the bitmap associated with the URL, may be null.
     */
    private fun getFaviconFromMemCache(url: String): Bitmap? {
        synchronized(faviconCache) {
            return faviconCache.get(url)
        }
    }

    /** The letter-tile colours, supplied directly or from resources. */
    private fun bookmarkColorsOrDefault(): IntArray = bookmarkColors ?: intArrayOf(
        ContextCompat.getColor(application, R.color.bookmark_default_blue),
        ContextCompat.getColor(application, R.color.bookmark_default_green),
        ContextCompat.getColor(application, R.color.bookmark_default_red),
        ContextCompat.getColor(application, R.color.bookmark_default_orange)
    )

    fun createDefaultBitmapForTitle(title: String?): Bitmap {
        val firstTitleCharacter = title?.takeIf(String::isNotBlank)?.let { it[0] } ?: '?'

        @ColorInt val defaultFaviconColor = DrawableUtils.characterToColorHash(
            firstTitleCharacter,
            bookmarkColorsOrDefault()
        )

        return DrawableUtils.createRoundedLetterImage(
            firstTitleCharacter,
            bookmarkIconSize,
            bookmarkIconSize,
            defaultFaviconColor
        )
    }

    /**
     * Adds a bitmap to the memory cache for the given URL.
     *
     * @param url    the URL to map the bitmap to.
     * @param bitmap the bitmap to store.
     */
    private fun addFaviconToMemCache(url: String, bitmap: Bitmap) {
        synchronized(faviconCache) {
            faviconCache.put(url, bitmap)
        }
    }

    /**
     * Retrieves the favicon for a URL, may be from network or cache.
     *
     * @param url   The URL that we should retrieve the favicon for.
     * @param title The title for the web page.
     */
    suspend fun faviconForUrl(url: String, title: String, aOnDark: Boolean): Bitmap = withContext(Dispatchers.IO) {
        val uri = url.toUri().toValidUri()
            ?: return@withContext createDefaultBitmapForTitle(title).pad()

        val cachedFavicon = getFaviconFromMemCache(url)

        if (cachedFavicon != null) {
            return@withContext cachedFavicon.pad()
        }

        // Try get the icon for the theme that was asked
        var faviconCacheFile = getFaviconCacheFile(application, uri, aOnDark)
        // If no icon and we ask for the dark variant
        if (!faviconCacheFile.exists() && aOnDark) {
            // Try get the light variant then
            faviconCacheFile = getFaviconCacheFile(application, uri, false)
        }

        if (faviconCacheFile.exists()) {
            val storedFavicon = BitmapFactory.decodeFile(faviconCacheFile.path, loaderOptions)

            if (storedFavicon != null) {
                addFaviconToMemCache(url, storedFavicon)
                return@withContext storedFavicon.pad()
            }
        }

        return@withContext createDefaultBitmapForTitle(title).pad()
    }

    /**
     * Caches a favicon for a particular URL (fire-and-forget).
     * Returns the job doing the write, so tests can join it.
     *
     * @param favicon the favicon to cache.
     * @param url     the URL to cache the favicon for.
     */
    fun cacheFaviconForUrl(favicon: Bitmap, url: String): Job {
        return scope.launch {
            val uri = url.toUri().toValidUri() ?: return@launch

            FulgurisLog.d("Caching icon for ${uri.host}")

            // Validate bitmap before using it
            // Bitmap must not be recycled and must have valid dimensions to avoid IllegalArgumentException
            if (favicon.isInvalid()) {
                FulgurisLog.w("cacheFaviconForUrl: Invalid bitmap (recycled=${favicon.isRecycled}, width=${favicon.width}, height=${favicon.height})")
                // Skip caching for invalid bitmaps
                return@launch
            }

            /** TODO: This code was duplicated from [ImageView.setImageForTheme] fix it, somehow */
            // Check if that favicon is dark enough that it needs an inverted variant to be used on dark theme
            val dominant = dominantColor(favicon)
            val filteredColor = Color.BLACK or getFilteredColor(favicon) // OR with opaque black to remove transparency glitches
            val filteredLuminance = ColorUtils.calculateLuminance(filteredColor)
            //val color = Color.BLACK or (it.getVibrantColor(it.getLightVibrantColor(it.getDominantColor(Color.BLACK))))
            val color = dominant ?: Color.BLACK
            val luminance = ColorUtils.calculateLuminance(color)
            // Lowered threshold from 0.025 to 0.02 for it to work with bbc.com/future
            // At 0.015 it does not kick in for GitHub
            val threshold = 0.02
            // Use white filter on darkest favicons
            // Filtered luminance  works well enough for theregister.co.uk and github.com while not impacting bbc.co.uk
            // Luminance from dominant color was added to prevent toytowngermany.com from being filtered
            if (luminance < threshold && filteredLuminance < threshold
                // Needed to exclude white favicon variant provided by GitHub dark web theme
                && dominant != null)
            {
                // Yes, that favicon needs an inverted variant
                FileOutputStream(getFaviconCacheFile(application, uri, true)).safeUse {
                    favicon.invert().compress(Bitmap.CompressFormat.PNG, 100, it)
                    it.flush()
                }
            } else {
                // Dark favicon cache not needed anymore then, just delete that file if any.
                // Notably the case after switching to app dark theme and using GitHub or other sites providing favicon for dark web theme.
                getFaviconCacheFile(application, uri, true).delete()
            }

            FileOutputStream(getFaviconCacheFile(application, uri, false)).safeUse {
                favicon.compress(Bitmap.CompressFormat.PNG, 100, it)
                it.flush()
            }
        }
    }

    /**
     * The dominant (most frequent) opaque colour of [bitmap], or null
     * when the bitmap has no opaque pixel at all.
     *
     * Palette-free replacement for `Palette.getDominantColor`: the
     * bitmap is downscaled to at most 32×32, opaque pixels are
     * bucketed by 4-bits-per-channel, and the most frequent bucket's
     * average colour wins. Good enough for the dark-favicon check
     * (luminance threshold), not a general colour extractor.
     */
    private fun dominantColor(bitmap: Bitmap): Int? {
        val sample = if (bitmap.width > 32 || bitmap.height > 32) {
            Bitmap.createScaledBitmap(bitmap, 32.coerceAtMost(bitmap.width), 32.coerceAtMost(bitmap.height), true)
        } else {
            bitmap
        }
        // bucket -> (count, rSum, gSum, bSum)
        val buckets = HashMap<Int, IntArray>()
        for (y in 0 until sample.height) {
            for (x in 0 until sample.width) {
                val pixel = sample.getPixel(x, y)
                if (Color.alpha(pixel) < 128) continue
                val key = ((Color.red(pixel) shr 4) shl 8) or ((Color.green(pixel) shr 4) shl 4) or (Color.blue(pixel) shr 4)
                val acc = buckets.getOrPut(key) { IntArray(4) }
                acc[0]++
                acc[1] += Color.red(pixel)
                acc[2] += Color.green(pixel)
                acc[3] += Color.blue(pixel)
            }
        }
        if (sample !== bitmap) sample.recycle()
        val best = buckets.maxByOrNull { it.value[0] } ?: return null
        val (count, rSum, gSum, bSum) = best.value
        return Color.rgb(rSum / count, gSum / count, bSum / count)
    }

    companion object {

        private const val TAG = "FaviconModel"

        /**
         * Creates the cache file for the favicon image. File name will be in the form of "hash of URI host".png
         *
         * @param app the context needed to retrieve the cache directory.
         * @param validUri the URI to use as a unique identifier.
         * @return a valid cache file.
         */
        @WorkerThread
        fun getFaviconCacheFile(app: Application, validUri: ValidUri, aOnDark: Boolean): File {
            val hash = validUri.host.hashCode().toString()

            return File(app.cacheDir, if (aOnDark) "ondark-" else {""} + "$hash.png")
        }
    }

}
