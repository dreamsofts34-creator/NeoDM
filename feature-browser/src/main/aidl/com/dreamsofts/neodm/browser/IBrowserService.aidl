package com.dreamsofts.neodm.browser;

/**
 * Browser IPC (Phase 4.1, FR-402, contracts §1.2–§1.3). The bound
 * service hosted in the `:browser` process. Minimal by design:
 * liveness + "open this URL in the browser". Cookies cross as strings
 * over IPC; the engine never opens WebView's data dir or `browser.db`.
 * The 4.4 refresh flow and the 4.6 UI extend this interface — they do
 * not replace it, and the transport stays AIDL.
 */
interface IBrowserService {
    /** Opens a URL in the browser (starts the browser UI host with it). */
    void openUrl(in String url);

    /** Liveness probe: true while the `:browser` process is up. */
    boolean isAlive();
}
