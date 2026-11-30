package com.dreamsofts.neodm.runtime

import java.util.concurrent.ConcurrentHashMap

/**
 * Opaque credential reference (Phase 2.9/2.10, data-model.md §2.8,
 * research Decision 2.9-3 / 2.10-1). A Keystore alias reference — never a
 * credential value. No credential value is ever stored in Room, logged, or
 * placed in an error string.
 *
 * The resolving store is the Keystore+Tink store of Phase 3.6; this spec
 * defines the interface and proves it with an in-memory test provider.
 */
@JvmInline
value class CredentialRef(val alias: String) {
    init {
        require(alias.isNotEmpty()) { "CredentialRef alias must not be empty" }
    }
}

/** Resolves a [CredentialRef] to its value. Never logs the value. */
interface CredentialStore {
    /** Returns the credential value for the alias, or null when absent. Never logs the value. */
    suspend fun resolve(ref: CredentialRef): CharArray?

    /**
     * Phase 7.5 (T016): the store seam — stores [value] under [ref]
     * (overwrites). The 3.6 production store ([KeystoreTinkCredentialStore])
     * encrypts it; the in-memory test store copies it. Never logs the value.
     */
    suspend fun store(ref: CredentialRef, value: CharArray)

    /** Deletes the stored value for [ref], if any. Never logs the value. */
    suspend fun remove(ref: CredentialRef)
}

/**
 * In-memory test provider behind [CredentialStore] (harness use). Values
 * are copied on store and on resolve, so a caller can never mutate the
 * stored value through a returned array. Nothing here logs.
 */
class InMemoryCredentialStore : CredentialStore {
    private val values = ConcurrentHashMap<String, CharArray>()

    fun put(ref: CredentialRef, value: CharArray) {
        values[ref.alias] = value.copyOf()
    }

    /** Phase 7.5 (T016): the [CredentialStore.store] seam — same copy semantics as [put]. */
    override suspend fun store(ref: CredentialRef, value: CharArray) {
        values[ref.alias] = value.copyOf()
    }

    override suspend fun remove(ref: CredentialRef) {
        values.remove(ref.alias)
    }

    override suspend fun resolve(ref: CredentialRef): CharArray? =
        values[ref.alias]?.copyOf()
}
