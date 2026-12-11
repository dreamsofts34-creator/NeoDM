package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.fulguris.view.WebPageTab
import com.dreamsofts.neodm.vsengine.VsInterceptRecord
import com.dreamsofts.neodm.vsengine.VsInterceptRecords

/**
 * VS Engine step 2: adapts the tab's pipeline referer/header store
 * (`:fulguris-core` `RequestContextStore`, fed by `RequestPipeline`
 * steps 16–17 on every intercept) to the `:vs-engine` seam the
 * registry reads. No second store, no duplicated lifetime: the
 * pipeline clears it on a new main-frame navigation (step 6), so a
 * lookup never returns the previous page's Referer.
 *
 * The lookup tries the exact URL, then the fragment-stripped key
 * (the registry dedups by canonical key; the pipeline keys by the
 * full request URL). `isSubdocument` is derived from the cached
 * headers' `Sec-Fetch-Dest` (the pipeline's step-9 primary signal)
 * — GET only, because the pipeline caches headers for GET requests.
 */
class TabInterceptRecords(
    private val tab: WebPageTab,
) : VsInterceptRecords {

    override fun recordFor(url: String): VsInterceptRecord? {
        val store = tab.requestContext
        val refererEntry = store.refererFor(url)
            ?: store.refererFor(url.substringBefore('#'))
        val headers = store.headersFor(url)
            ?: store.headersFor(url.substringBefore('#'))
        if (refererEntry == null && headers == null) return null
        val dest = headers?.entries
            ?.firstOrNull { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }
            ?.value?.trim()?.lowercase()
        return VsInterceptRecord(
            referer = refererEntry?.referer.orEmpty(),
            method = refererEntry?.method ?: "GET",
            headers = headers.orEmpty(),
            isSubdocument = dest in SUBDOCUMENT_DESTINATIONS,
        )
    }

    companion object {
        /** `Sec-Fetch-Dest` values that mean a nested browsing context (iframe/frame). */
        val SUBDOCUMENT_DESTINATIONS: Set<String> = setOf("iframe", "frame", "nested-document")
    }
}
