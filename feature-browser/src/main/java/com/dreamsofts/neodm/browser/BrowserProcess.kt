package com.dreamsofts.neodm.browser

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * The `:browser` process (Phase 4.1, FR-402, contracts §1.2): the
 * browser runs in its own process, started lazily only when the user
 * opens the browser. Browser-process death never kills a download
 * (the engine lives in the main process).
 *
 * Spec 015 decision: the browser itself runs in the MAIN process
 * (the WebView lives there, as the GeckoView host did). This process
 * hosts only the `BrowserService` (AIDL) and the placeholder
 * `BrowserActivity` (the expired-link tap target). NO WebView is
 * created here, so no `WebView.setDataDirectorySuffix` is needed —
 * if a WebView is ever created in `:browser`, the suffix MUST be set
 * first (a second process using WebView without one corrupts the
 * profile data).
 */
object BrowserProcess {
    /** The process suffix (manifest `android:process=":browser"`). */
    const val PROCESS_SUFFIX: String = ":browser"

    fun isBrowserProcess(): Boolean =
        Application.getProcessName().endsWith(PROCESS_SUFFIX)
}

/**
 * The bound service hosted in the `:browser` process (Phase 4.1,
 * FR-402, contracts §1.2–§1.3). Browser↔engine communication is
 * bound-service IPC (AIDL) only — the engine never opens WebView's
 * data dir or `browser.db`, and cookies cross as strings. This is the
 * first AIDL in the project: the Android library plugin compiles AIDL
 * by default; if AIDL ever fails, report it — never silently switch
 * transports (contracts §1.3 pins AIDL).
 *
 * The service surface is minimal on purpose: liveness + "open this
 * URL in the browser". Engine→browser events and the cookie handoff
 * ride `BrowserBridge` / `CaptureSink` (4.2) in the app process; the
 * 4.4 refresh flow and the 4.6 UI extend this interface, they do not
 * replace it.
 */
class BrowserService : Service() {

    private val binder = object : IBrowserService.Stub() {
        override fun openUrl(url: String) {
            val intent = Intent(this@BrowserService, BrowserActivity::class.java)
                .putExtra(BrowserActivity.EXTRA_URL, url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        }

        override fun isAlive(): Boolean = true
    }

    override fun onCreate() {
        super.onCreate()
    }

    override fun onBind(intent: Intent): IBinder = binder
}
