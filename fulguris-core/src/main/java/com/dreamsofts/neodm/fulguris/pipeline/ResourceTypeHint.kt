package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The resource-type hint for an intercepted URL (spec 025 Batch B,
 * §2 step 11 — 1DM's `getResourceTypeHint`, `i.rk5`).
 *
 * 1DM resolves the hint from the URL extension plus the async
 * `ResourceTypeHintWaiter` and the §3.5 RESOURCE_TYPE_HINTS
 * document-start script (which reports script/stylesheet URLs whose
 * extension does not reveal their type). Batch B implements the
 * synchronous extension half; the async waiter lands with Batch C's
 * engine (it needs the engine's generation counter) and the script
 * half lands with Batch D.
 *
 * NeoDM code; the hint values are our own.
 */
enum class ResourceTypeHint {
    DOCUMENT,
    SCRIPT,
    STYLESHEET,
    IMAGE,
    MEDIA,
    FONT,
    OTHER;

    companion object {
        /**
         * The hint for [url], from its extension (lower-cased, query
         * and fragment stripped). Never throws; unknown or
         * extension-less URLs are [OTHER].
         */
        fun fromUrl(url: String): ResourceTypeHint {
            val path = url
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('/')
            val ext = path.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "html", "htm", "php", "asp", "aspx", "jsp" -> DOCUMENT
                "js", "mjs", "cjs" -> SCRIPT
                "css" -> STYLESHEET
                "png", "jpg", "jpeg", "gif", "webp", "svg", "avif", "bmp", "ico" -> IMAGE
                "mp4", "webm", "mp3", "ogg", "wav", "m4a", "m4v", "mov", "avi", "mkv",
                "m3u8", "mpd", "ts", "m4s" -> MEDIA
                "woff", "woff2", "ttf", "otf", "eot" -> FONT
                else -> OTHER
            }
        }
    }
}
