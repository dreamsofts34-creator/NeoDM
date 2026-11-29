package com.dreamsofts.neodm.downloads

/**
 * Phase 3.1 (FR-3.1-07/08, T017/T018): whether an `ACTION_VIEW`
 * intent is a download target NeoDM should offer itself for.
 * Pure and JVM-testable; the manifest's `ACTION_VIEW` filter is the
 * coarse declaration, this function is the runtime gate MainActivity
 * applies before opening the Add sheet — so the two must agree.
 *
 * Rules:
 * - An explicit MIME type wins. `text/html` (and XHTML) is navigation,
 *   never a download. `application/` download types, `audio/` and
 *   `video/` are targets. Anything else with an explicit type —
 *   `text/`, `image/` — is viewing, not downloading, and is
 *   refused (an image tap opens the viewer, not a download row).
 * - With no MIME type, the URL's extension decides (the manifest
 *   pathPattern net): a known download extension is a target, a bare
 *   `https://…/` or an unknown extension is navigation.
 */
object ViewTarget {

    private val DOWNLOADABLE_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub",
        "mp3", "flac", "ogg", "m4a", "mp4", "mkv", "webm", "mov",
        "apk", "exe", "msi", "iso", "dmg", "bin",
    )

    private val DOWNLOADABLE_MIME_TYPES = setOf(
        "application/zip", "application/x-zip-compressed",
        "application/x-rar-compressed", "application/x-7z-compressed",
        "application/x-tar", "application/gzip", "application/x-gzip",
        "application/pdf", "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/epub+zip", "application/vnd.android.package-archive",
        "application/octet-stream", "application/x-msdownload",
        "application/x-iso9660-image",
    )

    fun isDownloadableViewTarget(url: String, mimeType: String?): Boolean {
        val type = mimeType?.lowercase()?.substringBefore(';')?.trim()
        if (type != null) {
            if (type == "text/html" || type == "application/xhtml+xml") return false
            if (type in DOWNLOADABLE_MIME_TYPES) return true
            if (type.startsWith("audio/") || type.startsWith("video/")) return true
            return false
        }
        val path = url.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in DOWNLOADABLE_EXTENSIONS
    }
}
