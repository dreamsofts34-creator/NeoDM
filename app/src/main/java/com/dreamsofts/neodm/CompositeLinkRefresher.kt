package com.dreamsofts.neodm

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.RefreshedLink

/**
 * The single bound `LinkRefresher` (Phase 4.4, T054; FR-483, contracts
 * §4.6). The engine's `@BindsOptionalOf` slot allows exactly one
 * binding — this composite is it. Neither implementor binds to the
 * engine directly.
 *
 * Routing, by the row's `sourceType`:
 * - `BROWSER` → the browser implementor ([BrowserLinkRefresher]);
 * - `EXTRACTOR` → the extractor implementor (Phase 5.5, T133);
 * - anything else → the browser implementor when the row carries a
 *   referrer, otherwise null (no refresh possible).
 *
 * Implementors are NULLABLE by design (D-4B-6): the extractor slot
 * stays null until Phase 5 registers it, and the browser slot stays
 * null until lane 4A's `BrowserBridge` (T031) supplies the forwarded
 * listener-event flow the browser implementor suspends on. The composite
 * routes only; it never reinterprets the contract rules, never retries,
 * and never swallows a `CancellationException`.
 */
class CompositeLinkRefresher(
    private val browser: LinkRefresher?,
    private val extractor: LinkRefresher?,
) : LinkRefresher {

    override suspend fun refresh(download: DownloadEntity): RefreshedLink? {
        val implementor = when (download.sourceType) {
            SourceType.BROWSER -> browser
            SourceType.EXTRACTOR -> extractor
            else -> if (download.referrer != null) browser else null
        } ?: return null
        return implementor.refresh(download)
    }
}
