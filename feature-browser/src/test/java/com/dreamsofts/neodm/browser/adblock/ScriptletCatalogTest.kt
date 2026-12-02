package com.dreamsofts.neodm.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the scriptlet / redirect catalog (spec 025 Batch C,
 * §7.4): our OWN scriptlets (AdGuard's are GPL-3.0 and are NOT
 * shipped) and the `noop.*` redirect resources.
 */
class ScriptletCatalogTest {

    @Test
    fun `every scriptlet is our own code with a function name`() {
        val scriptlets = ScriptletCatalog.all.values.filter { it.kind == "scriptlet" }.distinct()
        assertTrue(scriptlets.isNotEmpty())
        for (entry in scriptlets) {
            assertTrue(entry.functionName.isNotBlank())
            assertTrue(entry.scriptlet.isNotBlank())
            // Ours are all safe stubs — none needs a trusted context.
            assertEquals(false, entry.requiresTrust)
        }
        // The defusers and the analytics stubs are present.
        assertNotNull(ScriptletCatalog.find("window-open-defuser"))
        assertNotNull(ScriptletCatalog.find("noeval"))
        assertNotNull(ScriptletCatalog.find("nobab"))
        assertNotNull(ScriptletCatalog.find("google-analytics"))
        assertNotNull(ScriptletCatalog.find("googletagmanager-gtm"))
        assertNotNull(ScriptletCatalog.find("googlesyndication-adsbygoogle"))
    }

    @Test
    fun `aliases resolve to the same entry`() {
        assertEquals(
            ScriptletCatalog.find("window-open-defuser"),
            ScriptletCatalog.find("nowoif"),
        )
        assertEquals(
            ScriptletCatalog.find("noopjs"),
            ScriptletCatalog.find("noop.js"),
        )
    }

    @Test
    fun `redirect resources exist with the right MIME types`() {
        val js = ScriptletCatalog.redirectResource("noopjs")
        assertNotNull(js)
        assertEquals("application/javascript", js!!.second)
        assertEquals(0, js.first.size)
        val css = ScriptletCatalog.redirectResource("noopcss")
        assertEquals("text/css", css!!.second)
        val frame = ScriptletCatalog.redirectResource("noopframe")
        assertEquals("text/html", frame!!.second)
        assertTrue(frame.first.isNotEmpty())
        val gif = ScriptletCatalog.redirectResource("noop-1x1.gif")
        assertEquals("image/gif", gif!!.second)
        assertTrue(gif.first.isNotEmpty())
        // The GIF header is a real GIF89a 1x1.
        assertEquals(0x47, gif.first[0].toInt())
        assertEquals(0x49, gif.first[1].toInt())
        assertEquals(0x46, gif.first[2].toInt())
        val png = ScriptletCatalog.redirectResource("noop-1x1.png")
        assertEquals("image/png", png!!.second)
        assertTrue(png.first.isNotEmpty())
        val click2load = ScriptletCatalog.redirectResource("click2load")
        assertEquals("text/html", click2load!!.second)
        assertTrue(String(click2load.first).contains("Load content"))
    }

    @Test
    fun `unknown redirect names return null`() {
        assertNull(ScriptletCatalog.redirectResource("does-not-exist"))
        // A scriptlet is not a redirect resource.
        assertNull(ScriptletCatalog.redirectResource("window-open-defuser"))
    }

    @Test
    fun `vast and vmap stubs are minimal valid XML`() {
        for (name in listOf("noopvast02.xml", "noopvast03.xml", "noopvast04.xml")) {
            val (bytes, mime) = ScriptletCatalog.redirectResource(name)!!
            assertEquals("text/xml", mime)
            assertTrue(String(bytes).contains("<VAST"))
        }
        for (name in listOf("noopvmap01.xml", "noop-vmap1.0.xml")) {
            val (bytes, mime) = ScriptletCatalog.redirectResource(name)!!
            assertEquals("text/xml", mime)
            assertTrue(String(bytes).contains("VMAP"))
        }
    }

    @Test
    fun `placeholder images are real PNGs of the right size`() {
        for ((name, w, h) in listOf(
            Triple("2x2.png", 2, 2),
            Triple("32x32.png", 32, 32),
            Triple("3x2.png", 3, 2),
        )) {
            val (bytes, mime) = ScriptletCatalog.redirectResource(name)!!
            assertEquals("image/png", mime)
            assertTrue(bytes.isNotEmpty())
            // The IHDR width/height are the first 8 payload bytes.
            val width = ((bytes[16].toInt() and 0xFF) shl 24) or ((bytes[17].toInt() and 0xFF) shl 16) or
                ((bytes[18].toInt() and 0xFF) shl 8) or (bytes[19].toInt() and 0xFF)
            val height = ((bytes[20].toInt() and 0xFF) shl 24) or ((bytes[21].toInt() and 0xFF) shl 16) or
                ((bytes[22].toInt() and 0xFF) shl 8) or (bytes[23].toInt() and 0xFF)
            assertEquals(w, width)
            assertEquals(h, height)
        }
        val (mp3, mp3Mime) = ScriptletCatalog.redirectResource("noop-0.1s.mp3")!!
        assertEquals("audio/mp3", mp3Mime)
        assertEquals(0, mp3.size)
        val (mp4, mp4Mime) = ScriptletCatalog.redirectResource("noop-1s.mp4")!!
        assertEquals("video/mp4", mp4Mime)
        assertEquals(0, mp4.size)
    }

    @Test
    fun `the catalog carries no AdGuard code marker`() {
        // Our scriptlets are short stubs written here; AdGuard's
        // scriptlets carry their own header/function names. The
        // catalog must not contain them.
        val allCode = ScriptletCatalog.all.values.joinToString("\n") { it.scriptlet }
        assertFalse(allCode.contains("AdGuard"))
        assertFalse(allCode.contains("adguard"))
    }
}
