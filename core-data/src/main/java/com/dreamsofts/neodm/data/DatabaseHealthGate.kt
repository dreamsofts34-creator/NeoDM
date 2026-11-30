package com.dreamsofts.neodm.data

import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout

/**
 * Startup database health gate (Phase 2.3, contract §7, FR-012,
 * research Decisions 4–5).
 *
 * Runs `PRAGMA quick_check` (not full `integrity_check` — the skipped
 * UNIQUE/NOT-NULL/index checks are already covered by Room's schema
 * validation and [DownloadValidation] at write time, and speed is the
 * point of the bound) on the IO dispatcher under a 2 s timeout, reading
 * only the first row: `ok` → [DatabaseHealth.Healthy]; any other first
 * row (kept, truncated to 200 chars) or an empty cursor → [DatabaseHealth.Corrupt];
 * timeout → [DatabaseHealth.CheckTimedOut] (treated as failed, never
 * retried, never blocks startup). An open failure
 * (`SQLiteDatabaseCorruptException`, `SQLiteException`,
 * `IllegalStateException` on first access) → [DatabaseHealth.Corrupt].
 *
 * The gate never deletes the database file and never attempts a rebuild
 * (FR-012 option A: detect + fail safe only; rebuild-from-journal-
 * snapshot is Phase 2.12). `fallbackToDestructiveMigration` is never
 * added anywhere.
 */
sealed interface DatabaseHealth {
    object Healthy : DatabaseHealth
    data class Corrupt(val reason: String) : DatabaseHealth
    object CheckTimedOut : DatabaseHealth
}

class DatabaseHealthGate {
    /**
     * Checks [db] via its open helper's writable database (the check must
     * see the same connection state the engine will write on). An open
     * failure here is itself a [DatabaseHealth.Corrupt] verdict.
     */
    suspend fun check(db: NeoDMDatabase): DatabaseHealth {
        val database = try {
            db.openHelper.writableDatabase
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return DatabaseHealth.Corrupt(
                (e.message ?: e.javaClass.simpleName).take(REASON_MAX_CHARS),
            )
        }
        return checkDatabase(database)
    }

    /**
     * The check itself, over an already-opened database — the seam the
     * unit tests drive with a fault-injecting fake for the timeout /
     * corrupt-row / empty-cursor cases (a real [NeoDMDatabase] cannot
     * produce those on demand).
     *
     * The query is a BLOCKING call: `withTimeout` alone cannot interrupt
     * it (cancellation is only delivered at suspension points, and the
     * blocking call has none — the unit test proved it by returning
     * Healthy after the full 5 s sleep). So the query runs in a detached
     * `async` whose `await` IS a suspension point: the timeout fires at
     * 2 s and returns [DatabaseHealth.CheckTimedOut] promptly, while the
     * abandoned query finishes on its IO thread and its result is
     * discarded. The async body never throws (every failure maps to
     * [DatabaseHealth.Corrupt]), so the detached deferred can never
     * deliver an uncaught exception.
     */
    internal suspend fun checkDatabase(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
    ): DatabaseHealth {
        val deferred = CoroutineScope(SupervisorJob() + Dispatchers.IO).async {
            try {
                database.query(SimpleSQLiteQuery("PRAGMA quick_check")).use { cursor ->
                    if (!cursor.moveToFirst()) {
                        DatabaseHealth.Corrupt("quick_check returned no rows")
                    } else {
                        val first = cursor.getString(0) ?: ""
                        if (first == "ok") DatabaseHealth.Healthy
                        else DatabaseHealth.Corrupt(first.take(REASON_MAX_CHARS))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DatabaseHealth.Corrupt((e.message ?: e.javaClass.simpleName).take(REASON_MAX_CHARS))
            }
        }
        return try {
            withTimeout(CHECK_TIMEOUT_MS) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            deferred.cancel()
            DatabaseHealth.CheckTimedOut
        } catch (e: CancellationException) {
            deferred.cancel()
            throw e
        }
    }

    companion object {
        /** Startup integrity-check bound (research Decision 4): 2 s. */
        const val CHECK_TIMEOUT_MS: Long = 2_000L
        const val REASON_MAX_CHARS: Int = 200
    }
}
