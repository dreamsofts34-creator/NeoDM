package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadStatus
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-download schedule runner tests (spec 025 G2, §11).
 *
 * Plain-JVM tests (runBlocking; `:app` has no coroutines-test): the
 * runner is driven with fakes for the schedules, the engine seams,
 * the alarm source, and the network, so no engine, alarm, or network
 * runs here.
 */
class DownloadScheduleRunnerTest {

    private val zone: ZoneId = ZoneId.systemDefault()

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(2025, 6, 2, hour, minute)
            .atZone(zone).toInstant().toEpochMilli()

    private fun schedule(
        downloadId: Long,
        enabled: Boolean = true,
        startMinutes: Int? = 120, // 02:00
        stopMinutes: Int? = 300, // 05:00
        wifi: Boolean = false,
        speedLimitEnabled: Boolean = false,
        downLimit: Long? = null,
        alarmClock: Boolean = false,
    ) = DownloadScheduleEntity(
        downloadId = downloadId,
        enabled = enabled,
        startMinutes = startMinutes,
        stopMinutes = stopMinutes,
        wifi = wifi,
        speedLimitEnabled = speedLimitEnabled,
        downLimit = downLimit,
        alarmClock = alarmClock,
        updatedAt = 1_700_000_000_000L,
    )

    private class FakeAlarmSource(var granted: Boolean) : AlarmSource {
        val exactTriggers = mutableListOf<Long>()
        var cancels = 0
        override fun canScheduleExactAlarms(): Boolean = granted
        override fun setExact(triggerAtMs: Long) {
            exactTriggers.add(triggerAtMs)
        }

        override fun cancel() {
            cancels++
        }
    }

    private class Harness(
        var schedules: List<DownloadScheduleEntity>,
        var statuses: MutableMap<Long, DownloadStatus>,
        var caps: MutableMap<Long, Long?> = mutableMapOf(),
        var wifi: Boolean = true,
        alarms: FakeAlarmSource = FakeAlarmSource(granted = true),
    ) {
        val resumed = mutableListOf<List<Long>>()
        val paused = mutableListOf<List<Long>>()
        val appliedLimits = mutableListOf<Pair<Long, Long?>>()
        val alarmSource = alarms

        fun runner() = DownloadScheduleRunner(
            schedules = { schedules },
            allDownloadIds = { statuses.keys.toList() },
            downloadStatus = { statuses[it] },
            currentSpeedLimit = { caps[it] },
            resumeDownloads = { resumed.add(it) },
            pauseDownloads = { paused.add(it) },
            applySpeedLimit = { id, limit -> appliedLimits.add(id to limit) },
            isWifi = { wifi },
            alarmSource = alarmSource,
        )
    }

    @Test
    fun `window open resumes a queued row and applies the schedule limit`() = runBlocking {
        val h = Harness(
            schedules = listOf(schedule(7, speedLimitEnabled = true, downLimit = 512_000L)),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
        )
        h.runner().evaluate(at(3, 0))
        assertEquals(listOf(listOf(7L)), h.resumed)
        assertEquals(listOf(7L to 512_000L), h.appliedLimits)
        assertTrue(h.paused.isEmpty())
    }

    @Test
    fun `window close pauses a running row and restores its own cap`() = runBlocking {
        val h = Harness(
            schedules = listOf(schedule(7, speedLimitEnabled = true, downLimit = 512_000L)),
            statuses = mutableMapOf(7L to DownloadStatus.RUNNING),
            caps = mutableMapOf(7L to 1_000_000L),
        )
        val r = h.runner()
        r.evaluate(at(3, 0)) // open: schedule limit applied
        assertEquals(listOf(7L to 512_000L), h.appliedLimits)
        r.evaluate(at(6, 0)) // close: own cap restored, row paused
        assertEquals(listOf(7L to 1_000_000L), h.appliedLimits.drop(1))
        assertEquals(listOf(listOf(7L)), h.paused)
    }

    @Test
    fun `a row the scheduler paused resumes at the next window`() = runBlocking {
        val h = Harness(
            schedules = listOf(schedule(7)),
            statuses = mutableMapOf(7L to DownloadStatus.RUNNING),
        )
        val r = h.runner()
        r.evaluate(at(3, 0))
        r.evaluate(at(6, 0)) // close: scheduler pauses it
        assertEquals(listOf(listOf(7L)), h.paused)
        h.statuses[7L] = DownloadStatus.PAUSED
        r.evaluate(at(2, 0) + 24 * 60 * 60_000L) // next day's window
        assertEquals(listOf(listOf(7L)), h.resumed)
    }

    @Test
    fun `a row the user paused stays paused inside its window`() = runBlocking {
        val h = Harness(
            schedules = listOf(schedule(7)),
            statuses = mutableMapOf(7L to DownloadStatus.PAUSED),
        )
        h.runner().evaluate(at(3, 0))
        assertTrue("the scheduler must not restart a user-paused row", h.resumed.isEmpty())
    }

    @Test
    fun `wifi-only schedule does not start on mobile data`() = runBlocking {
        val h = Harness(
            schedules = listOf(schedule(7, wifi = true)),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
            wifi = false,
        )
        h.runner().evaluate(at(3, 0))
        assertTrue(h.resumed.isEmpty())
        h.wifi = true
        h.runner().evaluate(at(3, 30))
        assertEquals(listOf(listOf(7L)), h.resumed)
    }

    @Test
    fun `global schedule applies when the download has no own row`() = runBlocking {
        val h = Harness(
            schedules = listOf(schedule(DownloadScheduleEntity.GLOBAL_SCHEDULE_ID)),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
        )
        h.runner().evaluate(at(3, 0))
        assertEquals(listOf(listOf(7L)), h.resumed)
    }

    @Test
    fun `disabled own row means off even when the global row is on`() = runBlocking {
        val h = Harness(
            schedules = listOf(
                schedule(DownloadScheduleEntity.GLOBAL_SCHEDULE_ID),
                schedule(7, enabled = false),
            ),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
        )
        h.runner().evaluate(at(3, 0))
        assertTrue(h.resumed.isEmpty())
    }

    @Test
    fun `alarm clock arms the next window start only with the grant`() = runBlocking {
        val granted = Harness(
            schedules = listOf(schedule(7, alarmClock = true)),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
            alarms = FakeAlarmSource(granted = true),
        )
        granted.runner().evaluate(at(3, 0))
        assertEquals(listOf(at(2, 0) + 24 * 60 * 60_000L), granted.alarmSource.exactTriggers)

        val denied = Harness(
            schedules = listOf(schedule(7, alarmClock = true)),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
            alarms = FakeAlarmSource(granted = false),
        )
        denied.runner().evaluate(at(3, 0))
        assertTrue(denied.alarmSource.exactTriggers.isEmpty())
        assertFalse("the window still runs without the grant", denied.resumed.isEmpty())
    }

    @Test
    fun `a download without any schedule is untouched`() = runBlocking {
        val h = Harness(
            schedules = emptyList(),
            statuses = mutableMapOf(7L to DownloadStatus.QUEUED),
        )
        h.runner().evaluate(at(3, 0))
        assertTrue(h.resumed.isEmpty())
        assertTrue(h.appliedLimits.isEmpty())
    }
}
