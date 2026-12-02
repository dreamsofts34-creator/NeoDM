package com.dreamsofts.neodm.fulguris.pipeline

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 Batch B (§2 step 11): the extension-based resource-type
 * hint. Pure Kotlin — no Android calls.
 */
@RunWith(RobolectricTestRunner::class)
class ResourceTypeHintTest {

    @Test
    fun `scripts by extension`() {
        assertEquals(ResourceTypeHint.SCRIPT, ResourceTypeHint.fromUrl("https://x.com/app.js"))
        assertEquals(ResourceTypeHint.SCRIPT, ResourceTypeHint.fromUrl("https://x.com/app.mjs?v=2"))
        assertEquals(ResourceTypeHint.SCRIPT, ResourceTypeHint.fromUrl("https://x.com/app.cjs#frag"))
    }

    @Test
    fun `stylesheets by extension`() {
        assertEquals(ResourceTypeHint.STYLESHEET, ResourceTypeHint.fromUrl("https://x.com/main.css"))
    }

    @Test
    fun `images by extension`() {
        assertEquals(ResourceTypeHint.IMAGE, ResourceTypeHint.fromUrl("https://x.com/a.png"))
        assertEquals(ResourceTypeHint.IMAGE, ResourceTypeHint.fromUrl("https://x.com/a.webp"))
        assertEquals(ResourceTypeHint.IMAGE, ResourceTypeHint.fromUrl("https://x.com/a.svg"))
    }

    @Test
    fun `media by extension including playlists and fragments`() {
        assertEquals(ResourceTypeHint.MEDIA, ResourceTypeHint.fromUrl("https://x.com/v.mp4"))
        assertEquals(ResourceTypeHint.MEDIA, ResourceTypeHint.fromUrl("https://x.com/hls.m3u8"))
        assertEquals(ResourceTypeHint.MEDIA, ResourceTypeHint.fromUrl("https://x.com/dash.mpd"))
        assertEquals(ResourceTypeHint.MEDIA, ResourceTypeHint.fromUrl("https://x.com/seg0.ts"))
        assertEquals(ResourceTypeHint.MEDIA, ResourceTypeHint.fromUrl("https://x.com/seg0.m4s"))
        assertEquals(ResourceTypeHint.MEDIA, ResourceTypeHint.fromUrl("https://x.com/a.mp3"))
    }

    @Test
    fun `documents by extension`() {
        assertEquals(ResourceTypeHint.DOCUMENT, ResourceTypeHint.fromUrl("https://x.com/page.html"))
        assertEquals(ResourceTypeHint.DOCUMENT, ResourceTypeHint.fromUrl("https://x.com/page.php?id=1"))
    }

    @Test
    fun `fonts by extension`() {
        assertEquals(ResourceTypeHint.FONT, ResourceTypeHint.fromUrl("https://x.com/f.woff2"))
    }

    @Test
    fun `unknown and extension-less urls are OTHER`() {
        assertEquals(ResourceTypeHint.OTHER, ResourceTypeHint.fromUrl("https://x.com/api/data"))
        assertEquals(ResourceTypeHint.OTHER, ResourceTypeHint.fromUrl("https://x.com/file.xyz"))
        assertEquals(ResourceTypeHint.OTHER, ResourceTypeHint.fromUrl("https://x.com/"))
        assertEquals(ResourceTypeHint.OTHER, ResourceTypeHint.fromUrl("not a url"))
    }

    @Test
    fun `matching is case-insensitive and ignores query and fragment`() {
        assertEquals(ResourceTypeHint.SCRIPT, ResourceTypeHint.fromUrl("https://x.com/APP.JS?x=1#y"))
        assertEquals(ResourceTypeHint.IMAGE, ResourceTypeHint.fromUrl("https://x.com/A.PNG"))
    }
}
