package com.dreamsofts.neodm.neo

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * B18 (CP-VS-7, P2-VS-2): the picker shows the video's poster in
 * the 40 dp tile when one is known. Posters load through this seam
 * — a small, dedicated client (never the download client, never
 * raw): http(s) only, 10 s connect/read timeouts, a 2 MB body cap,
 * decoded downsampled to ~144 px on the long edge, and null on any
 * failure (bad URL, bad status, oversize body, undecodable bytes).
 * The tile falls back to the Play icon, so a failed poster is
 * invisible — never an error state.
 *
 * The seam mirrors the blobMetadataReader pattern on
 * [FulgurisBrowserHost]: production code uses
 * [OkHttpVsPosterLoader]; tests replace it with a fake. The bitmap
 * cache lives on NeoState (`vsPosterBitmaps`) so a poster fetched
 * once survives sheet reopens and tab switches.
 */
fun interface VsPosterLoader {
    suspend fun load(url: String, referer: String?, userAgent: String?): ImageBitmap?
}

/** Maximum poster body accepted (2 MB) — a poster is a thumbnail, never a download. */
const val MAX_POSTER_BYTES: Long = 2L * 1024L * 1024L

/** Maximum poster dimension after downsampling (the tile is 40 dp). */
const val MAX_POSTER_DIMENSION_PX: Int = 144

/** Production [VsPosterLoader]: one small OkHttp client, tight timeouts, no redirects beyond the default. */
class OkHttpVsPosterLoader(
    private val client: OkHttpClient = defaultPosterClient(),
) : VsPosterLoader {

    override suspend fun load(url: String, referer: String?, userAgent: String?): ImageBitmap? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .apply {
                    referer?.takeIf { it.isNotBlank() }?.let { header("Referer", it) }
                    userAgent?.takeIf { it.isNotBlank() }?.let { header("User-Agent", it) }
                }
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                // Stream the body through a capped buffer: a hostile
                // poster URL must never allocate an unbounded body.
                val buffer = okio.Buffer()
                val source = body.source()
                var total = 0L
                while (true) {
                    val read = source.read(buffer, 8_192L)
                    if (read == -1L) break
                    total += read
                    if (total > MAX_POSTER_BYTES) return null
                }
                val bytes = buffer.readByteArray()
                decodePoster(bytes)
            }
        }.getOrNull()
    }

    companion object {
        fun defaultPosterClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        /**
         * Decodes [bytes] downsampled so the long edge is at most
         * [MAX_POSTER_DIMENSION_PX] px. Null when the bytes are not
         * a decodable image.
         */
        fun decodePoster(bytes: ByteArray): ImageBitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longest / sample > MAX_POSTER_DIMENSION_PX) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            return bitmap.asImageBitmap()
        }
    }
}
