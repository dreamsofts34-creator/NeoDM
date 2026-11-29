package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.data.CategoryEntity

/**
 * Phase 3.2 (T023, FR-3.2-05/06/07): extension → category. Pure and
 * JVM-testable; it reads the seeded / custom categories through a
 * plain list, so the add sheet (T016's extension default) and the
 * categories screen share one rule.
 *
 * A deleted category never strands a row: resolution falls back to
 * General at read time, without moving any file (SC-3.2.2).
 */
object CategoryResolver {

    /** The extension of a file name, lowercased — null when there is none. */
    fun extensionOf(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return null
        return fileName.substring(dot + 1).lowercase()
    }

    /**
     * Resolves the category for [fileName] (extension match against
     * each category's comma-separated list, case-insensitive). No
     * match — or no extension — resolves to General; with no
     * categories at all the result is null.
     */
    fun resolve(fileName: String?, categories: List<CategoryEntity>): CategoryEntity? {
        if (categories.isEmpty()) return null
        val ext = extensionOf(fileName)
        if (ext != null) {
            categories.firstOrNull { category ->
                category.extensions.split(',')
                    .any { it.trim().lowercase() == ext }
            }?.let { return it }
        }
        return categories.find { it.name == CategoryEntity.GENERAL_NAME }
            ?: categories.firstOrNull()
    }
}
