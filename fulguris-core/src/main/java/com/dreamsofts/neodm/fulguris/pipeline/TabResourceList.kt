package com.dreamsofts.neodm.fulguris.pipeline

import android.webkit.WebResourceResponse

/**
 * One intercepted request, as recorded for the sniffer / Grabber
 * (spec 025 Batch B, §2 step 14 — 1DM's `i.m70` resource record,
 * stored per-tab in `LightningView.resourceList`).
 *
 * 1DM's record carries the URL, the type hint, the rule context and
 * the response. This is the same shape, in our own words, and it is
 * the STABLE shape Batch F's sniffer/Grabber reads: later batches
 * extend it (size, MIME, duration) but do not rename or remove these
 * fields.
 *
 * [response] is the response the pipeline returned for this request
 * (the block response for a blocked request, null when the request
 * passed through to the WebView). It is a reference to the same
 * object the WebView consumed — read-only here.
 */
data class InterceptedResource(
    /** The request URL after localhost processing (§2 step 5). */
    val url: String,
    /** The request method ("GET", "POST", …). */
    val method: String,
    /** The page that issued the request (the §2 `pageUrl`). */
    val pageUrl: String,
    /** The §2 step 11 type hint (or the extension hint when ad-block is off). */
    val typeHint: ResourceTypeHint,
    /** True when this is an iframe/subdocument load (§2 step 9). */
    val isSubdocument: Boolean,
    /** True when this is the page's own main-frame document. */
    val isMainFrame: Boolean,
    /** True when the ad-block engine blocked this request. */
    val blocked: Boolean,
    /** The rule that blocked it (e.g. "hostname-list"), null when allowed. */
    val rule: String?,
    /** The response the pipeline returned, if any. */
    val response: WebResourceResponse?,
)

/**
 * The per-tab intercepted-resource list (spec 025 Batch B, §2 steps
 * 6/14 — 1DM's `LightningView.resourceList` + `resourceListLast`).
 *
 * The tab owns one instance ([WebPageTab.resourceList]); the §2
 * pipeline writes it, Batch F's sniffer/Grabber reads it. `clear`
 * snapshots the old list into [lastResources] first
 * (`clearResourceList(true)`); [restoreFromLastAfterDownloadConfirm]
 * restores the snapshot after a download is confirmed, so the entry
 * is not lost when the intercept consumes it (§6).
 *
 * `shouldInterceptRequest` runs on several threads at once for one
 * tab, so every mutation is synchronised.
 */
class TabResourceList {

    private val resourcesInternal = mutableListOf<InterceptedResource>()
    private val lastResourcesInternal = mutableListOf<InterceptedResource>()

    /** The current page's resources, oldest first. A snapshot copy. */
    val resources: List<InterceptedResource>
        @Synchronized get() = resourcesInternal.toList()

    /** The previous page's resources (the last snapshot). A snapshot copy. */
    val lastResources: List<InterceptedResource>
        @Synchronized get() = lastResourcesInternal.toList()

    /** Record one intercepted response (§2 step 14). */
    @Synchronized
    fun addResource(record: InterceptedResource) {
        resourcesInternal.add(record)
    }

    /**
     * Clear the list. When [snapshot] is true (the §2 step 6 main-frame
     * case) the old list is saved into [lastResources] first.
     */
    @Synchronized
    fun clear(snapshot: Boolean) {
        if (snapshot) {
            lastResourcesInternal.clear()
            lastResourcesInternal.addAll(resourcesInternal)
        }
        resourcesInternal.clear()
    }

    /**
     * Restore the snapshot into the current list after a download is
     * confirmed (§6). The downloaded [record] is kept: it is added
     * when the snapshot does not already contain it.
     */
    @Synchronized
    fun restoreFromLastAfterDownloadConfirm(record: InterceptedResource) {
        resourcesInternal.clear()
        resourcesInternal.addAll(lastResourcesInternal)
        if (resourcesInternal.none { it.url == record.url && it.method == record.method }) {
            resourcesInternal.add(record)
        }
    }

    /**
     * The guarded restore (spec 025 §9.1, gap fix 2026-12-03,
     * Gap 9): restores the snapshot after a download is confirmed,
     * but ONLY when the download's own navigation cleared the list
     * — the current list holds at most the download record (or
     * nothing) and a snapshot exists. That is the state a download
     * tap leaves: the main-frame navigation attempt snapshots the
     * page's resources and clears the list, the download record is
     * the only entry (or nothing was recorded), and the restore
     * brings the page's resources back with the download record
     * kept. When the page's resources are still live (an overlay /
     * SW / refresh capture with no navigation), there is nothing to
     * restore — an unconditional restore would WIPE the live list
     * and replace it with the previous page's snapshot, so the list
     * is left alone. Returns true when the snapshot was restored.
     */
    @Synchronized
    fun restoreAfterDownloadConfirmIfCleared(record: InterceptedResource): Boolean {
        val cleared = lastResourcesInternal.isNotEmpty() &&
            (resourcesInternal.isEmpty() ||
                (resourcesInternal.size == 1 && resourcesInternal[0].url == record.url))
        if (!cleared) return false
        restoreFromLastAfterDownloadConfirm(record)
        return true
    }
}
