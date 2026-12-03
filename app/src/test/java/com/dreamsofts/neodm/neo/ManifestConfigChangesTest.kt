package com.dreamsofts.neodm.neo

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element

/**
 * Spec 025 gap fix (§24, 2026-12-03): `configChanges` must match
 * 1DM's list exactly on every browser activity, and the
 * `<application>` element must declare `largeHeap="true"` and
 * `hardwareAccelerated="true"` (1DM §24 parity).
 *
 * The old manifest declared
 * `orientation|screenSize|screenLayout|keyboardHidden|smallestScreenSize|density|layoutDirection`
 * on MainActivity (and nothing on BrowserActivity): it missed
 * `keyboard` and `uiMode`, so a dark/light change recreated the
 * browser activity instead of being handled in place, and it added
 * `density|layoutDirection`, which 1DM does not declare. This test
 * parses the source manifest and pins the exact value (string
 * equality, not a subset check — an extra or missing flag fails it)
 * on both browser activities.
 *
 * The flags test pins both attributes on `<application>` by exact
 * string equality: `largeHeap` defaults false, so an omitted value
 * is a real parity gap (a browser hosting WebView is exactly the
 * case largeHeap exists for — the larger ceiling is a tradeoff the
 * phone verdict confirms, not a free win); `hardwareAccelerated`
 * defaults true since API 14, so declaring it is parity with no
 * behaviour change.
 */
class ManifestConfigChangesTest {

    companion object {
        /** 1DM's exact set (FEATURE_MAP §24), in 1DM's order. */
        const val EXPECTED =
            "keyboard|keyboardHidden|orientation|screenLayout|uiMode|screenSize|smallestScreenSize"

        /** Activities that host browser UI and must declare the set. */
        val BROWSER_ACTIVITIES = setOf(".MainActivity", "com.dreamsofts.neodm.browser.BrowserActivity")
    }

    private fun findManifest(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            val current = dir ?: return@repeat
            val direct = File(current, "src/main/AndroidManifest.xml")
            if (direct.isFile) return direct
            val appModule = File(current, "app/src/main/AndroidManifest.xml")
            if (appModule.isFile) return appModule
            dir = current.parentFile
        }
        fail("AndroidManifest.xml not found under user.dir=${System.getProperty("user.dir")}")
        error("unreachable")
    }

    @Test
    fun `every browser activity declares exactly 1DM configChanges set`() {
        val manifest = findManifest()
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val activities = doc.getElementsByTagName("activity")
        val found = mutableMapOf<String, String?>()
        for (i in 0 until activities.length) {
            val el = activities.item(i) as Element
            val name = el.getAttributeNS("http://schemas.android.com/apk/res/android", "name")
            if (name in BROWSER_ACTIVITIES) {
                found[name] = el.getAttributeNS(
                    "http://schemas.android.com/apk/res/android",
                    "configChanges",
                )
            }
        }
        assertEquals(
            "browser activities in the manifest",
            BROWSER_ACTIVITIES,
            found.keys,
        )
        for ((name, value) in found) {
            assertTrue("$name must declare configChanges", !value.isNullOrBlank())
            assertEquals("$name configChanges must match 1DM exactly", EXPECTED, value)
        }
    }

    @Test
    fun `application declares largeHeap and hardwareAccelerated exactly`() {
        val manifest = findManifest()
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val applications = doc.getElementsByTagName("application")
        assertEquals("exactly one <application> in the manifest", 1, applications.length)
        val app = applications.item(0) as Element
        val ns = "http://schemas.android.com/apk/res/android"
        assertEquals(
            "largeHeap must be true (1DM §24 parity; phone verdict confirms the tradeoff)",
            "true",
            app.getAttributeNS(ns, "largeHeap"),
        )
        assertEquals(
            "hardwareAccelerated must be true (1DM §24 parity)",
            "true",
            app.getAttributeNS(ns, "hardwareAccelerated"),
        )
    }
}
