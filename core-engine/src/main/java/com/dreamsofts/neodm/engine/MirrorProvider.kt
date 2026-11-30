package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity

/**
 * Alternate-URL provider for the stall ladder's mirror step (Phase
 * 2.12, T084, contracts §8.3, data-model.md §2.9, research Decision
 * 2.12-1).
 *
 * The step exists as a hook only: there is no alternate-URL store in
 * the engine, and inventing one here would be a multi-source feature
 * smuggled into a self-heal phase. Until a phase adds mirrors, there
 * is no implementor — the ladder skips the step with a HealLog entry
 * (`MIRROR_SKIPPED`), never faked as a recovery.
 *
 * Declared `fun` so a future implementor can use the lambda syntax
 * `MirrorProvider { download -> ... }`.
 */
fun interface MirrorProvider {
    /** Returns an alternate URL for [download], or null when none is known. */
    suspend fun alternateUrl(download: DownloadEntity): String?
}
