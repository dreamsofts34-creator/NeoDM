package com.dreamsofts.neodm.neo

import android.os.Looper
import android.webkit.PermissionRequest
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.fulguris.DomainSettings
import com.neodm.ui.model.NeoState
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Edge-state tests (spec 022, R2-3) for the real browser host's
 * permission-denied path — no WebView needed: the permission
 * request is driven straight into [FulgurisBrowserHost], and the
 * stored grant is read back from its [BrowserPrefsStore].
 *
 * Regression test for R2-3 P-1 (E-4): a remembered "Never allow"
 * must persist as DENY (Chrome persists the denial) — before the
 * fix, the host's deny path answered the page and returned before
 * persisting anything, so the site re-prompted on every visit and
 * the stored-DENY auto-deny could never fire.
 *
 * The test polls the store (looper idle + real-time delay) until
 * the grant lands: the decision is synchronous but the persist is
 * async twice over (hostScope/Main launch + DataStore IO), so a
 * single read after the call races the write.
 */
@RunWith(RobolectricTestRunner::class)
class FulgurisBrowserHostEdgeStateTest {

    /**
     * Waits (real time) until the host's async init + restore finish
     * (same pattern as FulgurisBrowserHandoffTest.awaitReady).
     * `idleFor` alone is not enough: it fast-forwards the looper's
     * virtual clock, but the host's init reads DataStores on a real
     * background thread, which needs real milliseconds to answer.
     * Pumps the looper between sleeps so the Main-posted resumes run.
     */
    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    @Test
    fun `neverAllow camera is persisted as DENY`() {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        // FLAKY-FIX (spec 022 follow-up): the host's init (site-settings
        // cache load from DataStore, on Main) is async. Driving the
        // permission request before it lands races the store's first
        // read (RunOnce init) against the persist edit, and under load
        // the poll's `data.first()` can stall past its timeout. Wait
        // for the host to be ready first — tabsReady is set only after
        // loadAll completes, so the DataStore is warm and the poll
        // below waits only on the persist itself.
        awaitReady(host)
        assertTrue("host must finish init before the request is driven", host.tabsReady)

        var decision: Boolean? = null
        host.onWebRtcPermissionRequest(
            "https://example.com",
            arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE),
        ) { granted -> decision = granted }

        host.answerPermissionRequest(allow = false, remember = true)

        assertEquals(false, decision)
        // The decision above is synchronous, but the persist is async
        // twice over: the write is launched on hostScope (Main) and
        // the DataStore edit itself runs on IO. A single looper idle
        // is not enough — poll until the grant lands (or time out).
        // Poll for the grant specifically being DENY, not just
        // non-null: any other stored value must not end the wait.
        val stored = runBlocking {
            withTimeout(5_000) {
                var grant: PermissionGrant? = null
                while (grant != PermissionGrant.DENY) {
                    shadowOf(Looper.getMainLooper()).idle()
                    grant = host.prefsStore.get("https://example.com", SitePermission.CAMERA)
                    if (grant != PermissionGrant.DENY) delay(50)
                }
                grant
            }
        }
        assertEquals(PermissionGrant.DENY, stored)
    }

    /**
     * The host's production [DomainSettings] — the private
     * `NeoDomainSettings` field, reached via reflection (same
     * pattern as `FulgurisBrowserHandoffTest`'s `serviceWorkerBridge`
     * read). There is no public accessor; the field is the exact
     * object the production `JsBridge` reads per navigation.
     */
    private fun hostDomainSettings(host: FulgurisBrowserHost): DomainSettings {
        val field = FulgurisBrowserHost::class.java.getDeclaredField("domainSettings")
        field.isAccessible = true
        return field.get(host) as DomainSettings
    }

    @Test
    fun `stored ajax override mode reaches the production host domain settings`() {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        awaitReady(host)
        assertTrue("host must finish init before the mode is driven", host.tabsReady)

        // Spec 025 relay activation (§3.1): the production host
        // override — a site stored with mode 4 yields 4 from the
        // PRODUCTION `NeoDomainSettings` (not the `DomainSettings`
        // seam fake); an unset site yields the default 1, and a
        // subdomain inherits the parent row. Driven through the
        // site-info sheet's production path
        // (`onSiteSettingsChanged`), which refreshes the host's
        // in-memory cache synchronously.
        state.onSiteSettingsChanged?.invoke("ajax-mode.example", SiteSettings(ajaxOverrideMode = 4))
        val domainSettings = hostDomainSettings(host)
        assertEquals(4, domainSettings.getAjaxOverrideMode("ajax-mode.example"))
        assertEquals(4, domainSettings.getAjaxOverrideMode("sub.ajax-mode.example"))
        assertEquals(1, domainSettings.getAjaxOverrideMode("unset.example"))
    }
}
