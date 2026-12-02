package com.dreamsofts.neodm.downloads

/**
 * Download-list import (spec 025 Batch G1, UX-17 — 1DM's import
 * downloads, re-implemented clean-room).
 *
 * Three sources, one list:
 * - a plain URL list (one URL per line);
 * - 1DM's own export format: `name|url` lines (the name is kept
 *   as the download's file name; a line without `|` is a bare URL);
 * - a single link (one pasted URL — the add sheet's probe path).
 *
 * Options (the import dialog's checkboxes):
 * - [hideDuplicates]: drop a URL already present in the list
 *   (case-sensitive — `File.JPG` and `file.jpg` are different
 *   downloads, 1DM's rule);
 * - [skipServerCheck]: do not probe the URLs first — the list goes
 *   straight to the add step (the probe is what the server check
 *   is; skipping it never invents a size or a name).
 *
 * Pure — the screen feeds the parsed list into the batch-add probe
 * flow (`BatchProber`), which owns the concurrency and the add.
 */
object DownloadLinkImporter {

    /** The import options (the dialog's checkboxes). */
    data class Options(
        /** Drop a URL already in the list (case-sensitive). */
        val hideDuplicates: Boolean = true,
        /** Skip the probe (server check) — add the URLs as-is. */
        val skipServerCheck: Boolean = false,
    )

    /** One parsed line: the URL + the file name the export carried (null = derive it). */
    data class ImportedLink(val url: String, val fileName: String?)

    /**
     * Parses [text] into links. Blank lines are dropped; a line
     * that is not a URL (no scheme) is dropped too — the import
     * never enqueues garbage, and the caller reports the dropped
     * count. A `name|url` line keeps the name; a bare line is a
     * bare URL. Duplicates are dropped when [Options.hideDuplicates]
     * is set (case-sensitive, first occurrence wins).
     */
    fun parse(text: String, options: Options = Options()): List<ImportedLink> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<ImportedLink>()
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val (name, url) = parseLine(line)
            if (!isUrl(url)) continue
            if (options.hideDuplicates && !seen.add(url)) continue
            out.add(ImportedLink(url = url, fileName = name))
        }
        return out
    }

    /** Splits one line into (file name, URL). `name|url` keeps the name; a bare line is a bare URL. */
    fun parseLine(line: String): Pair<String?, String> {
        val bar = line.indexOf('|')
        if (bar < 0) return null to line
        val name = line.substring(0, bar).trim().takeIf { it.isNotEmpty() }
        val url = line.substring(bar + 1).trim()
        return name to url
    }

    /** True when the text looks like a URL (a scheme + something after it). */
    fun isUrl(text: String): Boolean {
        val schemeEnd = text.indexOf("://")
        if (schemeEnd <= 0) return false
        val scheme = text.substring(0, schemeEnd)
        if (scheme.any { !it.isLetterOrDigit() && it != '+' && it != '-' && it != '.' }) return false
        return text.length > schemeEnd + 3
    }
}

/**
 * Download-list export (spec 025 Batch G1, UX-18 — 1DM's export
 * links, re-implemented clean-room).
 *
 * The export is 1DM's own format: one line per download,
 * `name|url` (the name is the row's file name, so an import round-
 * trips it). The text goes to the share sheet and to a `.txt` file
 * in the Download folder — the caller owns both, this object only
 * builds the text. Pure.
 */
object DownloadLinkExporter {

    /** One exported row: the file name + the URL. */
    data class ExportedLink(val fileName: String, val url: String)

    /** Builds the export text: one `name|url` line per link, in order. */
    fun build(links: List<ExportedLink>): String =
        links.joinToString("\n") { "${sanitize(it.fileName)}|${it.url}" }

    /** A file name is one line — a `|` or newline inside it would break the format. */
    fun sanitize(fileName: String): String =
        fileName.replace('|', '_').replace('\n', ' ').replace('\r', ' ').trim()
}
