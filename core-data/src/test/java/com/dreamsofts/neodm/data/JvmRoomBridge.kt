package com.dreamsofts.neodm.data

import android.content.ContentValues
import android.database.CharArrayBuffer
import android.database.ContentObserver
import android.database.Cursor
import android.database.DataSetObserver
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import java.util.concurrent.ConcurrentHashMap
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteProgram
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/**
 * Test-only `SupportSQLiteOpenHelper` bridge backed by the JVM bundled
 * SQLite driver (`androidx.sqlite:sqlite-bundled-jvm`), so a REAL Room
 * database — including real transactions — runs on the plain-JVM unit
 * tests (T006a, SC-005a).
 *
 * Why this exists (proven 2026-11-26, three dead ends):
 * 1. The Android `sqlite-bundled` AAR's `libsqliteJni.so` links
 *    `libandroid.so`/`liblog.so` and cannot load on the JVM
 *    (`UnsatisfiedLinkError: no sqliteJni`). The `-jvm` artifact ships
 *    a Linux `libsqliteJni.so` (natives/linux_x64) that does load.
 * 2. A driver-only setup (`setDriver(BundledSQLiteDriver())`) runs
 *    queries but CANNOT run `withTransaction`: Room 2.8.5's
 *    `internalBeginTransaction()` still goes through the legacy
 *    `getOpenHelper()` path, which throws without a configured factory.
 * 3. No `SupportSQLiteOpenHelper.Factory` exists for the bundled
 *    driver (neither artifact ships one), so this file provides one.
 *
 * Architecture mirrors production: Room builds its connection pool
 * FROM this factory (no `setDriver`), so every connection — the pool's
 * and the legacy transaction's — is the same underlying SQLite file
 * through the bundled driver, and `withTransaction` is genuinely
 * atomic (a throw between two writes rolls both back).
 *
 * Two subtleties proven empirically (Room 2.8.5 + sqlite 2.6.2):
 * - Nested BEGIN: the legacy `withTransaction` begins once through
 *   the helper (BEGIN IMMEDIATE) and the pool's `PassthroughConnection`
 *   begins again on the same connection; the bridge therefore counts
 *   transaction depth like android.database.sqlite (only the outermost
 *   BEGIN/COMMIT/ROLLBACK touches SQLite).
 * - Shared connection: in compat mode Room opens the same file twice —
 *   once through this helper and once through the connection pool —
 *   and a plain driver returns a fresh connection per open(). A DAO
 *   write on the pool's connection then auto-commits outside the
 *   legacy transaction, so a rollback cannot undo it (T006a proved
 *   it: the victim shorten persisted). `SharedConnectionDriver`
 *   therefore returns the SAME connection per file name, so the pool
 *   and the legacy transaction share one connection. An entry is
 *   evicted when its connection closes, so reopening a file gets a
 *   fresh connection instead of the closed one (MigrationTest).
 * - One counter for two drivers: Room drives the shared handle through
 *   two paths — the legacy begin/end and the pool's
 *   `PassthroughConnection`, whose raw BEGIN/COMMIT/ROLLBACK strings
 *   sqlite-framework translates (`TransactionSQLiteStatement`) back
 *   into begin/end calls on this same database. Both paths therefore
 *   share `txStack`, but they keep independent counters, so the stack
 *   can drift from the native handle and a later ROLLBACK can
 *   over-roll past a committed insert (Phase 2 gate: the
 *   completeSegment fault test lost seg1). begin/end reconcile
 *   `txStack` against the live native state
 *   (`SQLiteConnection.inTransaction()`, i.e. sqlite3 autocommit) and
 *   the outermost end asserts the handle is back in autocommit.
 * - One monitor for two paths: the pool path (`useConnection` — the
 *   DAO reads inside `withTransaction` and the InvalidationTracker
 *   refresh) steps its statements on `arch_disk_io` threads OUTSIDE
 *   any bridge lock, while the legacy path steps its own on the
 *   transaction executor. Two threads on one sqlite3 handle corrupt
 *   its heap (proven 2026-12-02: SIGSEGV in `sqlite3DbMallocRawNN`,
 *   and the same race loses the last-inserted row). The shared
 *   connection is therefore a [SynchronizedConnection]: every native
 *   call on it and on every statement it prepares serializes on one
 *   per-connection monitor ([SharedConnectionState]).
 * - One transaction at a time: serializing the statement stepping is
 *   not enough — the legacy and pool paths also share ONE transaction
 *   stack ([BundledDriverDatabase.txStack] + txFailed) across threads,
 *   so a refresh transaction and a test transaction can nest levels on
 *   each other. A failed level in one then poisons the shared txFailed
 *   and the other's end ROLLBACKs the whole native transaction,
 *   including the first one's already-visible writes (proven 2026-12-03:
 *   the split-fault test lost seg3 this way). The bridge therefore
 *   tracks the owning thread ([BundledDriverDatabase.txOwner]) and a
 *   begin on another thread WAITS for the open transaction to end.
 *   Each logical transaction runs on one thread (the transaction
 *   context is limitedParallelism(1); a pool transaction() brackets one
 *   suspend call with no dispatcher switch inside), so the waiter is
 *   always a concurrent transaction, never a nested level of the open
 *   one — and a nested begin on the owning thread never waits, so this
 *   cannot deadlock.
 *
 * All access to the single underlying connection is serialized through
 * one monitor (`synchronized` is re-entrant, so nested calls from
 * `endTransaction` etc. cannot deadlock).
 */
internal class BundledDriverOpenHelperFactory(
    private val driver: SQLiteDriver = SharedConnectionDriver(),
) : SupportSQLiteOpenHelper.Factory {
    override fun create(config: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        BundledDriverOpenHelper(config, driver)
}

/**
 * Wraps the bundled driver so every `open()` of the same file returns
 * the SAME connection (see the factory header for why). The cache is
 * static so it also covers a driver instance Room synthesizes itself
 * rather than the factory's.
 *
 * Eviction: an entry is removed when its connection closes
 * ([BundledDriverDatabase.close] calls [evict]). Without this, reopening
 * a file whose connection was already closed — MigrationTest seeds a
 * file through one helper, closes it, then reopens the same path
 * through Room — returned the CLOSED connection and the first prepare()
 * threw an empty SQLException. `SQLiteConnection` has no `isClosed` in
 * sqlite 2.6.2, so closed-ness is probed with `inTransaction()` instead:
 * it throws on a closed handle, so [open] also drops a cached entry
 * that fails the probe (defence in depth for any close path that
 * bypasses the bridge).
 */
private class SharedConnectionDriver(
    private val delegate: SQLiteDriver = BundledSQLiteDriver(),
) : SQLiteDriver {
    companion object {
        private val connections = ConcurrentHashMap<String, SQLiteConnection>()

        /** Removes [connection] for [fileName] — only if it is still the cached value. */
        fun evict(fileName: String, connection: SQLiteConnection) {
            connections.remove(fileName, connection)
        }
    }

    override val hasConnectionPool: Boolean
        get() = delegate.hasConnectionPool

    override fun open(fileName: String): SQLiteConnection {
        val cached = connections[fileName]
        if (cached != null && runCatching { cached.inTransaction() }.isFailure) {
            connections.remove(fileName, cached)
        }
        return connections.computeIfAbsent(fileName) {
            // One monitor for the connection AND every statement it
            // prepares (see SharedConnectionState): the pool path and
            // the legacy path must serialize on the same lock.
            SynchronizedConnection(delegate.open(it), SharedConnectionState())
        }
    }
}

/**
 * One monitor per shared connection. Room 2.8.5 drives the single
 * shared connection through TWO paths on different `arch_disk_io`
 * threads — the legacy helper (this bridge, whose [BundledDriverDatabase]
 * serializes only its own begin/end through its per-instance lock)
 * and the connection pool (`PassthroughConnectionPool.useConnection`:
 * the DAO reads inside `withTransaction` and the InvalidationTracker
 * refresh) — and the DAO/tracker's statement stepping happens OUTSIDE
 * any bridge lock. Two threads stepping statements on one sqlite3
 * handle corrupt its heap: proven 2026-12-02, the :core-data suite
 * crashed with SIGSEGV in `sqlite3DbMallocRawNN`, and the same race
 * loses the last-inserted row (a ROLLBACK landing across the other
 * path's uncommitted work). Every native call on the connection and
 * on every statement it prepares therefore serializes on this one
 * monitor, whichever path issues it. (Java monitors are re-entrant,
 * so a bridge call that prepares and steps inside one
 * `BundledDriverDatabase` method nests safely.)
 */
private class SharedConnectionState {
    val lock = Any()
}

/** A [SQLiteConnection] whose every call serializes on [state].lock. */
private class SynchronizedConnection(
    private val delegate: SQLiteConnection,
    private val state: SharedConnectionState,
) : SQLiteConnection {
    override fun inTransaction(): Boolean = synchronized(state.lock) { delegate.inTransaction() }
    override fun prepare(sql: String): SQLiteStatement =
        synchronized(state.lock) { SynchronizedStatement(delegate.prepare(sql), state) }
    override fun close() = synchronized(state.lock) { delegate.close() }
}

/** A [SQLiteStatement] whose every call serializes on [state].lock. */
private class SynchronizedStatement(
    private val delegate: SQLiteStatement,
    private val state: SharedConnectionState,
) : SQLiteStatement {
    override fun bindBlob(index: Int, value: ByteArray) =
        synchronized(state.lock) { delegate.bindBlob(index, value) }
    override fun bindDouble(index: Int, value: Double) =
        synchronized(state.lock) { delegate.bindDouble(index, value) }
    override fun bindFloat(index: Int, value: Float) =
        synchronized(state.lock) { delegate.bindFloat(index, value) }
    override fun bindLong(index: Int, value: Long) =
        synchronized(state.lock) { delegate.bindLong(index, value) }
    override fun bindInt(index: Int, value: Int) =
        synchronized(state.lock) { delegate.bindInt(index, value) }
    override fun bindBoolean(index: Int, value: Boolean) =
        synchronized(state.lock) { delegate.bindBoolean(index, value) }
    override fun bindText(index: Int, value: String) =
        synchronized(state.lock) { delegate.bindText(index, value) }
    override fun bindNull(index: Int) = synchronized(state.lock) { delegate.bindNull(index) }
    override fun getBlob(index: Int): ByteArray = synchronized(state.lock) { delegate.getBlob(index) }
    override fun getDouble(index: Int): Double = synchronized(state.lock) { delegate.getDouble(index) }
    override fun getFloat(index: Int): Float = synchronized(state.lock) { delegate.getFloat(index) }
    override fun getLong(index: Int): Long = synchronized(state.lock) { delegate.getLong(index) }
    override fun getInt(index: Int): Int = synchronized(state.lock) { delegate.getInt(index) }
    override fun getBoolean(index: Int): Boolean = synchronized(state.lock) { delegate.getBoolean(index) }
    override fun getText(index: Int): String = synchronized(state.lock) { delegate.getText(index) }
    override fun isNull(index: Int): Boolean = synchronized(state.lock) { delegate.isNull(index) }
    override fun getColumnCount(): Int = synchronized(state.lock) { delegate.getColumnCount() }
    override fun getColumnName(index: Int): String = synchronized(state.lock) { delegate.getColumnName(index) }
    override fun getColumnNames(): List<String> = synchronized(state.lock) { delegate.getColumnNames() }
    override fun getColumnType(index: Int): Int = synchronized(state.lock) { delegate.getColumnType(index) }
    override fun step(): Boolean = synchronized(state.lock) { delegate.step() }
    override fun reset() = synchronized(state.lock) { delegate.reset() }
    override fun clearBindings() = synchronized(state.lock) { delegate.clearBindings() }
    override fun close() = synchronized(state.lock) { delegate.close() }
}

private class BundledDriverOpenHelper(
    config: SupportSQLiteOpenHelper.Configuration,
    private val driver: SQLiteDriver,
) : SupportSQLiteOpenHelper {

    private val name: String? = config.name
    private val callback: SupportSQLiteOpenHelper.Callback? = config.callback
    private val lock = Any()
    private var database: BundledDriverDatabase? = null
    private var closed = false

    override val databaseName: String?
        get() = name

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        // TRUNCATE journal mode: WAL is never enabled.
    }

    override val writableDatabase: SupportSQLiteDatabase
        get() = getDatabase()

    override val readableDatabase: SupportSQLiteDatabase
        get() = getDatabase()

    override fun close() {
        synchronized(lock) {
            closed = true
            database?.close()
            database = null
        }
    }

    private fun getDatabase(): BundledDriverDatabase {
        synchronized(lock) {
            check(!closed) { "database is closed" }
            return database ?: run {
                // One connection for the whole helper (like
                // SQLiteOpenHelper's cached writable database): the pool
                // and the legacy transaction share it, so a transaction
                // covers the DAO calls inside it.
                val connection = driver.open(name ?: ":memory:")
                val db = BundledDriverDatabase(connection, name ?: ":memory:")
                // Mirror the framework helper's lifecycle.
                callback?.onConfigure(db)
                val version = db.version
                if (version == 0) {
                    callback?.onCreate(db)
                    db.version = callback?.version ?: 0
                } else if (callback != null && version < callback.version) {
                    callback.onUpgrade(db, version, callback.version)
                    db.version = callback.version
                } else if (callback != null && version > callback.version) {
                    callback.onDowngrade(db, version, callback.version)
                }
                callback?.onOpen(db)
                database = db
                db
            }
        }
    }
}

/** SQLite conflict codes (match `android.database.sqlite.SQLiteDatabase`). */
private const val CONFLICT_NONE = 0
private const val CONFLICT_ROLLBACK = 1
private const val CONFLICT_ABORT = 2
private const val CONFLICT_FAIL = 3
private const val CONFLICT_IGNORE = 4
private const val CONFLICT_REPLACE = 5

private class BundledDriverDatabase(
    private val connection: SQLiteConnection,
    private val dbPath: String,
) : SupportSQLiteDatabase {

    override val path: String?
        get() = dbPath

    private val lock = Any()
    private var closed = false
    // Nested-transaction bookkeeping (android.database.sqlite semantics):
    // Room's suspend withTransaction begins once through the legacy
    // path (BEGIN IMMEDIATE) and the pool's `PassthroughConnection`
    // begins again on the same connection, and every DAO statement is
    // additionally wrapped in a nested legacy transaction by
    // `usePrepared`'s transactionWrapper. Only the outermost
    // BEGIN/COMMIT/ROLLBACK touches SQLite; inner levels just count.
    // Success is tracked PER LEVEL (a stack of flags, like the
    // framework's transaction stack): a nested level that ends
    // successfully marks only itself — it must NOT decide the outer
    // transaction's fate. A level that ends without success poisons the
    // whole transaction, so the outermost end rolls back even if an
    // inner level was marked successful. (A single shared success flag
    // gets this wrong: the single UPDATE's wrapper transaction marks
    // success, and a later hook failure then commits instead of
    // rolling back — proven by T006a.)
    private val txStack = ArrayDeque<Boolean>()
    private var txFailed = false
    private var txListener: android.database.sqlite.SQLiteTransactionListener? = null
    // The thread that opened the current outermost transaction, or null
    // when no transaction is open. Room 2.8.5 drives the one shared
    // connection through two paths on different threads — the legacy
    // `withTransaction` (transaction executor, limitedParallelism(1))
    // and the pool (`PassthroughConnection`, the calling thread or
    // arch_disk_io) plus the InvalidationTracker refresh (arch_disk_io).
    // Each logical transaction runs on ONE thread (the transaction
    // context is limitedParallelism(1); a pool transaction() brackets
    // one suspend call with no dispatcher switch inside), so a begin on
    // a DIFFERENT thread while a transaction is open is always a
    // CONCURRENT transaction, never a nested level of the open one —
    // and it must wait for the open one to end instead of nesting on
    // it. Without this, the two transactions share one txStack: the
    // second one's levels nest on the first one's, a failed level
    // poisons the shared txFailed, and the first one's end then
    // ROLLBACKs the whole native transaction — including the second
    // one's already-visible writes (proven 2026-12-03: the split-fault
    // test lost seg3, the last insert, exactly this way — the refresh
    // owned the native transaction, the insert nested on it, the
    // faulted split poisoned txFailed, the refresh's end rolled it all
    // back; the DIAG trace is in proof-ci-fix-25.md). The wait uses the
    // bridge lock's monitor; endTransaction notifies when the stack
    // empties, close() notifies too. A nested begin on the owning
    // thread never waits, so no deadlock: the waiter holds nothing the
    // owner needs.
    private var txOwner: Thread? = null

    // ---- transactions (the legacy path Room's withTransaction uses) ----

    override fun beginTransaction() {
        synchronized(lock) { beginLocked(exclusive = true) }
    }

    override fun beginTransactionNonExclusive() {
        synchronized(lock) { beginLocked(exclusive = false) }
    }

    /**
     * One transaction counter for both of Room's paths (see the factory
     * header): the legacy begin/end and the pool-side raw BEGIN/COMMIT/
     * ROLLBACK, which sqlite-framework translates back into these same
     * calls. The stack is reconciled against the live native state on
     * every boundary, so a level can never be pushed for a transaction
     * that does not exist, and a native BEGIN is never issued twice for
     * one transaction.
     */
    private fun beginLocked(exclusive: Boolean) {
        if (txStack.isNotEmpty() && !nativeInTransaction()) {
            // The native transaction ended without the bridge (stale
            // stack): the tracked levels describe a transaction that no
            // longer exists, and their writes are already committed.
            // Drop them instead of letting a later ROLLBACK reach back
            // past the commit boundary.
            txStack.clear()
            txFailed = false
            txOwner = null
        }
        // Serialize logical transactions (see txOwner): if a transaction
        // is open on another thread, wait for it to end instead of
        // nesting on it — sharing one native transaction would let a
        // failed level in one poison the other's commit. A begin on the
        // owning thread is a nested level and proceeds. wait() releases
        // the bridge lock while waiting, so the owner can finish.
        while (txStack.isNotEmpty() && txOwner != null && txOwner != Thread.currentThread()) {
            (lock as java.lang.Object).wait()
        }
        if (txStack.isEmpty() && !nativeInTransaction()) {
            execLocked(if (exclusive) "BEGIN IMMEDIATE" else "BEGIN")
            txListener?.onBegin()
        }
        // If the handle is already in a transaction the bridge did not
        // start, adopt it: count the level but issue no second native
        // BEGIN (SQLite would reject it). This level's end closes the
        // adopted transaction.
        txStack.addLast(false)
        if (txStack.size == 1) txOwner = Thread.currentThread()
    }

    override fun beginTransactionWithListener(listener: android.database.sqlite.SQLiteTransactionListener) {
        txListener = listener
        beginTransaction()
    }

    override fun beginTransactionWithListenerNonExclusive(listener: android.database.sqlite.SQLiteTransactionListener) {
        txListener = listener
        beginTransactionNonExclusive()
    }

    override fun endTransaction() {
        synchronized(lock) {
            if (txStack.isEmpty()) return
            val levelOk = txStack.removeLast()
            if (!levelOk) txFailed = true
            if (txStack.isNotEmpty()) return // inner level: just count down
            val listener = txListener
            txListener = null
            val commit = levelOk && !txFailed
            try {
                if (nativeInTransaction()) {
                    if (commit) {
                        execLocked("COMMIT")
                        listener?.onCommit()
                    } else {
                        execLocked("ROLLBACK")
                        listener?.onRollback()
                    }
                }
            } finally {
                txFailed = false
            }
            // The outermost level closed: this logical transaction is
            // done — release the owner and wake any thread waiting to
            // begin the next one (see txOwner).
            txOwner = null
            (lock as java.lang.Object).notifyAll()
            // Regression guard: the outermost end must leave the handle
            // back in autocommit. If a native transaction is still open,
            // the bridge has lost a level somewhere — fail loudly here
            // instead of letting a later ROLLBACK swallow rows that were
            // already committed (Phase 2 gate: seg1 vanished).
            check(!nativeInTransaction()) {
                "JvmRoomBridge transaction desync: transaction stack emptied but the native handle is still in a transaction"
            }
        }
    }

    override fun setTransactionSuccessful() {
        synchronized(lock) {
            if (txStack.isNotEmpty()) txStack[txStack.lastIndex] = true
        }
    }

    override fun inTransaction(): Boolean = synchronized(lock) { txStack.isNotEmpty() }

    override val isDbLockedByCurrentThread: Boolean
        get() = synchronized(lock) { txStack.isNotEmpty() }

    override fun yieldIfContendedSafely(): Boolean = false

    override fun yieldIfContendedSafely(sleepAfterYieldDelay: Long): Boolean = false

    // ---- version / pragmas ----

    override var version: Int
        get() = synchronized(lock) {
            queryLocked("PRAGMA user_version").use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
        }
        set(value) {
            synchronized(lock) { execLocked("PRAGMA user_version = $value") }
        }

    override val maximumSize: Long
        get() = 0L

    override fun setMaximumSize(numBytes: Long): Long = numBytes

    override var pageSize: Long
        get() = synchronized(lock) {
            queryLocked("PRAGMA page_size").use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
        }
        set(value) {
            synchronized(lock) { execLocked("PRAGMA page_size = $value") }
        }

    // ---- statements ----

    override fun compileStatement(sql: String): SupportSQLiteStatement =
        BundledDriverStatement(connection, sql)

    override fun execSQL(sql: String) {
        synchronized(lock) { execLocked(sql) }
    }

    override fun execSQL(sql: String, bindArgs: Array<out Any?>) {
        synchronized(lock) {
            connection.prepare(sql).use { stmt ->
                bindArgs.forEachIndexed { i, arg -> bindObject(stmt, i + 1, arg) }
                while (stmt.step()) {
                    // Consume any rows (e.g. PRAGMA) and discard them.
                }
            }
        }
    }

    override fun query(sql: String): Cursor = synchronized(lock) { queryLocked(sql) }

    override fun query(sql: String, bindArgs: Array<out Any?>): Cursor =
        synchronized(lock) { queryLocked(sql, bindArgs) }

    override fun query(query: SupportSQLiteQuery): Cursor = synchronized(lock) {
        connection.prepare(query.sql).use { stmt ->
            query.bindTo(BundledDriverStatement(connection, stmt))
            materializeLocked(stmt)
        }
    }

    override fun query(query: SupportSQLiteQuery, signal: CancellationSignal?): Cursor =
        query(query)

    override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long =
        synchronized(lock) {
            val columns = values.keySet().toList()
            val sql = "INSERT OR ${conflictClause(conflictAlgorithm)} INTO $table " +
                "(${columns.joinToString(", ")}) VALUES (${columns.joinToString(", ") { "?" }})"
            connection.prepare(sql).use { stmt ->
                columns.forEachIndexed { i, key -> bindObject(stmt, i + 1, values.get(key)) }
                while (stmt.step()) {
                    // No rows expected.
                }
            }
            queryLocked("SELECT last_insert_rowid()").use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else -1L
            }
        }

    override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int =
        synchronized(lock) {
            val sql = "DELETE FROM $table" + if (whereClause != null) " WHERE $whereClause" else ""
            connection.prepare(sql).use { stmt ->
                whereArgs?.forEachIndexed { i, arg -> bindObject(stmt, i + 1, arg) }
                while (stmt.step()) {
                    // No rows expected.
                }
            }
            changesLocked()
        }

    override fun update(
        table: String,
        conflictAlgorithm: Int,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<out Any?>?,
    ): Int = synchronized(lock) {
        val columns = values.keySet().toList()
        val sql = "UPDATE OR ${conflictClause(conflictAlgorithm)} $table SET " +
            columns.joinToString(", ") { "$it = ?" } +
            if (whereClause != null) " WHERE $whereClause" else ""
        connection.prepare(sql).use { stmt ->
            var index = 1
            columns.forEach { key -> bindObject(stmt, index++, values.get(key)) }
            whereArgs?.forEach { arg -> bindObject(stmt, index++, arg) }
            while (stmt.step()) {
                // No rows expected.
            }
        }
        changesLocked()
    }

    override val isReadOnly: Boolean
        get() = false

    override val isOpen: Boolean
        get() = synchronized(lock) { !closed }

    override fun needUpgrade(newVersion: Int): Boolean = version < newVersion

    override fun setLocale(locale: java.util.Locale) {
        // No-op: the test database is locale-independent.
    }

    override fun setMaxSqlCacheSize(cacheSize: Int) {
        // No-op.
    }

    override fun setForeignKeyConstraintsEnabled(enable: Boolean) {
        synchronized(lock) { execLocked("PRAGMA foreign_keys = ${if (enable) "ON" else "OFF"}") }
    }

    override fun enableWriteAheadLogging(): Boolean = false

    override fun disableWriteAheadLogging() {
        // No-op: WAL is never enabled.
    }

    override val isWriteAheadLoggingEnabled: Boolean
        get() = false

    override val attachedDbs: List<android.util.Pair<String, String>>
        get() = listOf(android.util.Pair("main", dbPath))

    override val isDatabaseIntegrityOk: Boolean
        get() = synchronized(lock) {
            queryLocked("PRAGMA integrity_check").use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == "ok"
            }
        }

    override fun close() {
        synchronized(lock) {
            if (!closed) {
                closed = true
                if (txStack.isNotEmpty()) {
                    // Never leave a half-open transaction behind.
                    runCatching { if (nativeInTransaction()) execLocked("ROLLBACK") }
                    txStack.clear()
                    txFailed = false
                    txOwner = null
                    (lock as java.lang.Object).notifyAll()
                }
                // The pool closes this same shared connection too;
                // a second close must not throw.
                runCatching { connection.close() }
                // The cached connection is dead now: evict it so the
                // next open() of this file gets a fresh connection
                // instead of the closed one (MigrationTest reopen).
                SharedConnectionDriver.evict(dbPath, connection)
            }
        }
    }

    // ---- internals (caller holds [lock]) ----

    /**
     * Live native transaction state (sqlite3 autocommit flag) — ground
     * truth for reconciling [txStack]. Never throws: false when the
     * handle is closed or the probe fails, so reconciliation degrades
     * to the previous behaviour instead of breaking bookkeeping.
     */
    private fun nativeInTransaction(): Boolean =
        runCatching { connection.inTransaction() }.getOrDefault(false)

    private fun execLocked(sql: String) {
        connection.prepare(sql).use { stmt ->
            while (stmt.step()) {
                // Consume any rows and discard them.
            }
        }
    }

    private fun queryLocked(sql: String, bindArgs: Array<out Any?>? = null): Cursor {
        val stmt = connection.prepare(sql)
        try {
            bindArgs?.forEachIndexed { i, arg -> bindObject(stmt, i + 1, arg) }
            return materializeLocked(stmt)
        } finally {
            stmt.close()
        }
    }

    /** Steps [stmt] to exhaustion and materializes every row (columns + values). */
    private fun materializeLocked(stmt: SQLiteStatement): Cursor {
        val columnCount = stmt.getColumnCount()
        val columnNames = (0 until columnCount).map { stmt.getColumnName(it) }
        val rows = mutableListOf<List<Any?>>()
        while (stmt.step()) {
            rows.add(
                (0 until columnCount).map { i ->
                    when (stmt.getColumnType(i)) {
                        5 -> null // SQLITE_NULL
                        1 -> stmt.getLong(i) // SQLITE_INTEGER
                        2 -> stmt.getDouble(i) // SQLITE_FLOAT
                        4 -> stmt.getBlob(i) // SQLITE_BLOB
                        else -> stmt.getText(i) // SQLITE_TEXT
                    }
                },
            )
        }
        return BundledDriverCursor(rows, columnNames)
    }

    private fun changesLocked(): Int {
        queryLocked("SELECT changes()").use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun conflictClause(algorithm: Int): String = when (algorithm) {
        CONFLICT_ROLLBACK -> "ROLLBACK"
        CONFLICT_ABORT -> "ABORT"
        CONFLICT_FAIL -> "FAIL"
        CONFLICT_IGNORE -> "IGNORE"
        CONFLICT_REPLACE -> "REPLACE"
        else -> "ABORT"
    }
}

private fun bindObject(stmt: SQLiteStatement, index: Int, value: Any?) {
    when (value) {
        null -> stmt.bindNull(index)
        is Long -> stmt.bindLong(index, value)
        is Int -> stmt.bindLong(index, value.toLong())
        is Short -> stmt.bindLong(index, value.toLong())
        is Byte -> stmt.bindLong(index, value.toLong())
        is Boolean -> stmt.bindLong(index, if (value) 1L else 0L)
        is Double -> stmt.bindDouble(index, value)
        is Float -> stmt.bindDouble(index, value.toDouble())
        is String -> stmt.bindText(index, value)
        is ByteArray -> stmt.bindBlob(index, value)
        else -> stmt.bindText(index, value.toString())
    }
}

/** `SupportSQLiteStatement` over a prepared bundled-driver statement. */
private class BundledDriverStatement(
    private val connection: SQLiteConnection,
    private val sql: String,
) : SupportSQLiteStatement {

    /** Wraps an already-prepared statement (for `SupportSQLiteQuery.bindTo`). */
    constructor(connection: SQLiteConnection, stmt: SQLiteStatement) : this(connection, "") {
        prepared = stmt
    }

    private var prepared: SQLiteStatement? = null

    private fun stmt(): SQLiteStatement =
        prepared ?: connection.prepare(sql).also { prepared = it }

    override fun bindNull(index: Int) = stmt().bindNull(index)
    override fun bindLong(index: Int, value: Long) = stmt().bindLong(index, value)
    override fun bindDouble(index: Int, value: Double) = stmt().bindDouble(index, value)
    override fun bindString(index: Int, value: String) = stmt().bindText(index, value)
    override fun bindBlob(index: Int, value: ByteArray) = stmt().bindBlob(index, value)
    override fun clearBindings() = stmt().clearBindings()

    override fun execute() {
        stmt().apply { while (step()) { /* discard rows */ } }
    }

    override fun executeUpdateDelete(): Int {
        execute()
        connection.prepare("SELECT changes()").use { changes ->
            return if (changes.step()) changes.getInt(0) else 0
        }
    }

    override fun executeInsert(): Long {
        execute()
        connection.prepare("SELECT last_insert_rowid()").use { rowid ->
            return if (rowid.step()) rowid.getLong(0) else -1L
        }
    }

    override fun simpleQueryForLong(): Long {
        stmt().apply {
            check(step()) { "no rows for simpleQueryForLong" }
            return getLong(0)
        }
    }

    override fun simpleQueryForString(): String {
        stmt().apply {
            check(step()) { "no rows for simpleQueryForString" }
            return getText(0)
        }
    }

    override fun close() {
        prepared?.close()
        prepared = null
    }
}

/** Materialized, read-only `Cursor` over rows collected by stepping a statement. */
private class BundledDriverCursor(
    private val rows: List<List<Any?>>,
    private val columnNamesList: List<String>,
) : Cursor {

    private var position = -1
    private var closed = false

    override fun getCount(): Int = rows.size
    override fun getPosition(): Int = position
    override fun getColumnCount(): Int = columnNamesList.size
    override fun getColumnNames(): Array<String> = columnNamesList.toTypedArray()
    override fun getColumnName(columnIndex: Int): String = columnNamesList[columnIndex]

    override fun getColumnIndex(columnName: String): Int =
        columnNamesList.indexOfFirst { it.equals(columnName, ignoreCase = true) }

    override fun getColumnIndexOrThrow(columnName: String): Int =
        getColumnIndex(columnName).also {
            require(it >= 0) { "no column named $columnName" }
        }

    private fun value(columnIndex: Int): Any? {
        check(position in rows.indices) { "cursor is not positioned on a row" }
        return rows[position][columnIndex]
    }

    override fun isNull(columnIndex: Int): Boolean = value(columnIndex) == null

    override fun getString(columnIndex: Int): String? = when (val v = value(columnIndex)) {
        null -> null
        is String -> v
        is ByteArray -> String(v, Charsets.UTF_8)
        else -> v.toString()
    }

    override fun getShort(columnIndex: Int): Short = getLong(columnIndex).toShort()
    override fun getInt(columnIndex: Int): Int = getLong(columnIndex).toInt()

    override fun getLong(columnIndex: Int): Long = when (val v = value(columnIndex)) {
        null -> 0L
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: 0L
        is ByteArray -> String(v, Charsets.UTF_8).toLongOrNull() ?: 0L
        else -> 0L
    }

    override fun getFloat(columnIndex: Int): Float = getDouble(columnIndex).toFloat()

    override fun getDouble(columnIndex: Int): Double = when (val v = value(columnIndex)) {
        null -> 0.0
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: 0.0
        is ByteArray -> String(v, Charsets.UTF_8).toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    override fun getBlob(columnIndex: Int): ByteArray? = when (val v = value(columnIndex)) {
        null -> null
        is ByteArray -> v
        is String -> v.toByteArray(Charsets.UTF_8)
        else -> v.toString().toByteArray(Charsets.UTF_8)
    }

    override fun getType(columnIndex: Int): Int = when (value(columnIndex)) {
        null -> Cursor.FIELD_TYPE_NULL
        is ByteArray -> Cursor.FIELD_TYPE_BLOB
        is Double, is Float -> Cursor.FIELD_TYPE_FLOAT
        is Number -> Cursor.FIELD_TYPE_INTEGER
        else -> Cursor.FIELD_TYPE_STRING
    }

    override fun moveToFirst(): Boolean = moveToPosition(0)
    override fun moveToLast(): Boolean = moveToPosition(rows.size - 1)

    override fun moveToNext(): Boolean = moveToPosition(position + 1)

    override fun moveToPrevious(): Boolean = moveToPosition(position - 1)

    override fun move(offset: Int): Boolean = moveToPosition(position + offset)

    override fun moveToPosition(position: Int): Boolean {
        if (position < -1 || position >= rows.size) {
            this.position = if (position < 0) -1 else rows.size
            return false
        }
        this.position = position
        return position in rows.indices
    }

    override fun isFirst(): Boolean = position == 0 && rows.isNotEmpty()
    override fun isLast(): Boolean = position == rows.size - 1 && rows.isNotEmpty()
    override fun isBeforeFirst(): Boolean = rows.isNotEmpty() && position == -1
    override fun isAfterLast(): Boolean = rows.isNotEmpty() && position == rows.size

    override fun copyStringToBuffer(columnIndex: Int, buffer: CharArrayBuffer) {
        val s = getString(columnIndex) ?: ""
        buffer.data = s.toCharArray()
        buffer.sizeCopied = s.length
    }

    override fun getExtras(): Bundle = Bundle()
    override fun getNotificationUri(): Uri? = null
    override fun getWantsAllOnMoveCalls(): Boolean = false

    override fun registerContentObserver(observer: ContentObserver) = Unit
    override fun unregisterContentObserver(observer: ContentObserver) = Unit
    override fun registerDataSetObserver(observer: DataSetObserver) = Unit
    override fun unregisterDataSetObserver(observer: DataSetObserver) = Unit
    override fun setExtras(extras: Bundle) = Unit
    override fun respond(extras: Bundle): Bundle = Bundle()
    override fun setNotificationUri(cr: android.content.ContentResolver, uri: Uri?) = Unit
    override fun requery(): Boolean = false
    override fun deactivate() = Unit

    override fun close() {
        closed = true
    }

    override fun isClosed(): Boolean = closed
}
