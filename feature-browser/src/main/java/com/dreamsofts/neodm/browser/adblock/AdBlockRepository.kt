package com.dreamsofts.neodm.browser.adblock

import java.io.File

/**
 * The filter store, as the engine sees it (spec 025 Batch C, §7).
 * The Room implementation lives here; tests use an in-memory fake.
 * The store owns: the list-source rows, the whitelist, the manual
 * rules/hosts, and the downloaded list files under [filterDir].
 */
interface AdBlockStore {
    val filterDir: File

    suspend fun sources(): List<FilterSourceEntity>
    suspend fun setEnabled(uuid: String, enabled: Boolean)
    suspend fun setLocalPath(uuid: String, localPath: String?)
    suspend fun seedIfEmpty()

    suspend fun whitelist(): List<String>
    suspend fun addWhitelist(host: String)
    suspend fun removeWhitelist(host: String)

    suspend fun manualFilters(): List<ManualFilterEntity>
    suspend fun addManualFilter(text: String, kind: String): Long
    suspend fun deleteManualFilter(id: Long)
    suspend fun deleteManualFilterByText(text: String, kind: String)

    /** The downloaded file for a source (under [filterDir]). */
    fun listFile(uuid: String): File = File(filterDir, "$uuid.txt")

    /** The compiled base binary (under [filterDir]). */
    fun compiledBinaryFile(): File = File(filterDir, "compiled-base.ndmf")

    /** The blocked-domains list file (1DM's `hosts.txt`, under [filterDir]). */
    fun hostsFile(): File = File(filterDir, "hosts.txt")
}

/** The Room-backed [AdBlockStore] (the real one — main process only). */
class RoomAdBlockStore(
    private val db: FilterDb,
    override val filterDir: File,
) : AdBlockStore {

    override suspend fun sources(): List<FilterSourceEntity> = db.filterSourceDao().getAll()

    override suspend fun setEnabled(uuid: String, enabled: Boolean) {
        db.filterSourceDao().setEnabled(uuid, enabled)
    }

    override suspend fun setLocalPath(uuid: String, localPath: String?) {
        db.filterSourceDao().setLocalPath(uuid, localPath)
    }

    override suspend fun seedIfEmpty() {
        if (db.filterSourceDao().getAll().isEmpty()) {
            db.filterSourceDao().insertAll(FilterListSeed.seedRows())
        }
    }

    override suspend fun whitelist(): List<String> = db.whitelistDao().getAll()

    override suspend fun addWhitelist(host: String) {
        db.whitelistDao().add(host.lowercase())
    }

    override suspend fun removeWhitelist(host: String) {
        db.whitelistDao().remove(host.lowercase())
    }

    override suspend fun manualFilters(): List<ManualFilterEntity> = db.manualFilterDao().getAll()

    override suspend fun addManualFilter(text: String, kind: String): Long =
        db.manualFilterDao().add(ManualFilterEntity(text = text, kind = kind, createdAt = System.currentTimeMillis()))

    override suspend fun deleteManualFilter(id: Long) {
        db.manualFilterDao().deleteById(id)
    }

    override suspend fun deleteManualFilterByText(text: String, kind: String) {
        val rows = db.manualFilterDao().getAll()
        for (row in rows) {
            if (row.text == text && row.kind == kind) db.manualFilterDao().deleteById(row.id)
        }
    }
}

/**
 * The base sources for a compile, given the source rows and the
 * bundled own-list text: the own list (always, it is bundled) plus
 * the downloaded file of every ENABLED remote source. A remote list
 * that was never downloaded contributes nothing.
 */
fun baseSourcesFor(
    sources: List<FilterSourceEntity>,
    ownListText: String,
    listFile: (String) -> File,
): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    for (source in sources) {
        if (!source.enabled) continue
        if (source.sourceType == "local") {
            out += source.name to ownListText
            continue
        }
        val file = listFile(source.uuid)
        if (file.exists()) out += source.name to file.readText()
    }
    return out
}
