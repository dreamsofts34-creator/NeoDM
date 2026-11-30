package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.CategoryEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6.2 (T022, SC-6.2, FR-626, contract §3.5): the suggestion
 * engine against the 50+ messy-filename set
 * (`src/test/resources/filename-test-set.md`, a copy of
 * `specs/011-phase-6-7/logs/filename-test-set.md` — keep the two in
 * sync; the log copy is the human record, this copy is the executable
 * set). Bar: ≥90% exact-or-acceptable, 0 auto-applies, 0 crashes.
 *
 * Exact = suggested name AND category match the row. Acceptable =
 * the name matches after normalising the " - " subtitle separator
 * (the engine may join a title and its subtitle with a space where
 * the set writes " - " — the title is kept, the dots are cleaned,
 * only the separator differs) and the category matches. A row that
 * fails either is listed in the assertion message so the gate can
 * see exactly which cases the rules miss.
 *
 * The engine is pure (no I/O, no Room, no network beyond the probe):
 * the source file is grep-checked below for any `android.` import or
 * Room reference, the `ForbiddenPermissionsTest` pattern.
 *
 * Tests first (T022 written before T024): this file does not compile
 * until `SuggestionEngine` exists — the TDD failure is the missing
 * type, not a red test run. No test execution in this chunk;
 * compile-check only, the combined Phase 6–7 gate runs the suite.
 */
class SuggestionEngineTest {

    /** The six seeded built-ins (Migrations.kt `seedPhase3ReferenceData`). */
    private fun seededCategories(): List<CategoryEntity> = listOf(
        CategoryEntity(id = 1, name = "General", extensions = "", targetFolder = "Download", isBuiltIn = true),
        CategoryEntity(id = 2, name = "Compressed", extensions = "zip,rar,7z,tar,gz", targetFolder = "Download/Compressed", isBuiltIn = true),
        CategoryEntity(id = 3, name = "Documents", extensions = "pdf,doc,docx,txt,epub", targetFolder = "Download/Documents", isBuiltIn = true),
        CategoryEntity(id = 4, name = "Music", extensions = "mp3,flac,ogg,m4a", targetFolder = "Music", isBuiltIn = true),
        CategoryEntity(id = 5, name = "Programs", extensions = "apk,exe,msi", targetFolder = "Download/Programs", isBuiltIn = true),
        CategoryEntity(id = 6, name = "Video", extensions = "mp4,mkv,webm,mov", targetFolder = "Movies", isBuiltIn = true),
    )

    private data class Row(
        val url: String,
        val contentDisposition: String?,
        val expectedName: String,
        val expectedFolder: String?,
        val reason: String,
    )

    private fun loadRows(): List<Row> {
        val text = javaClass.classLoader
            ?.getResourceAsStream("filename-test-set.md")
            ?.bufferedReader()?.readText()
            ?: error("filename-test-set.md missing from test resources")
        return text.lineSequence()
            .filter { it.startsWith("| https://") }
            .map { line ->
                val cells = line.trim().trim('|').split("|").map { it.trim() }
                require(cells.size == 5) { "malformed row: $line" }
                Row(
                    url = cells[0],
                    contentDisposition = cells[1].takeUnless { it == "-" },
                    expectedName = cells[2],
                    expectedFolder = cells[3].takeUnless { it == "-" },
                    reason = cells[4],
                )
            }
            .toList()
    }

    /** The " - " subtitle separator is a presentation detail, not a cleaning failure. */
    private fun normalise(name: String): String = name.replace(" - ", " ")

    @Test
    fun messyFilenameSetPassesAtNinetyPercent() {
        val rows = loadRows()
        assertTrue("the set must hold 50+ entries, found ${rows.size}", rows.size >= 50)
        val categories = seededCategories()
        var exact = 0
        var acceptable = 0
        val failures = mutableListOf<String>()
        for (row in rows) {
            val suggestion = SuggestionEngine.suggest(
                url = row.url,
                contentDisposition = row.contentDisposition,
                pageTitle = null,
                mimeType = null,
                categories = categories,
            )
            val name = suggestion.suggestedName
            val folder = suggestion.suggestedCategory?.name
            assertTrue("reason must never be blank (${row.url})", suggestion.reason.isNotBlank())
            val nameExact = name == row.expectedName
            val nameAcceptable = name != null && normalise(name) == normalise(row.expectedName)
            val folderOk = folder == row.expectedFolder
            when {
                nameExact && folderOk -> exact++
                nameAcceptable && folderOk -> acceptable++
                else -> failures +=
                    "${row.url} → got name=${name?.let { "\"$it\"" }} folder=$folder, " +
                        "want name=\"${row.expectedName}\" folder=${row.expectedFolder} (${row.reason})"
            }
        }
        val passed = exact + acceptable
        assertTrue(
            "pass rate ${passed}/${rows.size} (exact $exact, acceptable $acceptable) is below the 90% bar:\n" +
                failures.joinToString("\n"),
            passed * 100 >= rows.size * 90,
        )
    }

    @Test
    fun contentDispositionBeatsUrlAndTitleIsNeverInvented() {
        val categories = seededCategories()
        // A bare id URL with no title source: the name stays the bare
        // segment, the category is withheld — nothing is invented.
        val bare = SuggestionEngine.suggest(
            url = "https://dl.example.com/get?id=42",
            contentDisposition = null,
            pageTitle = null,
            mimeType = null,
            categories = categories,
        )
        assertEquals("get", bare.suggestedName)
        assertNull("no extension and no MIME — the category is withheld, never guessed", bare.suggestedCategory)
        // A page title is used only when neither the header nor the URL
        // yields a name; it never overrides a real name.
        val titled = SuggestionEngine.suggest(
            url = "https://example.com/",
            contentDisposition = null,
            pageTitle = "Some Page",
            mimeType = null,
            categories = categories,
        )
        assertEquals("Some Page", titled.suggestedName)
        assertNull(titled.suggestedCategory)
        val urlWins = SuggestionEngine.suggest(
            url = "https://files.example.com/movie.mp4",
            contentDisposition = null,
            pageTitle = "Some Page",
            mimeType = null,
            categories = categories,
        )
        assertEquals("movie.mp4", urlWins.suggestedName)
        assertEquals("Video", urlWins.suggestedCategory?.name)
    }

    @Test
    fun mimeTypeRescuesExtensionlessNames() {
        val categories = seededCategories()
        val video = SuggestionEngine.suggest(
            url = "https://dl.example.com/watch/abc123",
            contentDisposition = null,
            pageTitle = null,
            mimeType = "video/mp4",
            categories = categories,
        )
        assertEquals("Video", video.suggestedCategory?.name)
        // An unmapped MIME with no extension withholds the category.
        val image = SuggestionEngine.suggest(
            url = "https://img.example.com/photo",
            contentDisposition = null,
            pageTitle = null,
            mimeType = "image/jpeg",
            categories = categories,
        )
        assertNull(image.suggestedCategory)
    }

    @Test
    fun noCategoriesMeansNoCategorySuggestion() {
        // FR-627: gated on 3.1 + 3.2 existing. With no categories at
        // all the name is still cleaned, but the category is withheld.
        val suggestion = SuggestionEngine.suggest(
            url = "https://dl.example.com/Show.S01E02.720p.WEB-DL.mkv",
            contentDisposition = null,
            pageTitle = null,
            mimeType = null,
            categories = emptyList(),
        )
        assertEquals("Show S01E02.mkv", suggestion.suggestedName)
        assertNull(suggestion.suggestedCategory)
        assertNull(suggestion.suggestedFolder)
    }

    @Test
    fun suggestionEngineIsPure() {
        // The engine is a pure function: no Android framework, no
        // Room, no network — the suggestion can never auto-apply
        // anything because there is nothing to apply through.
        val source = File(
            "src/main/java/com/dreamsofts/neodm/engine/SuggestionEngine.kt",
        ).readText()
        assertTrue("no android.* import in SuggestionEngine.kt", "import android." !in source)
        assertTrue("no Room reference in SuggestionEngine.kt", "androidx.room" !in source)
        assertTrue("no DAO reference in SuggestionEngine.kt", "Dao" !in source)
    }
}
