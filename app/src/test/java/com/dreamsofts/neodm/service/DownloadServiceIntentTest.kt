package com.dreamsofts.neodm.service

import android.app.DownloadManager
import android.content.Intent
import com.dreamsofts.neodm.engine.DownloadServiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 G2 (§11): the service intent -> command mapping.
 *
 * - Every action maps to its command, with the id list carried
 *   through (long array extra `EXTRA_IDS`) for the list commands;
 *   the single-download commands take the first id.
 * - The row / system-id commands need their extra — a missing extra
 *   maps to null (never a half-built command). The filename-cache
 *   command carries no filename: NeoDM has no filename cache, so it
 *   maps to the object and the dispatcher answers Unsupported.
 * - The system DownloadManager's DOWNLOAD_COMPLETE action maps the
 *   same way as the app's own SYSTEM_DOWNLOAD_COMPLETE action.
 * - An unknown action (or no action) maps to null: the service
 *   ignores it instead of dispatching garbage.
 *
 * Needs Robolectric: a real `Intent` (putExtra / getLongArrayExtra)
 * is an Android framework call, unmocked in plain unit tests.
 */
@RunWith(RobolectricTestRunner::class)
class DownloadServiceIntentTest {

    private fun intent(action: String, ids: LongArray? = null): Intent =
        Intent(action).apply {
            if (ids != null) putExtra(DownloadService.EXTRA_IDS, ids)
        }

    @Test
    fun `auto download maps with no ids`() {
        assertEquals(
            DownloadServiceCommand.AutoDownload,
            parseDownloadServiceCommand(intent(DownloadService.ACTION_AUTO_DOWNLOAD)),
        )
    }

    @Test
    fun `pause carries the id list`() {
        assertEquals(
            DownloadServiceCommand.Pause(listOf(3L, 4L)),
            parseDownloadServiceCommand(intent(DownloadService.ACTION_PAUSE, longArrayOf(3L, 4L))),
        )
    }

    @Test
    fun `download carries the first id`() {
        assertEquals(
            DownloadServiceCommand.Download(7L),
            parseDownloadServiceCommand(intent(DownloadService.ACTION_DOWNLOAD, longArrayOf(7L, 8L))),
        )
    }

    @Test
    fun `download without ids maps to null`() {
        assertNull(parseDownloadServiceCommand(intent(DownloadService.ACTION_DOWNLOAD)))
    }

    @Test
    fun `force download list carries the id list`() {
        assertEquals(
            DownloadServiceCommand.ForceDownloadList(listOf(1L, 2L)),
            parseDownloadServiceCommand(
                intent(DownloadService.ACTION_FORCE_DOWNLOAD_LIST, longArrayOf(1L, 2L)),
            ),
        )
    }

    @Test
    fun `download list maps with no ids`() {
        assertEquals(
            DownloadServiceCommand.DownloadList,
            parseDownloadServiceCommand(intent(DownloadService.ACTION_DOWNLOAD_LIST)),
        )
    }

    @Test
    fun `merge files carries the id list`() {
        assertEquals(
            DownloadServiceCommand.MergeFiles(listOf(9L)),
            parseDownloadServiceCommand(intent(DownloadService.ACTION_MERGE_FILES, longArrayOf(9L))),
        )
    }

    @Test
    fun `force download carries the first id`() {
        assertEquals(
            DownloadServiceCommand.ForceDownload(11L),
            parseDownloadServiceCommand(intent(DownloadService.ACTION_FORCE_DOWNLOAD, longArrayOf(11L, 12L))),
        )
    }

    @Test
    fun `force download without ids maps to null`() {
        assertNull(parseDownloadServiceCommand(intent(DownloadService.ACTION_FORCE_DOWNLOAD)))
    }

    @Test
    fun `delete list carries the id list`() {
        assertEquals(
            DownloadServiceCommand.DeleteList(listOf(13L)),
            parseDownloadServiceCommand(intent(DownloadService.ACTION_DELETE_LIST, longArrayOf(13L))),
        )
    }

    @Test
    fun `userscript download carries the first id`() {
        assertEquals(
            DownloadServiceCommand.UserscriptDownload(17L),
            parseDownloadServiceCommand(
                intent(DownloadService.ACTION_USERSCRIPT_DOWNLOAD, longArrayOf(17L, 18L)),
            ),
        )
    }

    @Test
    fun `userscript download without ids maps to null`() {
        assertNull(parseDownloadServiceCommand(intent(DownloadService.ACTION_USERSCRIPT_DOWNLOAD)))
    }

    @Test
    fun `torrent apply change maps with no ids`() {
        assertEquals(
            DownloadServiceCommand.TorrentApplyChange,
            parseDownloadServiceCommand(intent(DownloadService.ACTION_TORRENT_APPLY_CHANGE)),
        )
    }

    @Test
    fun `remove non-running torrents maps with no ids`() {
        assertEquals(
            DownloadServiceCommand.RemoveNonRunningTorrents,
            parseDownloadServiceCommand(intent(DownloadService.ACTION_REMOVE_NON_RUNNING_TORRENTS)),
        )
    }

    @Test
    fun `remove filename from cache maps to the object (no filename cache exists)`() {
        assertEquals(
            DownloadServiceCommand.RemoveFilenameFromCache,
            parseDownloadServiceCommand(intent(DownloadService.ACTION_REMOVE_FILENAME_FROM_CACHE)),
        )
    }

    @Test
    fun `download row inserted carries the first id`() {
        assertEquals(
            DownloadServiceCommand.DownloadRowInserted(21L),
            parseDownloadServiceCommand(
                intent(DownloadService.ACTION_DOWNLOAD_ROW_INSERTED, longArrayOf(21L, 22L)),
            ),
        )
    }

    @Test
    fun `download row inserted without ids maps to null`() {
        assertNull(
            parseDownloadServiceCommand(intent(DownloadService.ACTION_DOWNLOAD_ROW_INSERTED)),
        )
    }

    @Test
    fun `system download complete carries the system id`() {
        val mapped = parseDownloadServiceCommand(
            Intent(DownloadService.ACTION_SYSTEM_DOWNLOAD_COMPLETE).apply {
                putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, 99L)
            },
        )
        assertEquals(DownloadServiceCommand.SystemDownloadComplete(99L), mapped)
    }

    @Test
    fun `the system download manager action maps the same way`() {
        val mapped = parseDownloadServiceCommand(
            Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE).apply {
                putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, 98L)
            },
        )
        assertEquals(DownloadServiceCommand.SystemDownloadComplete(98L), mapped)
    }

    @Test
    fun `system download complete without an id maps to null`() {
        assertNull(
            parseDownloadServiceCommand(intent(DownloadService.ACTION_SYSTEM_DOWNLOAD_COMPLETE)),
        )
    }

    @Test
    fun `unknown action maps to null`() {
        assertNull(parseDownloadServiceCommand(intent("com.example.UNKNOWN")))
    }

    @Test
    fun `no action maps to null`() {
        assertNull(parseDownloadServiceCommand(Intent()))
    }
}
