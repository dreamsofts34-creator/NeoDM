package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/**
 * DASH MPD parsing (Phase 5.2, FR-509–FR-510, FR-512–FR-513,
 * contracts §9.3–§9.6). Pure Kotlin, no Android imports,
 * JVM-testable on the recorded fixtures under
 * `src/test/resources/manifests/`.
 *
 * Supports `SegmentTemplate` with a number-based expansion
 * (`duration` + `startNumber`) and `SegmentTimeline` (explicit
 * `S` elements with `t`/`d`/`r`), and CMAF/fMP4 (init segments +
 * media segments). `SegmentList` addressing is not supported — it
 * is a typed error, never a silent mis-parse.
 *
 * - Relative URLs resolve against the manifest URL plus the
 *   `BaseURL` chain (MPD → Period → AdaptationSet → Representation),
 *   FR-510.
 * - Live MPDs (`type="dynamic"`) are a typed error: a DASH live
 *   manifest has no finite segment list to enumerate, so the
 *   record-until-stop-or-reject decision (FR-511) cannot be made
 *   from it — the rejection happens before the download starts,
 *   with a clear reason. HLS live is the record-until-stop path.
 * - Any `ContentProtection` element is [ParseResult.Err] with reason
 *   `"DRM not supported"` (FR-512) — no key fetch, no circumvention.
 * - Malformed input is [ParseResult.Err], never a crash (FR-513).
 * - Inputs are bounded (contracts §9.4): manifest text over 1 MiB
 *   or more than 10,000 segments is [ParseResult.Err], never an OOM.
 *
 * XML hardening: the factory disables DOCTYPE declarations and
 * external entities (an MPD is untrusted web content). The parser
 * is namespace-unaware — MPDs use the default namespace in practice,
 * and tag-name matching on the local name is what the fixtures and
 * real manifests carry.
 */
object DashParser {

    /** Manifest text cap (contracts §9.4): 1 MiB. */
    const val MAX_MANIFEST_CHARS = 1_048_576

    /** Segment-count cap per manifest (contracts §9.4). */
    const val MAX_SEGMENTS = 10_000

    /** The exact DRM refusal reason (FR-512). */
    const val DRM_NOT_SUPPORTED = "DRM not supported"

    /**
     * Parses the MPD [text] fetched from [baseUrl] (the manifest URL
     * — relative segment URLs resolve against it, FR-510).
     */
    fun parse(text: String, baseUrl: String): ParseResult<DashManifest> {
        if (text.length > MAX_MANIFEST_CHARS) {
            return ParseResult.Err(
                "Manifest too large (max 1 MiB, got ${text.length} chars)",
            )
        }
        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                // Untrusted XML: no DOCTYPE, no external entities.
                try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) { /* best effort */ }
                try { setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) { /* best effort */ }
                try { setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) { /* best effort */ }
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
            factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
        } catch (e: Exception) {
            return ParseResult.Err("Malformed manifest: not parseable XML (${e.message})")
        }
        val root = document.documentElement
            ?: return ParseResult.Err("Malformed manifest: no root element")
        if (root.tagName != "MPD") {
            return ParseResult.Err("Malformed manifest: root is not MPD")
        }
        if (root.getAttribute("type").equals("dynamic", ignoreCase = true)) {
            return ParseResult.Err(
                "Live DASH playlists (type=dynamic) are not supported for download",
            )
        }
        if (root.getElementsByTagName("ContentProtection").length > 0) {
            return ParseResult.Err(DRM_NOT_SUPPORTED)
        }
        val manifestDurationMs = root.getAttribute("mediaPresentationDuration")
            .takeIf { it.isNotEmpty() }?.let { parseIsoDurationMs(it) }

        val periods = mutableListOf<DashPeriod>()
        var segmentCount = 0
        for (periodEl in directChildren(root, "Period")) {
            val periodBase = childText(periodEl, "BaseURL")?.let { resolve(baseUrl, it) } ?: baseUrl
            val periodDurationMs = periodEl.getAttribute("duration")
                .takeIf { it.isNotEmpty() }?.let { parseIsoDurationMs(it) }
                ?: manifestDurationMs
            val adaptations = mutableListOf<DashAdaptation>()
            for (adaptEl in directChildren(periodEl, "AdaptationSet")) {
                when (val parsed = parseAdaptation(adaptEl, periodBase, periodDurationMs)) {
                    is ParseResult.Err -> return parsed
                    is ParseResult.Ok -> {
                        segmentCount += parsed.value.representations.sumOf { it.segments.size }
                        if (segmentCount > MAX_SEGMENTS) {
                            return ParseResult.Err("Too many segments (max $MAX_SEGMENTS)")
                        }
                        adaptations += parsed.value
                    }
                }
            }
            if (adaptations.isEmpty()) {
                return ParseResult.Err("Malformed manifest: Period has no AdaptationSet")
            }
            periods += DashPeriod(adaptations, periodDurationMs)
        }
        if (periods.isEmpty()) {
            return ParseResult.Err("Malformed manifest: MPD has no Period")
        }
        return ParseResult.Ok(DashManifest(periods, manifestDurationMs))
    }

    private fun parseAdaptation(
        adaptEl: Element,
        periodBase: String,
        periodDurationMs: Long?,
    ): ParseResult<DashAdaptation> {
        val adaptBase = childText(adaptEl, "BaseURL")?.let { resolve(periodBase, it) } ?: periodBase
        val contentType = adaptEl.getAttribute("contentType").takeIf { it.isNotEmpty() }
            ?: adaptEl.getAttribute("mimeType").takeIf { it.isNotEmpty() }
                ?.substringBefore("/")
        val mimeType = adaptEl.getAttribute("mimeType").takeIf { it.isNotEmpty() }
        val templateEl = directChild(adaptEl, "SegmentTemplate")
        val segmentListEl = directChild(adaptEl, "SegmentList")
        if (templateEl == null && segmentListEl != null) {
            return ParseResult.Err("SegmentList addressing is not supported")
        }
        if (templateEl == null) {
            return ParseResult.Err(
                "Malformed manifest: AdaptationSet has no SegmentTemplate",
            )
        }
        val template = when (val t = parseTemplate(templateEl)) {
            is ParseResult.Err -> return t
            is ParseResult.Ok -> t.value
        }
        val representations = mutableListOf<DashRepresentation>()
        for (repEl in directChildren(adaptEl, "Representation")) {
            val repBase = childText(repEl, "BaseURL")?.let { resolve(adaptBase, it) } ?: adaptBase
            val id = repEl.getAttribute("id").takeIf { it.isNotEmpty() }
            val repMime = repEl.getAttribute("mimeType").takeIf { it.isNotEmpty() } ?: mimeType
            when (val segments = expandSegments(template, repEl, id, repBase, periodDurationMs)) {
                is ParseResult.Err -> return segments
                is ParseResult.Ok -> {
                    if (template.initialization?.contains("\$RepresentationID\$") == true &&
                        id == null
                    ) {
                        return ParseResult.Err(
                            "Malformed manifest: SegmentTemplate needs a Representation id",
                        )
                    }
                    val initUrl = template.initialization?.let { pattern ->
                        resolve(repBase, substitute(pattern, id, null, null))
                    }
                    representations += DashRepresentation(
                        id = id ?: "",
                        bandwidthBps = repEl.getAttribute("bandwidth")
                            .takeIf { it.isNotEmpty() }?.toLongOrNull(),
                        codecs = repEl.getAttribute("codecs").takeIf { it.isNotEmpty() },
                        width = repEl.getAttribute("width")
                            .takeIf { it.isNotEmpty() }?.toIntOrNull(),
                        height = repEl.getAttribute("height")
                            .takeIf { it.isNotEmpty() }?.toIntOrNull(),
                        mimeType = repMime,
                        contentType = contentType,
                        initUrl = initUrl,
                        segments = segments.value,
                    )
                }
            }
        }
        if (representations.isEmpty()) {
            return ParseResult.Err(
                "Malformed manifest: AdaptationSet has no Representation",
            )
        }
        return ParseResult.Ok(DashAdaptation(contentType, representations))
    }

    private data class Template(
        val timescale: Long,
        val duration: Long?,
        val media: String,
        val initialization: String?,
        val startNumber: Long,
        val timeline: List<TimelineEntry>,
    )

    private data class TimelineEntry(val start: Long, val duration: Long, val repeat: Long)

    private fun parseTemplate(el: Element): ParseResult<Template> {
        val media = el.getAttribute("media").takeIf { it.isNotEmpty() }
            ?: return ParseResult.Err(
                "Malformed manifest: SegmentTemplate without media pattern",
            )
        val timelineEl = directChild(el, "SegmentTimeline")
        val timeline = timelineEl?.let { tl ->
            val entries = mutableListOf<TimelineEntry>()
            var cursor = 0L
            for (s in directChildren(tl, "S")) {
                val t = s.getAttribute("t").takeIf { it.isNotEmpty() }?.toLongOrNull()
                val d = s.getAttribute("d").takeIf { it.isNotEmpty() }?.toLongOrNull()
                    ?: return ParseResult.Err(
                        "Malformed manifest: SegmentTimeline S without duration",
                    )
                val r = s.getAttribute("r").takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L
                val start = t ?: cursor
                entries += TimelineEntry(start, d, r)
                // r = -1 repeats to the period end; the cursor (used
                // only when the next S has no t) advances one segment
                // — the real repeat count is resolved at expansion
                // time, where the period duration is known.
                cursor = start + d * (maxOf(r, 0L) + 1)
            }
            entries
        } ?: emptyList()
        return ParseResult.Ok(
            Template(
                timescale = el.getAttribute("timescale").takeIf { it.isNotEmpty() }
                    ?.toLongOrNull() ?: 1L,
                duration = el.getAttribute("duration").takeIf { it.isNotEmpty() }
                    ?.toLongOrNull(),
                media = media,
                initialization = el.getAttribute("initialization").takeIf { it.isNotEmpty() },
                startNumber = el.getAttribute("startNumber").takeIf { it.isNotEmpty() }
                    ?.toLongOrNull() ?: 1L,
                timeline = timeline,
            ),
        )
    }

    private fun expandSegments(
        template: Template,
        repEl: Element,
        repId: String?,
        base: String,
        periodDurationMs: Long?,
    ): ParseResult<List<DashSegment>> {
        if (template.media.contains("\$RepresentationID\$") && repId == null) {
            return ParseResult.Err(
                "Malformed manifest: SegmentTemplate needs a Representation id",
            )
        }
        val segments = mutableListOf<DashSegment>()
        fun add(url: String, durationMs: Long?): ParseResult<Unit> {
            if (segments.size >= MAX_SEGMENTS) {
                return ParseResult.Err("Too many segments (max $MAX_SEGMENTS)")
            }
            segments += DashSegment(url, durationMs)
            return ParseResult.Ok(Unit)
        }
        if (template.timeline.isNotEmpty()) {
            for (entry in template.timeline) {
                // r = -1 repeats to the end of the period (static MPDs
                // only — dynamic MPDs were rejected above).
                val repeats = if (entry.repeat < 0) {
                    val remaining = periodDurationMs
                        ?.let { it - entry.start * 1000L / template.timescale }
                        ?: return ParseResult.Err(
                            "Malformed manifest: unbounded SegmentTimeline repeat",
                        )
                    val perMs = entry.duration * 1000L / template.timescale
                    if (perMs <= 0) {
                        return ParseResult.Err("Malformed manifest: zero segment duration")
                    }
                    (remaining + perMs - 1) / perMs
                } else {
                    entry.repeat + 1
                }
                var time = entry.start
                repeat(repeats.toInt()) {
                    val url = resolve(
                        base,
                        substitute(template.media, repId, null, time),
                    )
                    when (val r = add(url, entry.duration * 1000L / template.timescale)) {
                        is ParseResult.Err -> return r
                        is ParseResult.Ok -> Unit
                    }
                    time += entry.duration
                }
            }
            return ParseResult.Ok(segments)
        }
        val duration = template.duration ?: return ParseResult.Err(
            "Malformed manifest: SegmentTemplate without duration or SegmentTimeline",
        )
        if (duration <= 0 || template.timescale <= 0) {
            return ParseResult.Err("Malformed manifest: zero segment duration")
        }
        val segmentMs = duration * 1000L / template.timescale
        val count = periodDurationMs?.let { (it + segmentMs - 1) / segmentMs }
            ?: return ParseResult.Err(
                "Malformed manifest: cannot count segments without a Period duration",
            )
        var number = template.startNumber
        repeat(count.toInt()) {
            val url = resolve(
                base,
                substitute(template.media, repId, number, null),
            )
            when (val r = add(url, segmentMs)) {
                is ParseResult.Err -> return r
                is ParseResult.Ok -> Unit
            }
            number++
        }
        return ParseResult.Ok(segments)
    }

    /**
     * Substitutes a SegmentTemplate pattern: `$RepresentationID$`,
     * `$Number$` / `$Number%05d$`, `$Time$` / `$Time%013d$`, and `$$`
     * (a literal `$`). `$Number$` / `$Time$` default to 0 when the
     * caller does not supply them (they are only used in the
     * expansion mode that supplies them). `$RepresentationID$` with
     * no id is a caller error — the caller checks for it and returns
     * a typed error before substituting, never a silently wrong URL.
     */
    internal fun substitute(
        pattern: String,
        repId: String?,
        number: Long?,
        time: Long?,
    ): String {
        var out = pattern.replace("$$", "\u0000")
        out = out.replace("\$RepresentationID\$", repId ?: "")
        val numberRegex = Regex("\\\$Number(%0(\\d+)d)?\\\$")
        out = numberRegex.replace(out) { m ->
            val width = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()
            val value = (number ?: 0L).toString()
            if (width != null) value.padStart(width, '0') else value
        }
        val timeRegex = Regex("\\\$Time(%0(\\d+)d)?\\\$")
        out = timeRegex.replace(out) { m ->
            val width = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()
            val value = (time ?: 0L).toString()
            if (width != null) value.padStart(width, '0') else value
        }
        return out.replace("\u0000", "$")
    }

    /** Parses an ISO 8601 duration (`PT30S`, `PT1.5S`, `PT1H2M3S`) to milliseconds. */
    internal fun parseIsoDurationMs(raw: String): Long? {
        val match = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""")
            .matchEntire(raw.trim()) ?: return null
        val hours = match.groupValues[1].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 0.0
        val minutes = match.groupValues[2].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 0.0
        val seconds = match.groupValues[3].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 0.0
        if (hours == 0.0 && minutes == 0.0 && seconds == 0.0) return null
        return ((hours * 3600 + minutes * 60 + seconds) * 1000).toLong()
    }

    /** Resolves [relative] against [base] (absolute URLs pass through). */
    internal fun resolve(base: String, relative: String): String =
        try {
            java.net.URI(base).resolve(relative).toString()
        } catch (_: Exception) {
            relative
        }

    private fun directChildren(el: Element, tag: String): List<Element> {
        val out = mutableListOf<Element>()
        val nodes = el.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element && node.tagName == tag) out += node
        }
        return out
    }

    private fun directChild(el: Element, tag: String): Element? =
        directChildren(el, tag).firstOrNull()

    private fun childText(el: Element, tag: String): String? =
        directChild(el, tag)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
}

/** A parsed DASH MPD. */
data class DashManifest(
    val periods: List<DashPeriod>,
    val durationMs: Long?,
)

/** One MPD Period. */
data class DashPeriod(
    val adaptations: List<DashAdaptation>,
    val durationMs: Long?,
)

/** One AdaptationSet (one content type, several representations). */
data class DashAdaptation(
    val contentType: String?,
    val representations: List<DashRepresentation>,
)

/** One Representation: its init segment + its media segments. */
data class DashRepresentation(
    val id: String,
    val bandwidthBps: Long?,
    val codecs: String?,
    val width: Int?,
    val height: Int?,
    val mimeType: String?,
    val contentType: String?,
    val initUrl: String?,
    val segments: List<DashSegment>,
) {
    /**
     * The engine-boundary form (G-2): this representation's segments
     * as [PlaylistSegmentInput]s, each carrying the representation's
     * init segment. Video + audio representations are joined by the
     * remux step (Chunk 3), never by the parser.
     */
    fun toPlaylistInputs(): List<PlaylistSegmentInput> = segments.map {
        PlaylistSegmentInput(
            url = it.url,
            byteRange = it.byteRange,
            initSegmentRef = initUrl,
            durationMs = it.durationMs,
        )
    }
}

/** One DASH media segment. */
data class DashSegment(
    val url: String,
    val durationMs: Long?,
    val byteRange: LongRange? = null,
)
