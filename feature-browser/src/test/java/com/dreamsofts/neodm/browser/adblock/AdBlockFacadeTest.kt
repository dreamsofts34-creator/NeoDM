package com.dreamsofts.neodm.browser.adblock

import android.content.SharedPreferences
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the AdBlock facade (spec 025 Batch C, §7): the
 * 1DM-shaped API over a fake store (no Room, no network) — start /
 * seed / compile, the network decision, the loadurl skip, the
 * download decision, whitelist / manual / temp, page state, and the
 * cosmetic version.
 */
class AdBlockFacadeTest {

    private class FakePreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        override fun getAll(): Map<String, *> = data.toMap()
        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            @Suppress("UNCHECKED_CAST") (data[key] as? Set<String> ?: defValues)

        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor = apply { pending[key] = values }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }
            override fun clear(): SharedPreferences.Editor = apply { pending.clear(); removals += data.keys }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                data.putAll(pending)
                removals.forEach { data.remove(it) }
            }
        }
    }

    private class FakeStore(override val filterDir: File) : AdBlockStore {
        var sourcesList: MutableList<FilterSourceEntity> = FilterListSeed.seedRows().toMutableList()
        val whitelistSet = mutableListOf<String>()
        val manualList = mutableListOf<ManualFilterEntity>()
        private var nextId = 1L

        override suspend fun sources(): List<FilterSourceEntity> = sourcesList.toList()
        override suspend fun setEnabled(uuid: String, enabled: Boolean) {
            sourcesList = sourcesList.map { if (it.uuid == uuid) it.copy(enabled = enabled) else it }.toMutableList()
        }

        override suspend fun setLocalPath(uuid: String, localPath: String?) {
            sourcesList = sourcesList.map { if (it.uuid == uuid) it.copy(localPath = localPath) else it }.toMutableList()
        }

        override suspend fun seedIfEmpty() {
            if (sourcesList.isEmpty()) sourcesList = FilterListSeed.seedRows().toMutableList()
        }

        override suspend fun whitelist(): List<String> = whitelistSet.toList()
        override suspend fun addWhitelist(host: String) {
            if (host !in whitelistSet) whitelistSet += host
        }

        override suspend fun removeWhitelist(host: String) {
            whitelistSet -= host
        }

        override suspend fun manualFilters(): List<ManualFilterEntity> = manualList.toList()
        override suspend fun addManualFilter(text: String, kind: String): Long {
            val id = nextId++
            manualList += ManualFilterEntity(id = id, text = text, kind = kind, createdAt = 0)
            return id
        }

        override suspend fun deleteManualFilter(id: Long) {
            manualList.removeAll { it.id == id }
        }

        override suspend fun deleteManualFilterByText(text: String, kind: String) {
            manualList.removeAll { it.text == text && it.kind == kind }
        }
    }

    private val ownList = "||ads.example.com^\n||doubleclick.net^\n*://tracker.example.com/out*\$loadurl=https://example.com\n"

    private fun facade(filterDir: File, store: FakeStore): AdBlock {
        return AdBlock(
            store = store,
            prefs = FilterPrefs(FakePreferences()),
            fetch = { throw IllegalStateException("no network in tests") },
            ownListText = { ownList },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
    }

    private fun await(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("condition not met in ${timeoutMs}ms", condition())
    }

    @Test
    fun `start seeds and compiles the own list`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            assertEquals(21, adBlock.uiState.value.lists.size)
            val decision = adBlock.getNetworkResponse(
                "https://news.example.com/", "https://ads.example.com/banner.js",
                true, false,
            )
            assertTrue(decision is AdBlockDecision.Blocked)
            assertEquals("||ads.example.com^", (decision as AdBlockDecision.Blocked).rule)
            assertEquals(BlockResponseKind.EMPTY, decision.responseKind)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `main-frame block carries the block page kind`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            val decision = adBlock.getNetworkResponse(
                "https://news.example.com/", "https://ads.example.com/",
                true, true,
            )
            assertTrue(decision is AdBlockDecision.Blocked)
            assertEquals(BlockResponseKind.BLOCK_PAGE, (decision as AdBlockDecision.Blocked).responseKind)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `loadurl skip target resolves`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            assertEquals(
                "https://example.com",
                adBlock.getUrlSkipTarget("tab-1", "https://tracker.example.com/out?u=1", false),
            )
            assertEquals(
                "https://example.com",
                adBlock.getLoadUrlResponse("tab-1", "https://tracker.example.com/out?u=1", "https://tracker.example.com/out?u=1"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `loadurl skip target resolves with the real page url (Gap 12)`() = runBlocking {
        // The 4-arg form passes the page the navigation came FROM
        // (here a news page) as the rule-matching context, instead
        // of the tracker URL as its own page. The fixture rule has
        // no domain restriction, so the target is the same — the
        // point is the page URL is threaded, not dropped.
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            assertEquals(
                "https://example.com",
                adBlock.getUrlSkipTarget(
                    "tab-1", "https://tracker.example.com/out?u=1",
                    "https://news.example.com/article", false,
                ),
            )
            assertEquals(
                adBlock.getUrlSkipTarget("tab-1", "https://tracker.example.com/out?u=1", false),
                adBlock.getUrlSkipTarget(
                    "tab-1", "https://tracker.example.com/out?u=1",
                    "https://tracker.example.com/out?u=1", false,
                ),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `whitelist exempts a page`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            assertTrue(adBlock.isBlockAd("https://news.example.com/"))
            adBlock.addWhiteList("news.example.com")
            await { !adBlock.isBlockAd("https://news.example.com/") }
            assertTrue(adBlock.isBlockAd("https://other.com/"))
            adBlock.removeWhiteList("news.example.com")
            await { adBlock.isBlockAd("https://news.example.com/") }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `manual rule and host block, temp rule is session-only`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            adBlock.addManualRule("||manual.example.com^")
            await {
                adBlock.getNetworkResponse("https://news.example.com/", "https://manual.example.com/x.js", true, false) is AdBlockDecision.Blocked
            }
            adBlock.addDomainToManualEngineHosts("hosted.example.org")
            await {
                adBlock.getNetworkResponse("https://news.example.com/", "https://hosted.example.org/x", true, false) is AdBlockDecision.Blocked
            }
            adBlock.addFilterToTempEngine("||temp.example.com^")
            await {
                adBlock.getNetworkResponse("https://news.example.com/", "https://temp.example.com/x.js", true, false) is AdBlockDecision.Blocked
            }
            // The temp rule was never persisted.
            assertTrue(store.manualList.none { it.text == "||temp.example.com^" })
            assertTrue(store.manualList.any { it.text == "||manual.example.com^" })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `download decision blocks a download URL`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            val blocked = adBlock.getDownloadResponse(true, "tab-1", "https://news.example.com/", "https://ads.example.com/file.zip")
            assertTrue(blocked is AdBlockDecision.Blocked)
            val allowed = adBlock.getDownloadResponse(true, "tab-1", "https://news.example.com/", "https://cdn.example.com/file.zip")
            assertTrue(allowed is AdBlockDecision.Allowed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `page state counts blocks and clears`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            adBlock.newPageState("tab-1")
            adBlock.getNetworkResponse(
                "tab-1", "https://news.example.com/", "https://ads.example.com/a.js",
                true, false, false, "GET", FilterResourceType.SCRIPT,
            )
            adBlock.getNetworkResponse(
                "tab-1", "https://news.example.com/", "https://doubleclick.net/b.js",
                true, false, false, "GET", FilterResourceType.SCRIPT,
            )
            assertEquals(2, adBlock.currentPageState("tab-1")?.blockedCount)
            adBlock.clearPageState("tab-1")
            assertEquals(null, adBlock.currentPageState("tab-1"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `cosmetic version is set after start`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            // The cosmetic version is set lazily, on the first
            // resolution (not in start()): resolving first, then the
            // version is set.
            assertTrue(adBlock.getCosmeticsFilters("https://news.example.com/").isEmpty())
            assertTrue(adBlock.getCompletedCosmeticEngineLoadVersion() >= 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `allow once adds a session-only exception and the page loads`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            val blocked = adBlock.getNetworkResponse(
                "https://ads.example.com/", "https://ads.example.com/",
                true, true,
            )
            assertTrue(blocked is AdBlockDecision.Blocked)
            assertTrue(adBlock.addTempExceptionAndWait("https://ads.example.com/"))
            val allowed = adBlock.getNetworkResponse(
                "https://ads.example.com/", "https://ads.example.com/",
                true, true,
            )
            assertTrue(allowed is AdBlockDecision.Allowed)
            // Session-only: nothing was persisted.
            assertTrue(store.manualList.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `whitelist and wait exempts the site`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            assertTrue(adBlock.isBlockAd("https://ads.example.com/"))
            adBlock.addWhiteListAndWait("ads.example.com")
            assertFalse(adBlock.isBlockAd("https://ads.example.com/"))
            assertTrue(store.whitelistSet.contains("ads.example.com"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `disabling the own list stops blocking`() = runBlocking {
        val dir = Files.createTempDirectory("neodm-facade-test").toFile()
        try {
            val store = FakeStore(dir)
            val adBlock = facade(dir, store)
            adBlock.start()
            adBlock.setListEnabled(FilterListSeed.NEODM_OWN_UUID, false)
            await {
                adBlock.getNetworkResponse("https://news.example.com/", "https://ads.example.com/banner.js", true, false) is AdBlockDecision.Allowed
            }
            assertFalse(adBlock.uiState.value.lists.first { it.uuid == FilterListSeed.NEODM_OWN_UUID }.enabled)
        } finally {
            dir.deleteRecursively()
        }
    }
}
