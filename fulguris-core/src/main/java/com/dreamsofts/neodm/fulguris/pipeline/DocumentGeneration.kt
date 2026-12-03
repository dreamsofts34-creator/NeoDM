package com.dreamsofts.neodm.fulguris.pipeline

import java.util.concurrent.atomic.AtomicLong

/**
 * The user-script API document generation (spec 025 §2 step 10 /
 * §3.5; gap fix 2026-12-03, B2).
 *
 * 1DM's generation identifies the CURRENT document: the
 * RESOURCE_TYPE_HINTS script reports its URLs with the generation
 * it read at document start, and the engine ignores reports from
 * an older document. Until this class landed, NeoDM's generation
 * was a hardcoded -1 (`JsBridge.getDocumentGeneration()` and the
 * pipeline's step 10 both returned -1), so the hints script stayed
 * permanently dormant — it installs, reads -1, and returns.
 *
 * The generation is per tab (one instance per tab, owned by the
 * tab's [com.dreamsofts.neodm.fulguris.view.WebPageClient]): it
 * starts at -1 (no document yet) and [noteNewDocument] bumps it
 * on every new main-frame navigation, so the first document is
 * generation 0, the next 1, and so on. A reload bumps it too — a
 * reload IS a new document (its scripts re-run at document start
 * and must be able to report under the fresh generation).
 *
 * This is the generation SOURCE, not the whole K2 userscript API:
 * Batch K2 still owns `getUserScriptAPI()` (the runner, the
 * per-script host policy, the permission UI — parity row §18).
 * When K2 lands it adopts this counter as its generation (or
 * replaces it); until then the counter is what wakes the hints
 * script up.
 *
 * Thread-safe: the bump happens on the WebView thread (the
 * pipeline's step-6 callback / `onPageStarted`), the reads happen
 * on the WebView's JS-bridge thread and the network threads.
 */
class DocumentGeneration {

    private val generation = AtomicLong(-1L)

    /** The current document's generation (-1 = no document yet). */
    val current: Long get() = generation.get()

    /**
     * A new document started (a main-frame navigation committed):
     * bump the generation and return it. The reported-hints store
     * is cleared by the caller at the same time — a new document's
     * reports replace the old document's.
     */
    fun noteNewDocument(): Long = generation.incrementAndGet()
}
