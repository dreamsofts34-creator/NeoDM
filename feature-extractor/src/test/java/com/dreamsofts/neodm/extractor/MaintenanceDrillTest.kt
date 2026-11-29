package com.dreamsofts.neodm.extractor

import com.dreamsofts.neodm.extractor.sites.ArchiveOrgExtractor
import com.dreamsofts.neodm.extractor.sites.FramatubeExtractor
import com.dreamsofts.neodm.extractor.sites.WikimediaCommonsExtractor
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simulated site-break maintenance drill (Phase 5.7, T142, FR-546 /
 * FR-547, SC-5.7): a site break is fixed by rehearsal, not by panic.
 *
 * The drill rehearses the checklist
 * (`logs/extractor-maintenance-checklist.md`) end-to-end against the
 * real extractors, with a simulated break: Framatube renames its API
 * fields (`files` → `mediaFiles`, `streamingPlaylists` →
 * `streamLists` — the `framatube-video-v2.json` fixture). The drill
 * pins three properties: the break is detected and isolated to the
 * one extractor; the fix touches that extractor only and restores
 * its contract; the fix surface is one file.
 *
 * The "fix" here is a subclass override of `parseResponse` that
 * accepts both the old and the new field names — the shape the real
 * fix takes as a direct edit in `FramatubeExtractor.kt`. The test
 * pins the drill's properties, not a code change; the production fix
 * is the same one-file change, and the gate re-runs these contract
 * tests after it lands.
 *
 * Executed once in the Phase 5 verification gate (one-test-pass
 * workflow); this file is the rehearsal automation, not a run.
 */
class MaintenanceDrillTest {

    private class MapFetcher(
        private val responses: Map<String, String>,
    ) : ManifestFetcher {
        override suspend fun fetchText(
            url: String,
            context: ExtractContext,
        ): FetchResult {
            val text = responses[url] ?: return FetchResult.Err("no fixture for $url")
            return FetchResult.Ok(text)
        }
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("sites/$name")) {
            "missing fixture sites/$name"
        }.bufferedReader().use { it.readText() }

    /** The one-extractor fix, as a subclass override (see class KDoc). */
    private class FixedFramatubeExtractor(fetcher: ManifestFetcher) :
        FramatubeExtractor(fetcher) {
        override fun parseResponse(pageUrl: String, jsonText: String): ExtractResult {
            val normalized = jsonText
                .replace("\"mediaFiles\"", "\"files\"")
                .replace("\"streamLists\"", "\"streamingPlaylists\"")
            return super.parseResponse(pageUrl, normalized)
        }
    }

    private val context = ExtractContext()
    private val framatubeUrl =
        "https://framatube.org/w/11111111-2222-3333-4444-555555555555"
    private val framatubeApi =
        "https://framatube.org/api/v1/videos/11111111-2222-3333-4444-555555555555"

    private fun brokenFetcher() = MapFetcher(
        mapOf(
            "https://archive.org/metadata/neodm-test-video" to
                fixture("archive-metadata.json"),
            "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
                "&prop=imageinfo&iiprop=url%7Csize%7Cmime" +
                "&titles=File%3ANeodmTest.webm" to
                fixture("wikimedia-imageinfo.json"),
            framatubeApi to fixture("framatube-video-v2.json"),
        ),
    )

    @Test
    fun `drill - a site break is detected and isolated to one extractor`() = runTest {
        val fetcher = brokenFetcher()
        val archive = ArchiveOrgExtractor(fetcher).extract(
            "https://archive.org/details/neodm-test-video",
            context,
        )
        val wiki = WikimediaCommonsExtractor(fetcher).extract(
            "https://commons.wikimedia.org/wiki/File:NeodmTest.webm",
            context,
        )
        val frama = FramatubeExtractor(fetcher).extract(framatubeUrl, context)
        assertTrue("archive must still succeed", archive is ExtractResult.Success)
        assertTrue("wikimedia must still succeed", wiki is ExtractResult.Success)
        assertTrue(
            "framatube must fail on the changed API shape",
            frama is ExtractResult.Error,
        )
    }

    @Test
    fun `drill - the fix touches one extractor only and restores the contract`() =
        runTest {
            val fetcher = brokenFetcher()
            // The fix: only the framatube extractor changes shape.
            val fixed = FixedFramatubeExtractor(fetcher).extract(framatubeUrl, context)
            assertTrue(fixed is ExtractResult.Success)
            val success = fixed as ExtractResult.Success
            assertEquals("Framatube Test Clip", success.title)
            assertEquals(1, success.streams.size)
            assertEquals("1080p", success.streams[0].qualityLabel)
            assertEquals(1, success.manifests.size)
            assertEquals(ManifestKind.HLS, success.manifests[0].kind)
            // The other two sites are untouched by the fix — their
            // contracts still pass on the same fixtures.
            val archive = ArchiveOrgExtractor(fetcher).extract(
                "https://archive.org/details/neodm-test-video",
                context,
            )
            val wiki = WikimediaCommonsExtractor(fetcher).extract(
                "https://commons.wikimedia.org/wiki/File:NeodmTest.webm",
                context,
            )
            assertTrue(archive is ExtractResult.Success)
            assertTrue(wiki is ExtractResult.Success)
        }

    @Test
    fun `drill - the framatube fix surface is one production file`() {
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException(
                "Project root (settings.gradle.kts) not found above user.dir",
            )
        val tree = File(projectRoot, "feature-extractor/src/main")
        require(tree.isDirectory) { "Missing source tree: $tree" }
        val referencing = tree.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("framatube.org") }
            .map { it.relativeTo(projectRoot).path }
            .toList()
        assertEquals(
            "Only one production file may reference framatube.org — " +
                "a fix for that site touches one file",
            listOf(
                "feature-extractor/src/main/java/com/dreamsofts/neodm/extractor/" +
                    "sites/FramatubeExtractor.kt",
            ),
            referencing,
        )
    }
}
