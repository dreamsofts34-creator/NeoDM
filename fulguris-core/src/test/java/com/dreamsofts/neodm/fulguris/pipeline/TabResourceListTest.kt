package com.dreamsofts.neodm.fulguris.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 Batch B (§2 steps 6/14, §6): the per-tab resource list
 * — add, snapshot-on-clear, restore-after-download-confirm.
 */
@RunWith(RobolectricTestRunner::class)
class TabResourceListTest {

    private fun record(url: String) = InterceptedResource(
        url = url,
        method = "GET",
        pageUrl = "https://example.com/",
        typeHint = ResourceTypeHint.OTHER,
        isSubdocument = false,
        isMainFrame = false,
        blocked = false,
        rule = null,
        response = null,
    )

    @Test
    fun `records accumulate in order`() {
        val list = TabResourceList()
        list.addResource(record("https://example.com/a.js"))
        list.addResource(record("https://example.com/b.css"))
        assertEquals(
            listOf("https://example.com/a.js", "https://example.com/b.css"),
            list.resources.map { it.url },
        )
        assertTrue(list.lastResources.isEmpty())
    }

    @Test
    fun `clear with snapshot saves the old list`() {
        val list = TabResourceList()
        list.addResource(record("https://example.com/a.js"))
        list.clear(snapshot = true)
        assertTrue(list.resources.isEmpty())
        assertEquals(listOf("https://example.com/a.js"), list.lastResources.map { it.url })
    }

    @Test
    fun `clear without snapshot drops everything`() {
        val list = TabResourceList()
        list.addResource(record("https://example.com/a.js"))
        list.clear(snapshot = false)
        assertTrue(list.resources.isEmpty())
        assertTrue(list.lastResources.isEmpty())
    }

    @Test
    fun `a second snapshot replaces the first`() {
        val list = TabResourceList()
        list.addResource(record("https://example.com/a.js"))
        list.clear(snapshot = true)
        list.addResource(record("https://example.com/b.js"))
        list.clear(snapshot = true)
        assertEquals(listOf("https://example.com/b.js"), list.lastResources.map { it.url })
    }

    @Test
    fun `restore brings the snapshot back and keeps the download`() {
        val list = TabResourceList()
        list.addResource(record("https://example.com/a.js"))
        list.addResource(record("https://example.com/video.mp4"))
        list.clear(snapshot = true)
        list.addResource(record("https://example.com/other.css"))
        val download = record("https://example.com/video.mp4")
        list.restoreFromLastAfterDownloadConfirm(download)
        assertEquals(
            listOf("https://example.com/a.js", "https://example.com/video.mp4"),
            list.resources.map { it.url },
        )
    }

    @Test
    fun `restore adds the download when the snapshot lacks it`() {
        val list = TabResourceList()
        list.addResource(record("https://example.com/a.js"))
        list.clear(snapshot = true)
        val download = record("https://example.com/new.mp4")
        list.restoreFromLastAfterDownloadConfirm(download)
        assertEquals(
            listOf("https://example.com/a.js", "https://example.com/new.mp4"),
            list.resources.map { it.url },
        )
    }
}
