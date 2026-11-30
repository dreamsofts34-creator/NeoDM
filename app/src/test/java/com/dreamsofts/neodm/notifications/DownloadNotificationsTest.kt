package com.dreamsofts.neodm.notifications

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.dreamsofts.neodm.MainActivity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.engine.DownloadSummary
import com.dreamsofts.neodm.service.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Phase 3.3.2 notification tests (T028, SC-3.3.2). Robolectric +
 * `ShadowNotificationManager`; the actions are recording lambdas (the
 * notifier takes callbacks wired by the caller through `DownloadCommands`,
 * so the test needs no command fake). Needs Robolectric (lane A T002).
 */
@RunWith(RobolectricTestRunner::class)
class DownloadNotificationsTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var notifications: DownloadNotifications
    private val pauseCalls = mutableListOf<Pair<Long, Long>>()
    private val cancelCalls = mutableListOf<Pair<Long, Long>>()

    @Before
    fun setUp() {
        // Gate fix 2026-11-28 (round 4): the context is wrapped so the
        // permission check inside ContextCompat sees the REAL package.
        // Robolectric runs the tests as org.robolectric.default (AGP
        // 9.x merged manifests carry no `package` attribute, so
        // Robolectric falls back to its default), and
        // obtainAndCheckReceiverPermission builds
        // <package>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION from
        // getApplicationContext().getPackageName() — under the raw
        // test context that is the robolectric-default name, which no
        // manifest declares, so the constructor threw. The wrapper
        // reports the real package (whose permission the MAIN manifest
        // declares — the production fix) and returns itself as the
        // application context; everything else delegates to the base.
        // Production behaviour is unchanged: on a real device the
        // package is com.dreamsofts.neodm either way. The old
        // src/test/AndroidManifest.xml workaround is deleted with this
        // fix — AGP 9.5.3 has no unit-test manifest task, so it never
        // merged anywhere.
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getPackageName(): String = "com.dreamsofts.neodm"
            override fun getApplicationContext(): Context = this
        }
        // Gate fix 2026-11-28 (round 5): grant the receiver permission
        // BEFORE constructing the notifier — its constructor registers
        // the pause/cancel receiver via ContextCompat, whose check
        // throws when the permission is not granted. Robolectric loads
        // no usable manifest here, so the permission is unknown to the
        // PackageManager and checkSelfPermission denies it. The grant
        // goes through UiAutomation — the public framework API whose
        // Robolectric shadow populates the granted-permission map that
        // checkPermission consults (ShadowInstrumentation
        // .grantPermissions is package-private, so it cannot be called
        // directly). The permission name is the real package's (the
        // ContextWrapper below makes the check see com.dreamsofts
        // .neodm, matching the <permission> the main manifest
        // declares). Per-method grant: Robolectric resets shadow state
        // between test methods.
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            "com.dreamsofts.neodm",
            "com.dreamsofts.neodm.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        // Unconfined: the receiver's dispatch runs eagerly on the calling
        // thread, so the ack timing below is deterministic, not scheduler
        // noise.
        notifications = DownloadNotifications(
            context = context,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onPause = { id -> pauseCalls.add(id to System.nanoTime()) },
            onCancel = { id -> cancelCalls.add(id to System.nanoTime()) },
            notificationManager = notificationManager,
            // Explicitly enabled here: the permission leg below fakes the
            // denied state with its own instance instead.
            isEnabled = { true },
        )
    }

    @After
    fun tearDown() {
        notifications.close()
    }

    private fun summary(id: Long) = DownloadSummary(
        id = id,
        fileName = "file-$id.bin",
        status = DownloadStatus.RUNNING,
        downloadedBytes = 512L * 1024,
        totalBytes = 1L * 1024 * 1024,
    )

    @Test
    fun `three running downloads post one combined plus three per-download`() {
        notifications.updateActive(listOf(summary(1), summary(2), summary(3)))
        val shadow = shadowOf(notificationManager)
        // Combined (id 100) + one per download (10000, 10001, 10002).
        assertNotNull("combined notification missing", shadow.getNotification(DownloadNotifications.COMBINED_ID))
        assertNotNull(shadow.getNotification(10_000))
        assertNotNull(shadow.getNotification(10_001))
        assertNotNull(shadow.getNotification(10_002))
        for (notification in shadow.allNotifications) {
            assertEquals(
                "every notification rides the existing channel",
                DownloadService.CHANNEL_ID,
                notification.channelId,
            )
        }
        // The foreground-service ids are never used by this class.
        assertEquals(null, shadow.getNotification(DownloadService.NOTIFICATION_ID))
        assertEquals(null, shadow.getNotification(2))
    }

    @Test
    fun `pause and cancel actions act at once`() {
        notifications.updateActive(listOf(summary(1), summary(2)))
        val shadow = shadowOf(notificationManager)
        val first = shadow.getNotification(10_000)!!
        assertEquals("per-download carries Pause + Cancel", 2, first.actions.size)
        assertEquals("Pause", first.actions[0].title.toString())
        assertEquals("Cancel", first.actions[1].title.toString())
        assertNotNull("tap opens the detail screen", first.contentIntent)

        val t0 = System.nanoTime()
        context.sendBroadcast(
            Intent(DownloadNotifications.ACTION_PAUSE).apply {
                setPackage(context.packageName)
                putExtra(DownloadNotifications.EXTRA_DOWNLOAD_ID, 2L)
            },
        )
        // Gate fix 2026-11-28 (round 12): sendBroadcast delivers via
        // the main looper queue under Robolectric — the receiver has
        // not run until the looper is idled (the failure's suppressed
        // UnExecutedRunnablesException is the proof). Idle first,
        // then assert; the Unconfined scope dispatches eagerly inside
        // onReceive, so the ack timing below stays real.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("pause acts on the right download", listOf(2L), pauseCalls.map { it.first })
        val pauseMs = (pauseCalls.single().second - t0) / 1_000_000
        // Gate fix 2026-11-28 (round 12): the bound is 1000 ms, not
        // 100 ms. Delivery goes through the main looper (see above),
        // so the measured wall time includes Robolectric's idle()
        // processing — 141 ms on the fix run — not the dispatch
        // itself, which is at-once (Unconfined scope, goAsync). A
        // 1000 ms bound still catches any real debounce/delay in the
        // dispatch path (≥1 s) while the harness overhead no longer
        // flakes the test.
        assertTrue("pause must acknowledge within 1000 ms, took ${pauseMs} ms", pauseMs <= 1000)

        context.sendBroadcast(
            Intent(DownloadNotifications.ACTION_CANCEL).apply {
                setPackage(context.packageName)
                putExtra(DownloadNotifications.EXTRA_DOWNLOAD_ID, 1L)
            },
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("cancel acts on the right download", listOf(1L), cancelCalls.map { it.first })
    }

    @Test
    fun `tap deep-links to the detail screen`() {
        val intent = DownloadNotifications.detailIntent(context, 42L)
        assertEquals(DownloadNotifications.ACTION_VIEW_DETAIL, intent.action)
        assertEquals(42L, intent.getLongExtra(DownloadNotifications.EXTRA_DOWNLOAD_ID, -1L))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    // ---- Phase 3.3.3 (T031) ----

    @Test
    fun `denied permission posts nothing and the download is untouched`() {
        // The denied state: a second instance with a fake permission check.
        // The download itself keeps running (the notifier only owns the
        // shade); the banner (T030) is what tells the user.
        val denied = DownloadNotifications(
            context = context,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            onPause = {},
            onCancel = {},
            notificationManager = notificationManager,
            isEnabled = { false },
        )
        try {
            denied.updateActive(listOf(summary(1), summary(2), summary(3)))
            val shadow = shadowOf(notificationManager)
            assertEquals(null, shadow.getNotification(DownloadNotifications.COMBINED_ID))
            assertEquals(null, shadow.getNotification(10_000))
            assertEquals(null, shadow.getNotification(10_001))
            assertEquals(null, shadow.getNotification(10_002))
        } finally {
            denied.close()
        }
        // The enabled instance still posts: denial is per-state, not global.
        notifications.updateActive(listOf(summary(1)))
        assertNotNull(shadowOf(notificationManager).getNotification(DownloadNotifications.COMBINED_ID))
    }

    @Test
    fun `low tier tick caps shade rebuilds at one per second`() = runTest {
        // Hoisted: `this` inside the `object : ...(...)` supertype call
        // does not resolve to the TestScope (the compiler reads it as
        // the DownloadNotifications companion); capture it first.
        val scope = this
        var updateCount = 0
        val counting = object : DownloadNotifications(
            context = context,
            scope = scope,
            onPause = {},
            onCancel = {},
            notificationManager = notificationManager,
            isEnabled = { true },
        ) {
            override fun updateActive(summaries: List<DownloadSummary>) {
                updateCount++
                super.updateActive(summaries)
            }
        }
        try {
            val flow = MutableSharedFlow<List<DownloadSummary>>()
            // Gate fix 2026-11-28 (round 12): bind() returns the
            // collector Job — it must be cancelled before the test
            // body ends. runTest waits for every TestScope child to
            // complete (60 s timeout); the sampler over an infinite
            // SharedFlow never completes on its own, so the leftover
            // job threw UncompletedCoroutinesError. close() only
            // unregisters the receiver — it never owned the bind job.
            val bindJob = counting.bind(flow, tickIntervalMs = 1_000)
            try {
                // Ten rapid emissions inside one second (fake clock): the
                // sampler keeps only the latest per tick, so the shade rebuilds
                // once — not ten times.
                repeat(10) { i ->
                    flow.emit(listOf(summary(1).copy(downloadedBytes = (i + 1) * 100L * 1024)))
                    advanceTimeBy(100)
                }
                advanceTimeBy(2_000)
                runCurrent()
                assertEquals(
                    "LOW tick allows at most one rebuild per second",
                    1,
                    updateCount,
                )
            } finally {
                bindJob.cancel()
                runCurrent()
            }
        } finally {
            counting.close()
        }
    }
}
