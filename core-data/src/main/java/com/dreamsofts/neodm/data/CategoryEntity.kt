package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * One download category (Phase 3.2, data-model.md §1.1, FR-3.2-05/06).
 *
 * A category owns its publish folder ([targetFolder], a MediaStore
 * relative path such as `Download/Video`). Resolution order (contracts
 * §2.3): per-download category → extension match → General. A deleted
 * custom category falls back to General at read time; files are never
 * moved by a category delete.
 *
 * Created by `MIGRATION_3_4` (Phase 3 T007). Seeds the six built-ins:
 * General, Compressed, Documents, Music, Programs, Video.
 */
@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    /**
     * Comma-separated lowercase extensions, no dots (e.g.
     * `mp4,mkv,webm,mov`). Empty for General — it is the fallback, never
     * an extension match.
     */
    val extensions: String,
    /**
     * MediaStore relative path (e.g. `Download/Video`, `Music`,
     * `Movies`). Trusted seed/custom data, never a user-typed path at
     * publish time — validated at create/edit (no `..`, no absolute
     * path; see [CategoryRepository]).
     */
    val targetFolder: String,
    /** 1 for the six built-ins. */
    val isBuiltIn: Boolean = false,
) {
    companion object {
        /** Fallback category: unknown extensions and deleted categories resolve here. */
        const val GENERAL_NAME: String = "General"
    }
}

/** `categories` access (Phase 3.2). */
@Dao
interface CategoryDao {

    @Query("SELECT * FROM categories ORDER BY id ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY id ASC")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun get(id: Long): CategoryEntity?

    @Query("SELECT * FROM categories WHERE name = :name")
    suspend fun getByName(name: String): CategoryEntity?

    @Insert
    suspend fun insert(category: CategoryEntity): Long

    @Update
    suspend fun update(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun delete(id: Long)
}
