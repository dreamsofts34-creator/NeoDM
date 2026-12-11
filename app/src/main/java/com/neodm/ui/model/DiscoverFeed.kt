package com.neodm.ui.model

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/** One Discover feed card: a real news article, never a placeholder. */
data class DiscoverArticle(
    val title: String,
    val url: String,
    val source: String,
    /** Epoch millis from the feed's pubDate; 0 when the feed gave none. */
    val publishedAt: Long,
    /** The source's site URL (the feed's <source url="…">); empty when the feed gave none. */
    val sourceUrl: String = "",
)

/**
 * The NTP Discover feed (Lane G4 — Chrome NTP).
 *
 * Chrome's Discover is a real news feed, not sample headlines. The
 * app has no image loader, so cards show title + source + time with
 * the source favicon — no thumbnails. The feed is Google News RSS
 * for the device locale (a public feed, no key, no account).
 *
 * A failed fetch resolves to an empty list and the NTP hides the
 * section — exactly like Chrome with the feed off — never a fake or
 * stale card. Parsing is pure ([parseRss]) so tests can pin it
 * without a network.
 */
object DiscoverFeed {

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /** Google News RSS top stories for [locale] (default: the device locale). */
    fun feedUrl(locale: Locale = Locale.getDefault()): String {
        val lang = locale.language.ifBlank { "en" }
        val country = locale.country.ifBlank { "US" }
        return "https://news.google.com/rss?hl=$lang&gl=$country&ceid=$country:$lang"
    }

    /** Fetches the top stories (max [limit]); empty on any failure. */
    suspend fun fetchTopStories(limit: Int = 10): List<DiscoverArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(feedUrl()).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) emptyList() else parseRss(body, limit)
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Parses a Google News RSS document into articles (newest first,
     * as the feed orders them). Malformed items are skipped; a
     * malformed document yields an empty list.
     */
    fun parseRss(xml: String, limit: Int = 10): List<DiscoverArticle> {
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(xml.reader())
            val out = ArrayList<DiscoverArticle>()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT && out.size < limit) {
                if (event == XmlPullParser.START_TAG && parser.name == "item") {
                    readItem(parser)?.let { out += it }
                }
                event = parser.next()
            }
            out
        }.getOrDefault(emptyList())
    }

    /** Reads one <item> (parser positioned on its START_TAG). */
    private fun readItem(parser: XmlPullParser): DiscoverArticle? {
        var title = ""
        var link = ""
        var source = ""
        var sourceUrl = ""
        var publishedAt = 0L
        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.name == "item")) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "title" -> title = parser.nextText().trim()
                    "link" -> link = parser.nextText().trim()
                    "source" -> {
                        sourceUrl = parser.getAttributeValue(null, "url").orEmpty().trim()
                        source = parser.nextText().trim()
                    }
                    "pubDate" -> publishedAt = parsePubDate(parser.nextText().trim())
                }
            }
            event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
        }
        if (title.isEmpty() || link.isEmpty()) return null
        return DiscoverArticle(title, link, source, publishedAt, sourceUrl)
    }

    /** RSS pubDate ("Tue, 10 Dec 2024 07:00:00 GMT"); 0 when unparseable. */
    private fun parsePubDate(raw: String): Long {
        if (raw.isEmpty()) return 0L
        return runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).parse(raw)?.time ?: 0L
        }.getOrDefault(0L)
    }
}
