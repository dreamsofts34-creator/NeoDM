package com.dreamsofts.neodm.neo

import androidx.compose.runtime.snapshots.Snapshot
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.dreamsofts.neodm.data.DataStoreEngineSettings
import com.neodm.ui.model.NeoState
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * B20 (CP-BRW-4, P1-BRW-7): the Most Visited toggle must survive
 * a restart — the sync loads the stored value into a fresh state
 * and writes a flip back to the store. Before this fix the toggle
 * was a plain in-memory `var` with no sync entry at all, so it
 * silently came back on at every launch.
 *
 * Real Preferences DataStore on a temp file (no fake), the same
 * pattern as `DataModuleTest` — a second settings instance over
 * the same file is a restart. Polling with `delay`, never a latch
 * on the `runBlocking` thread (B10 lesson).
 *
 * Gate-proven (B20): under Robolectric no Recomposer runs, so
 * snapshot apply notifications are never dispatched and
 * `snapshotFlow` never observes an `apply*` flip — the
 * write-back stays dead until `Snapshot.sendApplyNotifications()`
 * is called by hand. In production the Recomposer dispatches
 * them after every UI event, so this call only replicates what
 * the app does on a phone; the product code is unchanged.
 *
 * CI-fix 2026-12-12 (CI run 48917836822): the sync scopes here
 * are single-threaded (`limitedParallelism(1)`), mirroring
 * production, where `collectNeoSettingsSync` runs in a
 * `LaunchedEffect` on Dispatchers.Main. Its echo-guard state
 * (`lastX` / `xLoaded` plain vars shared by the load and
 * write-back collectors) has no visibility guarantee across
 * threads: on `Dispatchers.Default` the write-back collector
 * could read a stale `mostVisitedLoaded=false` (or stale
 * `lastMostVisited=true`), skip the flip's only snapshotFlow
 * emission, and never write the store — a 10s timeout under
 * CI load after passing locally and in one full CI run.
 */
@RunWith(RobolectricTestRunner::class)
class NeoSettingsSyncTest {

    private class Fixture(dirName: String) {
        val dir = Files.createTempDirectory(dirName).toFile()
        val file = File(dir, "neodm_settings.preferences_pb")
        val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val settings = DataStoreEngineSettings(
            PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { file }),
        )

        fun close() {
            storeScope.cancel()
            runBlocking { storeScope.coroutineContext[Job]?.join() }
            dir.deleteRecursively()
        }
    }

    // 60 s, not 10 s (2026-12-12): every await here crosses real
    // DataStore file IO plus two dispatcher hops. The correctness
    // race is fixed by the single-threaded sync scope above; what
    // remains is throughput variance on a loaded machine — the 10 s
    // budget timed out under a local full-suite run (2,895 tests on
    // 1.5 CPUs) while CI stayed green. The bound still catches a
    // true hang; the assertions are unchanged.
    private suspend fun awaitCondition(timeoutMs: Long = 60_000, check: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!check()) delay(50)
        }
    }

    @Test
    fun `flipping Most Visited off persists and a restarted state loads it off`() = runBlocking {
        val fixture = Fixture("neodm-sync-mostvisited-test")
        try {
            val state = NeoState()
            val syncScope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
            val job = syncScope.collectNeoSettingsSync(state, fixture.settings, NeoSettingsSyncState())
            try {
                // Prove the load arrived first: the backend flip
                // must reach the state, or a UI flip below could be
                // clobbered by a late load (the state starts ON, so
                // awaiting ON would prove nothing).
                fixture.settings.setMostVisitedEnabled(false)
                awaitCondition { !state.mostVisitedEnabled }
                // Flip back on through the same apply* seam the
                // sheet uses, then off again — the map's guard case.
                // Each flip needs its snapshot notifications
                // dispatched by hand (see the class KDoc).
                state.applyMostVisitedEnabled(true)
                Snapshot.sendApplyNotifications()
                awaitCondition { fixture.settings.mostVisitedEnabled.first() }
                state.applyMostVisitedEnabled(false)
                Snapshot.sendApplyNotifications()
                awaitCondition { !fixture.settings.mostVisitedEnabled.first() }
            } finally {
                job.cancel()
                job.join()
                syncScope.cancel()
            }
            // Restart the state: a fresh NeoState + a fresh sync
            // over the same settings instance must load OFF.
            val state2 = NeoState()
            val syncScope2 = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
            val job2 = syncScope2.collectNeoSettingsSync(state2, fixture.settings, NeoSettingsSyncState())
            try {
                awaitCondition { !state2.mostVisitedEnabled }
                assertFalse(state2.mostVisitedEnabled)
            } finally {
                job2.cancel()
                job2.join()
                syncScope2.cancel()
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a stored off value loads into a fresh state on sync start`() = runBlocking {
        val fixture = Fixture("neodm-sync-mostvisited-load-test")
        try {
            // Stored OFF before the sync ever runs.
            fixture.settings.setMostVisitedEnabled(false)
            assertFalse(fixture.settings.mostVisitedEnabled.first())
            // The fresh state starts ON (the UI default); the sync
            // load must turn it OFF — the sheet then shows the
            // persisted value, never the default.
            val state = NeoState()
            assertTrue(state.mostVisitedEnabled)
            val syncScope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
            val job = syncScope.collectNeoSettingsSync(state, fixture.settings, NeoSettingsSyncState())
            try {
                awaitCondition { !state.mostVisitedEnabled }
                assertFalse(state.mostVisitedEnabled)
            } finally {
                job.cancel()
                job.join()
                syncScope.cancel()
            }
        } finally {
            fixture.close()
        }
    }
}
