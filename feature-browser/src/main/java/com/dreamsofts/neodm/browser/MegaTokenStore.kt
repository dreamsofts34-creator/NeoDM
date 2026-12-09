package com.dreamsofts.neodm.browser

/**
 * The MEGA login token's store (spec 025 UX-27: the token entry).
 * The source module only defines the contract — `:app` provides
 * the DataStore implementation (the token is a credential, never
 * logged, never put in a row).
 *
 * Restored 2026-12-08 (Batch T gate-fix): Lane D deleted the whole
 * `MegaSource.kt` while removing the grabber, which also deleted
 * this contract — but the MEGA token plumbing (`MainActivity`'s
 * DataStore-backed store + the host's constructor parameter) is
 * NOT grabber code and is still referenced. The `MegaSource`
 * object itself (MEGA link detection over captured links) stays
 * deleted with the grabber.
 */
interface MegaTokenStore {
    suspend fun token(): String?
    suspend fun setToken(token: String?)
}
