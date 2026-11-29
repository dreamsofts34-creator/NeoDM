package com.dreamsofts.neodm.data

import kotlinx.coroutines.flow.Flow

/**
 * Repository over [CategoryDao] (Phase 3.2, FR-3.2-02/06, T009):
 * categories map a file extension to a publish folder. The six built-ins
 * (General, Compressed, Documents, Music, Programs, Video) are seeded by
 * the v3→v4 migration; the user may add, rename, or delete custom ones.
 *
 * Deleting a category never moves or deletes files: rows that pointed
 * at it resolve to General at read time ([CategoryResolver] in
 * `:feature-downloads` owns that fallback). Only the target folder is
 * validated here — the extension list is free-form lowercase text.
 *
 * The interface is what `:feature-downloads` depends on;
 * [RoomCategoryRepository] is the Room-backed implementation.
 */
interface CategoryRepository {
    fun observeAll(): Flow<List<CategoryEntity>>
    suspend fun getAll(): List<CategoryEntity>
    suspend fun get(id: Long): CategoryEntity?
    suspend fun getByName(name: String): CategoryEntity?
    suspend fun insert(category: CategoryEntity): Long
    suspend fun update(category: CategoryEntity)

    /**
     * Deletes a category. Download rows are left untouched — a row whose
     * `categoryId` no longer resolves falls back to General at read
     * time. Built-ins can be deleted here too (the UI hides that
     * action); the fallback is what keeps the list correct.
     */
    suspend fun delete(id: Long)
}

class RoomCategoryRepository internal constructor(
    private val db: NeoDMDatabase,
) : CategoryRepository {
    private val categories get() = db.categoryDao()

    override fun observeAll(): Flow<List<CategoryEntity>> = categories.observeAll()
    override suspend fun getAll(): List<CategoryEntity> = categories.getAll()
    override suspend fun get(id: Long): CategoryEntity? = categories.get(id)
    override suspend fun getByName(name: String): CategoryEntity? = categories.getByName(name)

    override suspend fun insert(category: CategoryEntity): Long {
        validateCategory(category)
        return categories.insert(category)
    }

    override suspend fun update(category: CategoryEntity) {
        validateCategory(category)
        categories.update(category)
    }

    override suspend fun delete(id: Long) {
        categories.delete(id)
    }

    companion object {
        /**
         * Category validation (FR-3.2-06): the name is user-facing and
         * must be non-blank; the target folder is a MediaStore relative
         * path — it must be relative (no leading `/`), must not escape
         * its root (no `..` segment), and must have no empty segments
         * (no `//`, no trailing `/`). It is NOT restricted to `Download/`
         * — Music and Movies are legitimate top-level publish targets
         * (the Video built-in publishes to `Movies`).
         */
        fun validateCategory(category: CategoryEntity) {
            require(category.name.isNotBlank()) { "Category name must not be blank" }
            val folder = category.targetFolder
            require(folder.isNotBlank()) { "Category targetFolder must not be blank" }
            require(!folder.startsWith("/")) {
                "targetFolder must be relative, got '$folder'"
            }
            val segments = folder.split("/")
            require(segments.none { it.isEmpty() }) {
                "targetFolder must not contain empty segments, got '$folder'"
            }
            require(segments.none { it == ".." }) {
                "targetFolder must not contain '..', got '$folder'"
            }
        }
    }
}
