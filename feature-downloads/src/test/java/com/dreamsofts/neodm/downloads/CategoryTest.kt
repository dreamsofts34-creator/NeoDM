package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.CategoryEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Phase 3.2 (T022, SC-3.2.2): categories — the six built-ins resolve
 * by extension; a custom category can be created, renamed and
 * deleted; a deleted category falls back to General without moving
 * any file. Pure resolver assertions plus the repository's CRUD
 * (the fake from `AddDownloadTest`, seeded with General + Video).
 * No test execution in this chunk — compile-check only; the
 * combined Phase 3+4 gate runs the suite.
 */
class CategoryTest {

    private fun builtIns() = listOf(
        CategoryEntity(id = 1, name = "General", extensions = "", targetFolder = "Download"),
        CategoryEntity(
            id = 2,
            name = "Compressed",
            extensions = "zip,rar,7z,tar,gz",
            targetFolder = "Download/Compressed",
        ),
        CategoryEntity(
            id = 3,
            name = "Documents",
            extensions = "pdf,doc,docx,txt,epub",
            targetFolder = "Download/Documents",
        ),
        CategoryEntity(
            id = 4,
            name = "Music",
            extensions = "mp3,flac,ogg,m4a",
            targetFolder = "Music",
        ),
        CategoryEntity(
            id = 5,
            name = "Programs",
            extensions = "apk,exe,msi",
            targetFolder = "Download/Programs",
        ),
        CategoryEntity(
            id = 6,
            name = "Video",
            extensions = "mp4,mkv,webm,mov",
            targetFolder = "Movies",
        ),
    )

    @Test
    fun builtInsResolveByExtension() {
        val categories = builtIns()
        assertEquals("Video", CategoryResolver.resolve("movie.mp4", categories)?.name)
        assertEquals("Video", CategoryResolver.resolve("CLIP.MKV", categories)?.name)
        assertEquals("Compressed", CategoryResolver.resolve("archive.zip", categories)?.name)
        assertEquals("Documents", CategoryResolver.resolve("paper.pdf", categories)?.name)
        assertEquals("Music", CategoryResolver.resolve("song.mp3", categories)?.name)
        assertEquals("Programs", CategoryResolver.resolve("app.apk", categories)?.name)
        assertEquals("Documents", CategoryResolver.resolve("notes.txt", categories)?.name)
        assertEquals("General", CategoryResolver.resolve("weird.xyz", categories)?.name)
        assertEquals("General", CategoryResolver.resolve("noextension", categories)?.name)
        assertNull(CategoryResolver.resolve("movie.mp4", emptyList()))
    }

    @Test
    fun customCategoryCrudAndGeneralFallback() = runTest {
        val repo = AddDownloadTest.FakeCategoryRepository()
        val id = repo.insert(
            CategoryEntity(
                name = "Ebooks",
                extensions = "mobi,azw3",
                targetFolder = "Download/Ebooks",
            ),
        )
        var categories = repo.getAll()
        assertEquals("Ebooks", CategoryResolver.resolve("book.mobi", categories)?.name)
        repo.update(
            CategoryEntity(
                id = id,
                name = "Ebooks",
                extensions = "mobi,azw3,epub",
                targetFolder = "Download/Ebooks",
            ),
        )
        categories = repo.getAll()
        assertEquals("Ebooks", CategoryResolver.resolve("book.epub", categories)?.name)
        repo.delete(id)
        categories = repo.getAll()
        // The deleted category's files stay where they are; new
        // resolutions fall back to General.
        assertEquals("General", CategoryResolver.resolve("book.mobi", categories)?.name)
        assertEquals(2, repo.observeAll().first().size)
    }

    @Test
    fun deletedBuiltInFallsBackToGeneral() {
        val categories = builtIns().filter { it.name != "Video" }
        assertEquals("General", CategoryResolver.resolve("movie.mp4", categories)?.name)
    }
}
