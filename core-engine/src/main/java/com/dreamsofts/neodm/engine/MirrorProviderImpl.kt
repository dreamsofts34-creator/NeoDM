package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadMirrorDao
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.HealLog

/**
 * The mirror implementor (Phase 3.14, T100, FR-3.14-07).
 *
 * Reads the download's `download_mirrors` rows in try order and
 * returns the first mirror whose probe validators match the
 * primary's recorded validators. A mirror is tried only on a primary
 * failure (404/410 at the terminal path, or the stall ladder's
 * mirror step) — never speculatively, never in parallel with the
 * primary.
 *
 * Validator rule: every validator recorded for the primary that the
 * mirror also reports must agree (strong ETag, Last-Modified, total
 * size). A mirror that disagrees on any compared validator is skipped
 * with a HealLog entry — it is a different file, not a mirror. When
 * neither side recorded any validator the mirror is accepted on a
 * successful probe alone; the publish-time SHA-256 is still the final
 * guard (a wrong file fails the hash, never the user).
 *
 * Mirror URLs are never written to the HealLog (a URL can carry a
 * token); only the skip reason is logged.
 */
class MirrorProviderImpl(
    private val mirrorDao: DownloadMirrorDao,
    private val probeClient: ProbeClient,
    private val healLog: HealLog,
    private val headersFor: suspend (DownloadEntity) -> Map<String, String> = { emptyMap() },
) : MirrorProvider {

    override suspend fun alternateUrl(download: DownloadEntity): String? {
        val mirrors = runCatching { mirrorDao.forDownload(download.id) }.getOrNull()
            ?: return null
        for (mirror in mirrors) {
            val probe = runCatching {
                probeClient.probe(mirror.url, headersFor(download))
            }.getOrNull()
            if (probe == null || probe.failureReason != null) {
                healLog.log("core-engine", "MIRROR", "MIRROR_SKIPPED", "SKIPPED: mirror probe failed")
                continue
            }
            if (!validatorsMatch(download, probe)) {
                healLog.log("core-engine", "MIRROR", "MIRROR_SKIPPED", "SKIPPED: validators mismatch")
                continue
            }
            return mirror.url
        }
        return null
    }

    /**
     * True when every validator the primary recorded and the mirror
     * also reports agrees. A validator the mirror does not report is
     * not a mismatch by itself — it is only compared when present on
     * both sides — except the size: a mirror that reports a different
     * size than the primary recorded is a different file.
     */
    fun validatorsMatch(download: DownloadEntity, probe: ProbeResult): Boolean {
        val primaryEtag = download.etag
        if (primaryEtag != null && probe.etag != null && primaryEtag != probe.etag) return false
        val primaryModified = download.lastModified
        if (primaryModified != null && probe.lastModified != null &&
            primaryModified != probe.lastModified
        ) return false
        val primarySize = download.totalBytes
        if (primarySize != null && probe.totalBytes != null && primarySize != probe.totalBytes) return false
        return true
    }
}
