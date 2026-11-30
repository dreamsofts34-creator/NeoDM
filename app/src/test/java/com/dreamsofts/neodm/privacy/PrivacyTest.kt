package com.dreamsofts.neodm.privacy

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Privacy tests (Phase 3.13, SC-3.13.3, T091).
 *
 * App-lock gate, lock-screen title, and the incognito filter's
 * presence in every history/search query (the Room behaviour itself
 * is proven in core-data's FtsSearchTest, T093).
 */
class PrivacyTest {

    @Test
    fun `app-lock on asks for biometric on background and on foreground`() {
        // Backgrounded with the lock on: locked.
        assertTrue(AppLockGate.shouldLock(appLockEnabled = true, wasBackgrounded = true))
        // Foreground with the lock on and a lock pending (the app was
        // backgrounded earlier): still locked until unlocked.
        assertTrue(AppLockGate.shouldLock(appLockEnabled = true, wasBackgrounded = false, lockPending = true))
        // Foreground, freshly unlocked: not locked.
        assertFalse(AppLockGate.shouldLock(appLockEnabled = true, wasBackgrounded = false, lockPending = false))
        // Lock off: never locked.
        assertFalse(AppLockGate.shouldLock(appLockEnabled = false, wasBackgrounded = true))
    }

    @Test
    fun `lock-screen toggle on shows no filename on the lock screen`() {
        assertEquals(
            "NeoDM download running",
            NotificationTitles.completedTitle(fileName = "secret-report.pdf", hideFilenames = true),
        )
        assertEquals(
            "secret-report.pdf",
            NotificationTitles.completedTitle(fileName = "secret-report.pdf", hideFilenames = false),
        )
        assertEquals(
            "NeoDM download running",
            NotificationTitles.progressTitle(fileName = "secret-report.pdf", hideFilenames = true),
        )
    }

    @Test
    fun `incognito download appears nowhere in history or search - grep`() {
        val moduleDir = File(System.getProperty("user.dir"))
        val coreData = moduleDir.parentFile?.let { File(it, "core-data/src/main/java") }
            ?: File(moduleDir, "../core-data/src/main/java")
        val fts = File(coreData, "com/dreamsofts/neodm/data/FtsDao.kt").readText()
        // Every history/search query filters incognito out: search,
        // searchCount, byTag, allTags, HistoryFilter.toQuery.
        assertTrue("search must exclude incognito", fts.contains("incognito = 0"))
        assertEquals("every FTS query must filter incognito", 5, fts.split("incognito = 0").size - 1)
        val dao = File(coreData, "com/dreamsofts/neodm/data/DownloadDao.kt").readText()
        assertTrue("the history query must exclude incognito", dao.contains("incognito = 0"))
        assertTrue(dao.contains("fun getHistoryByStatuses"))
        val repository = File(coreData, "com/dreamsofts/neodm/data/DownloadRepository.kt").readText()
        assertTrue(repository.contains("fun getHistoryByStatuses"))
        // The engine's live queries must NOT filter it (an incognito
        // download still downloads — it only hides from history): the
        // @Query directly above each engine-facing method mentions no
        // incognito filter.
        for (method in listOf("fun getByStatus(", "fun getByStatuses(", "fun observeAll(")) {
            val at = dao.indexOf(method)
            assertTrue("$method must exist", at >= 0)
            val query = dao.substring(maxOf(0, at - 400), at)
            assertFalse("$method must still see incognito rows", query.contains("incognito"))
        }
    }
}
