package com.dreamsofts.neodm.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the list seed (spec 025 Batch C, §7): the same 20
 * public lists 1DM seeds, with their EXACT public URLs (FEATURE_MAP
 * §7), plus NeoDM's own list — and the licence verdicts that decide
 * which ones ship enabled.
 */
class FilterListSeedTest {

    @Test
    fun `seed has the 20 public lists plus our own`() {
        val rows = FilterListSeed.seedRows()
        assertEquals(21, rows.size)
        // The order is the FEATURE_MAP §7 order (1–20) + our own list (21).
        assertEquals("https://www.apps2sd.info/idm/filters.txt", rows[0].sourceUrl)
        assertEquals("https://easylist.to/easylist/easylist.txt", rows[1].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt", rows[2].sourceUrl)
        assertEquals("https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.txt", rows[3].sourceUrl)
        assertEquals("https://easylist.to/easylist/easyprivacy.txt", rows[4].sourceUrl)
        assertEquals("https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext", rows[5].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/reek/anti-adblock-killer/master/anti-adblock-killer-filters.txt", rows[6].sourceUrl)
        assertEquals("https://easylist-downloads.adblockplus.org/antiadblockfilters.txt", rows[7].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt", rows[8].sourceUrl)
        assertEquals("https://filters.adtidy.org/extension/ublock/filters/11.txt", rows[9].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badware.txt", rows[10].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/privacy.txt", rows[11].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/resource-abuse.txt", rows[12].sourceUrl)
        assertEquals("https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-online.txt", rows[13].sourceUrl)
        assertEquals("https://filters.adtidy.org/extension/ublock/filters/14.txt", rows[14].sourceUrl)
        assertEquals("https://secure.fanboy.co.nz/fanboy-annoyance.txt", rows[15].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/annoyances-others.txt", rows[16].sourceUrl)
        assertEquals("https://secure.fanboy.co.nz/fanboy-cookiemonster.txt", rows[17].sourceUrl)
        assertEquals("https://abp.oisd.nl", rows[18].sourceUrl)
        assertEquals("https://raw.githubusercontent.com/bogachenko/fuckfuckadblock/master/fuckfuckadblock.txt", rows[19].sourceUrl)
        assertEquals(FilterListSeed.NEODM_OWN_UUID, rows[20].uuid)
        assertEquals("local", rows[20].sourceType)
    }

    @Test
    fun `exactly five lists ship enabled (the licence-verified ones)`() {
        val enabled = FilterListSeed.seedRows().filter { it.enabled }
        assertEquals(
            setOf("urlhaus-malicious", "fanboy-annoyance", "easylist-cookie", "ffadblock", FilterListSeed.NEODM_OWN_UUID),
            enabled.map { it.uuid }.toSet(),
        )
    }

    @Test
    fun `copyleft and unverified lists ship disabled`() {
        val rows = FilterListSeed.seedRows().associateBy { it.uuid }
        for (uuid in listOf(
            "1dm-filters", "easylist", "ublock-filters", "adguard-base", "easyprivacy",
            "peter-lowe", "aaklist", "adblock-warning-removal", "ublock-unbreak",
            "adguard-mobile-ads", "ublock-badware", "ublock-privacy", "ublock-resource-abuse",
            "adguard-annoyances", "ublock-annoyances", "oisd-full",
        )) {
            assertEquals("list $uuid must ship disabled", false, rows[uuid]?.enabled)
        }
        // Every disabled list names its licence verdict (never a silent gap).
        for (row in FilterListSeed.seedRows().filter { !it.enabled }) {
            assertTrue("list ${row.uuid} needs a licence verdict", row.licence.isNotBlank())
        }
    }

    @Test
    fun `legacy UUID migration is a no-op (no legacy UUIDs exist)`() {
        assertTrue(FilterListMigration.legacyUuidToUrl.isEmpty())
        assertNull(FilterListMigration.migrateLegacyUuid("1dm-filters"))
        assertNull(FilterListMigration.migrateLegacyUuid("anything"))
    }

    @Test
    fun `uuids are unique and order ids are 1-based and contiguous`() {
        val rows = FilterListSeed.seedRows()
        assertEquals(rows.size, rows.map { it.uuid }.toSet().size)
        assertEquals((1..rows.size).toList(), rows.map { it.orderId })
    }
}
