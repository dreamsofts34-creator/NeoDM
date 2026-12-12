package com.dreamsofts.neodm.vsengine

import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/**
 * DASH (.mpd) manifest parser — FRESH code written for NeoDM.
 *
 * Why a small DOM parser instead of Media3's `DashManifestParser` (which the
 * research suggested): the Media3 DASH parser lives in the separate
 * `androidx.media3:media3-exoplayer-dash` artifact, which is not in this
 * project's dependency graph, and its `Representation`/`DashSegmentIndex`
 * API cannot be verified without a compile. This parser is pure JVM
 * (`javax.xml`), so every case below is covered by plain unit tests, and it
 * resolves exactly what the resolver needs: per-representation segment
 * URLs for SegmentTemplate (Number/Time), SegmentList, and BaseURL manifests.
 *
 * Behaviour reference: SuperX's `VideoServiceSuperX` (GPL-3.0, read only —
 * no code copied) turns each MPD video Representation into one format
 * (`mpd-{height}p-{bandwidth}`) and keeps audio separate; this parser does
 * the same, in our own code.
 */
object VsDashParser {

    /** One video representation, resolved to downloadable segment URLs. */
    data class DashVariant(
        val representationId: String,
        val height: Int,
        val bandwidth: Long,
        val mimeType: String,
        val segmentUrls: List<String>,
        val initUrl: String?,
    )

    /** A parsed manifest: video variants + the companion audio track, if any. */
    data class DashManifest(
        val variants: List<DashVariant>,
        val audioRepresentationId: String?,
        val audioSegmentUrls: List<String>,
        val audioInitUrl: String?,
        val durationSec: Long,
        val isDrmProtected: Boolean,
    )

    /** Hard cap on segments resolved per representation (live manifests are snapshots). */
    const val MAX_SEGMENTS_PER_REPRESENTATION = 2000

    /**
     * Parses a manifest body into video variants + audio track.
     * Returns null when the body is not a parseable, non-DRM video manifest.
     *
     * B1 (CP-VS-5): every null return logs its reason through
     * [diagnostics] (host only) — a DASH miss is otherwise silent.
     * Defaults to [VsDiagnostics.NONE].
     */
    fun parseManifest(
        mpdUrl: String,
        manifestText: String,
        diagnostics: VsDiagnostics = VsDiagnostics.NONE,
    ): DashManifest? {
        val doc = runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isValidating = false
            }
            factory.newDocumentBuilder().parse(InputSource(StringReader(manifestText)))
        }.getOrNull() ?: run {
            diagnostics.log("VS dash parse host=${vsHostOf(mpdUrl)} reason=xml-parse-failed")
            return null
        }
        val root = doc.documentElement ?: run {
            diagnostics.log("VS dash parse host=${vsHostOf(mpdUrl)} reason=xml-parse-failed")
            return null
        }
        if (!root.tagName.equals("MPD", ignoreCase = true)) {
            diagnostics.log("VS dash parse host=${vsHostOf(mpdUrl)} reason=not-mpd")
            return null
        }

        val isDrm = hasDescendantTag(root, "ContentProtection")
        val durationSec = parseIso8601Duration(root.getAttribute("mediaPresentationDuration"))
        val baseUrl = childText(root, "BaseURL")?.trim().orEmpty()

        // B12 (CP-VS-8, P2-VS-5): Period-aware variants — the main
        // (longest) period only. The old loop flattened ALL periods
        // into one list, so a multi-period manifest (ad + main) could
        // resolve the ad's segments for a main-period quality (the
        // resolver picks the first height match). Each period is
        // collected separately, then the longest wins (explicit
        // Period@duration, else the longest finite timeline run, an
        // unbounded live timeline beating any finite one — see
        // [periodLengthSec]; ties keep the first period, which is
        // also the single-period behaviour). Audio follows the main
        // period too: a main period without audio is honestly
        // video-only.
        var variantCounter = 0
        val periodOutcomes = mutableListOf<PeriodOutcome>()
        for (period in elements(root, "Period")) {
            val periodBase = childText(period, "BaseURL")?.trim().orEmpty().ifBlank { baseUrl }
            val variants = mutableListOf<DashVariant>()
            var audioRepId: String? = null
            var audioSegments: List<String> = emptyList()
            var audioInit: String? = null
            for (set in elements(period, "AdaptationSet")) {
                val setMime = set.getAttribute("mimeType").lowercase()
                val setContent = set.getAttribute("contentType").lowercase()
                val isVideo = setMime.startsWith("video/") || setContent == "video"
                val isAudio = setMime.startsWith("audio/") || setContent == "audio"
                if (!isVideo && !isAudio) continue
                val setBase = childText(set, "BaseURL")?.trim().orEmpty().ifBlank { periodBase }
                for (rep in elements(set, "Representation")) {
                    val repId = rep.getAttribute("id").ifBlank { "rep-$variantCounter" }
                    val height = rep.getAttribute("height").toIntOrNull() ?: 0
                    val bandwidth = rep.getAttribute("bandwidth").toLongOrNull() ?: -1L
                    val mime = rep.getAttribute("mimeType").ifBlank { setMime }
                    val repBase = childText(rep, "BaseURL")?.trim().orEmpty().ifBlank { setBase }
                    val resolved = resolveRepresentationSegments(mpdUrl, rep, repBase, durationSec)
                    if (isVideo) {
                        // Direct-file BaseURL representations (progressive mp4/webm) count as variants too.
                        if (resolved.segmentUrls.isEmpty() && repBase.isNotBlank() &&
                            (repBase.endsWith(".mp4", true) || repBase.endsWith(".webm", true))
                        ) {
                            variants += DashVariant(
                                representationId = repId,
                                height = height,
                                bandwidth = bandwidth,
                                mimeType = mime.ifBlank { "video/mp4" },
                                segmentUrls = listOf(resolveUrl(mpdUrl, repBase)),
                                initUrl = null,
                            )
                            variantCounter++
                        } else if (resolved.segmentUrls.isNotEmpty()) {
                            variants += DashVariant(
                                representationId = repId,
                                height = height,
                                bandwidth = bandwidth,
                                mimeType = mime.ifBlank { "video/mp4" },
                                segmentUrls = resolved.segmentUrls,
                                initUrl = resolved.initUrl,
                            )
                            variantCounter++
                        }
                    } else if (isAudio && audioRepId == null && resolved.segmentUrls.isNotEmpty()) {
                        audioRepId = repId
                        audioSegments = resolved.segmentUrls
                        audioInit = resolved.initUrl
                    }
                }
            }
            periodOutcomes += PeriodOutcome(
                variants = variants,
                audioRepId = audioRepId,
                audioSegments = audioSegments,
                audioInit = audioInit,
                durationSec = periodLengthSec(period),
                segmentCount = variants.maxOfOrNull { it.segmentUrls.size } ?: 0,
            )
        }
        // Longest first; maxWithOrNull keeps the FIRST maximum on
        // ties, so equal-length periods resolve to the first one
        // (the old behaviour).
        val main = periodOutcomes.maxWithOrNull(
            compareBy<PeriodOutcome> { it.durationSec }.thenBy { it.segmentCount },
        )
        val videoVariants = main?.variants.orEmpty()
        val audioRepId = main?.audioRepId
        val audioSegments = main?.audioSegments.orEmpty()
        val audioInit = main?.audioInit

        if (videoVariants.isEmpty()) {
            diagnostics.log("VS dash parse host=${vsHostOf(mpdUrl)} reason=no-video-variants")
            return null
        }
        diagnostics.log(
            "VS dash parse host=${vsHostOf(mpdUrl)} outcome=ok variants=${videoVariants.size} " +
                "audio=${audioRepId != null} drm=$isDrm",
        )
        return DashManifest(
            variants = videoVariants.sortedByDescending { it.bandwidth },
            audioRepresentationId = audioRepId,
            audioSegmentUrls = audioSegments,
            audioInitUrl = audioInit,
            durationSec = durationSec,
            isDrmProtected = isDrm,
        )
    }

    /**
     * Sniffer-facing entry: one [VsStream] per video representation of the
     * manifest. All variants share the manifest URL (the registry groups by
     * it); the resolver re-parses the manifest at pick time and picks
     * the representation matching [VsStream.resolution]/[VsStream.bitrateBps].
     * The audio track is attached via [VsStream.audioUrl] only as a marker —
     * the resolver resolves the audio representation from the manifest.
     */
    fun parseManifestText(
        mpdUrl: String,
        manifestText: String,
        title: String,
        pageUrl: String,
        referer: String,
        userAgent: String,
        cookie: String,
        extraHeaders: Map<String, String>,
        thumbnailUrl: String?,
        diagnostics: VsDiagnostics = VsDiagnostics.NONE,
    ): List<VsStream> {
        val manifest = parseManifest(mpdUrl, manifestText, diagnostics) ?: return emptyList()
        val hasAudio = manifest.audioRepresentationId != null
        return manifest.variants.map { variant ->
            VsStream(
                url = mpdUrl,
                title = title,
                qualityLabel = qualityLabelFor(variant.height, variant.bandwidth),
                resolution = if (variant.height > 0) "x${variant.height}" else "",
                format = VsFormat.DASH,
                fileSizeBytes = -1L,
                durationSec = manifest.durationSec,
                mimeType = "application/dash+xml",
                referer = referer,
                userAgent = userAgent,
                cookie = cookie,
                extraHeaders = extraHeaders,
                // Marker, not a fetchable URL: the resolver resolves the audio
                // representation from the same manifest. The registry treats a
                // non-blank audioUrl as "this variant has companion audio".
                audioUrl = if (hasAudio) "$mpdUrl#audio" else null,
                thumbnailUrl = thumbnailUrl,
                isDrmProtected = manifest.isDrmProtected,
                bitrateBps = variant.bandwidth,
                sourcePageUrl = pageUrl,
            )
        }
    }

    private data class ResolvedSegments(val segmentUrls: List<String>, val initUrl: String?)

    /** One Period's collected variants + its ranking key (B12). */
    private data class PeriodOutcome(
        val variants: List<DashVariant>,
        val audioRepId: String?,
        val audioSegments: List<String>,
        val audioInit: String?,
        val durationSec: Long,
        val segmentCount: Int,
    )

    /**
     * B12 (CP-VS-8, P2-VS-5): the length of one Period for
     * main-period ranking — the explicit Period@duration when
     * present, else the longest finite SegmentTimeline run in its
     * video sets, else [Long.MAX_VALUE] when a timeline is
     * unbounded (live, `r="-1"`: effectively endless, so a live
     * main period beats a finite ad), else 0 (unknown — the
     * segment-count tiebreak in [PeriodOutcome] decides, then
     * period order).
     */
    private fun periodLengthSec(period: Element): Long {
        parseIso8601Duration(period.getAttribute("duration")).takeIf { it > 0 }?.let { return it }
        var best = 0L
        for (set in elements(period, "AdaptationSet")) {
            val setMime = set.getAttribute("mimeType").lowercase()
            val setContent = set.getAttribute("contentType").lowercase()
            if (!(setMime.startsWith("video/") || setContent == "video")) continue
            for (rep in elements(set, "Representation")) {
                val template = firstChildElement(rep, "SegmentTemplate")
                    ?: (rep.parentNode as? Element)?.let { firstChildElement(it, "SegmentTemplate") }
                    ?: continue
                val timeline = firstChildElement(template, "SegmentTimeline") ?: continue
                val timescale = template.getAttribute("timescale").toLongOrNull()?.takeIf { it > 0 } ?: 1L
                var sum = 0L
                for (s in elements(timeline, "S")) {
                    val d = s.getAttribute("d").toLongOrNull() ?: continue
                    val r = s.getAttribute("r").toLongOrNull() ?: 0L
                    if (r < 0) return Long.MAX_VALUE
                    sum += d * (r + 1)
                }
                best = maxOf(best, sum / timescale)
            }
        }
        return best
    }

    private fun resolveRepresentationSegments(
        mpdUrl: String,
        rep: Element,
        repBaseUrl: String,
        presentationDurationSec: Long,
    ): ResolvedSegments {
        // SegmentTemplate (on the Representation or its AdaptationSet parent).
        val template = firstChildElement(rep, "SegmentTemplate")
            ?: (rep.parentNode as? Element)?.let { firstChildElement(it, "SegmentTemplate") }
        if (template != null) {
            return resolveSegmentTemplate(mpdUrl, rep, template, repBaseUrl, presentationDurationSec)
        }
        // SegmentList — on the Representation, or its AdaptationSet
        // parent (B12, CP-VS-8 P2-VS-6: mirror the SegmentTemplate
        // fallback directly above; a manifest with SegmentList on
        // the set used to yield zero segments for every rep).
        val segmentList = firstChildElement(rep, "SegmentList")
            ?: (rep.parentNode as? Element)?.let { firstChildElement(it, "SegmentList") }
        if (segmentList != null) {
            val init = firstChildElement(segmentList, "Initialization")
                ?.getAttribute("sourceURL")?.takeIf { it.isNotBlank() }
                ?.let { resolveUrl(mpdUrl, it) }
            val urls = elements(segmentList, "SegmentURL")
                .mapNotNull { it.getAttribute("media").takeIf { m -> m.isNotBlank() } }
                .take(MAX_SEGMENTS_PER_REPRESENTATION)
                .map { resolveUrl(mpdUrl, it) }
            return ResolvedSegments(urls, init)
        }
        return ResolvedSegments(emptyList(), null)
    }

    private fun resolveSegmentTemplate(
        mpdUrl: String,
        rep: Element,
        template: Element,
        repBaseUrl: String,
        presentationDurationSec: Long,
    ): ResolvedSegments {
        val media = template.getAttribute("media").ifBlank { return ResolvedSegments(emptyList(), null) }
        val initTemplate = template.getAttribute("initialization").takeIf { it.isNotBlank() }
        val startNumber = template.getAttribute("startNumber").toLongOrNull() ?: 1L
        val timescale = template.getAttribute("timescale").toLongOrNull()?.takeIf { it > 0 } ?: 1L
        val duration = template.getAttribute("duration").toLongOrNull()
        val repId = rep.getAttribute("id")
        val bandwidth = rep.getAttribute("bandwidth")

        val initUrl = initTemplate?.let {
            resolveUrl(mpdUrl, substituteTemplate(it, repId, bandwidth, startNumber, startNumber * timescale))
        }

        val timeline = firstChildElement(template, "SegmentTimeline")
        val segments = mutableListOf<String>()
        if (timeline != null) {
            var time = 0L
            for (s in elements(timeline, "S")) {
                val t = s.getAttribute("t").toLongOrNull() ?: time
                val d = s.getAttribute("d").toLongOrNull() ?: continue
                val r = s.getAttribute("r").toLongOrNull() ?: 0L
                // B12 (CP-VS-8, P1-VS-3): live/dynamic `r="-1"`
                // ("repeat until the end") used to yield count 0 —
                // zero segments, the manifest parsed to nothing.
                // Bound the run at the remaining MAX_SEGMENTS
                // budget: a stale snapshot, which is what the
                // resolver already does for live HLS.
                val count = if (r < 0) {
                    (MAX_SEGMENTS_PER_REPRESENTATION - segments.size).toLong()
                } else {
                    (r + 1).coerceAtMost(MAX_SEGMENTS_PER_REPRESENTATION - segments.size.toLong())
                }.coerceAtLeast(0)
                var cursor = t
                repeat(count.toInt()) {
                    segments += resolveUrl(
                        mpdUrl,
                        substituteTemplate(media, repId, bandwidth, startNumber + segments.size, cursor),
                    )
                    cursor += d
                }
                // The run's honest end (count may have been capped
                // by the budget); the old `t + d * (r + 1)` went
                // backwards for r = -1.
                time = cursor
                if (segments.size >= MAX_SEGMENTS_PER_REPRESENTATION) break
            }
        } else if (duration != null && duration > 0) {
            // Number-based template: segment count from the presentation
            // duration when the MPD declares it; otherwise a bounded run
            // (core-engine stops on the first 404).
            val segDurationSec = duration.toDouble() / timescale.toDouble()
            val count = if (presentationDurationSec > 0) {
                (presentationDurationSec / segDurationSec).toInt().coerceIn(1, MAX_SEGMENTS_PER_REPRESENTATION)
            } else {
                512 // bounded probe run; core-engine stops on first 404
            }
            repeat(count) { idx ->
                segments += resolveUrl(
                    mpdUrl,
                    substituteTemplate(media, repId, bandwidth, startNumber + idx, (startNumber + idx) * duration),
                )
            }
        }
        return ResolvedSegments(segments, initUrl)
    }

    private fun substituteTemplate(
        template: String,
        representationId: String,
        bandwidth: String,
        number: Long,
        time: Long,
    ): String {
        var out = template
        out = out.replace("\$RepresentationID\$", representationId)
        out = out.replace("\$Bandwidth\$", bandwidth)
        out = out.replace(Regex("\\\$Number(%0\\d+d)?\\\$")) { m ->
            val fmt = m.groupValues[1]
            if (fmt.isNotBlank()) number.toString().padStart(fmt.drop(1).dropLast(1).toIntOrNull() ?: 0, '0')
            else number.toString()
        }
        out = out.replace(Regex("\\\$Time(%0\\d+d)?\\\$")) { m ->
            val fmt = m.groupValues[1]
            if (fmt.isNotBlank()) time.toString().padStart(fmt.drop(1).dropLast(1).toIntOrNull() ?: 0, '0')
            else time.toString()
        }
        return out
    }

    /** B12: shared with [VsRegistry] for WS DASH synthesis labels. */
    internal fun qualityLabelFor(height: Int, bandwidth: Long): String = when {
        height >= 2160 -> "4K"
        height >= 1440 -> "2K"
        height >= 1080 -> "1080P"
        height >= 720 -> "720P"
        height >= 540 -> "540P"
        height >= 480 -> "480P"
        height >= 360 -> "360P"
        height > 0 -> "${height}P"
        bandwidth >= 5_000_000L -> "1080P"
        bandwidth >= 2_500_000L -> "720P"
        bandwidth >= 1_000_000L -> "480P"
        bandwidth > 0L -> "360P"
        else -> "DASH"
    }

    private fun parseIso8601Duration(raw: String?): Long {
        if (raw.isNullOrBlank()) return -1L
        // PT[H]H[M]M[S]S — the only form MPD mediaPresentationDuration uses.
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?""").matchEntire(raw.trim()) ?: return -1L
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLongOrNull() ?: 0L
        val sec = m.groupValues[3].toDoubleOrNull() ?: 0.0
        return (h * 3600 + min * 60 + sec).toLong()
    }

    private fun hasDescendantTag(root: Element, tag: String): Boolean {
        return root.getElementsByTagName(tag).length > 0
    }

    private fun elements(parent: Element, tag: String): List<Element> {
        val out = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && (node as Element).tagName.equals(tag, ignoreCase = true)) {
                out += node
            }
        }
        return out
    }

    private fun firstChildElement(parent: Element, tag: String): Element? = elements(parent, tag).firstOrNull()

    private fun childText(parent: Element, tag: String): String? {
        val el = firstChildElement(parent, tag) ?: return null
        return el.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun resolveUrl(baseUrl: String, relative: String): String {
        if (relative.startsWith("http://") || relative.startsWith("https://")) return relative
        return runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)
    }
}
