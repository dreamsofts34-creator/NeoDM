package com.dreamsofts.neodm.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Base64

/**
 * One stored AES key for an encrypted HLS stream (spec 025 UX-28 —
 * the HLS AES key list).
 *
 * Some HLS streams carry a key URI the engine cannot fetch (the key
 * is handed out of band — a provider page, a support message), so
 * the user stores the key + IV here and the engine uses them instead
 * of the network fetch. HLS is AES-128 by spec, so the key AND the
 * IV are exactly 16 bytes, base64-encoded.
 *
 * @param keyUri the manifest's key URI this entry answers for.
 * @param keyBase64 the 16-byte AES key, base64.
 * @param ivBase64 the 16-byte IV, base64 (null = the manifest's IV,
 *  or the sequence IV when the manifest states none).
 */
data class HlsAesKey(
    val keyUri: String,
    val keyBase64: String,
    val ivBase64: String?,
    val updatedAt: Long,
)

/**
 * The HLS AES key store (spec 025 UX-28). The engine reads it at
 * segment time (`fetchKey` / `fetchKeyIv`); the Grabber's HLS-keys
 * screen writes it. Keys are stored in the `neodm_settings`
 * Preferences DataStore (one string key) — no Room migration, and
 * the values are key material, so they are never logged and never
 * leave the device (no backup: the app is `allowBackup=false`).
 *
 * The on-disk format is one line per key:
 * `base64url(keyUri)|keyBase64|ivBase64|updatedAt` (an empty IV
 * field = null). Base64 has no `|` in its alphabet, so the split is
 * unambiguous; a malformed line is skipped, never fatal.
 */
interface HlsAesKeyStore {
    /** The stored key for a key URI, or null. */
    suspend fun keyFor(keyUri: String): HlsAesKey?

    /** All stored keys, newest first. */
    suspend fun allKeys(): List<HlsAesKey>

    /**
     * Stores a key. Returns false (and stores nothing) when the key
     * is not 16 base64 bytes or the IV (when present) is not 16
     * base64 bytes — the HLS AES-128 constraint, enforced here so a
     * bad entry can never reach the engine.
     */
    suspend fun putKey(key: HlsAesKey): Boolean

    /** Removes the key for a key URI (no-op when absent). */
    suspend fun removeKey(keyUri: String)

    /** Removes every stored key. */
    suspend fun clear()
}

/** The DataStore-backed [HlsAesKeyStore]. */
class DataStoreHlsAesKeyStore(
    private val dataStore: DataStore<Preferences>,
) : HlsAesKeyStore {

    override suspend fun keyFor(keyUri: String): HlsAesKey? =
        allKeys().firstOrNull { it.keyUri == keyUri }

    override suspend fun allKeys(): List<HlsAesKey> {
        val raw = dataStore.data.map { it[HLS_AES_KEYS_KEY].orEmpty() }.first()
        if (raw.isBlank()) return emptyList()
        return raw.lines()
            .mapNotNull { parseLine(it) }
            .sortedByDescending { it.updatedAt }
    }

    override suspend fun putKey(key: HlsAesKey): Boolean {
        if (!isValidKey(key.keyBase64)) return false
        if (key.ivBase64 != null && !isValidIv(key.ivBase64)) return false
        dataStore.edit { prefs ->
            val current = parseAll(prefs[HLS_AES_KEYS_KEY].orEmpty())
                .filter { it.keyUri != key.keyUri }
            val next = (current + key).sortedByDescending { it.updatedAt }
            prefs[HLS_AES_KEYS_KEY] = next.joinToString("\n") { encodeLine(it) }
        }
        return true
    }

    override suspend fun removeKey(keyUri: String) {
        dataStore.edit { prefs ->
            val current = parseAll(prefs[HLS_AES_KEYS_KEY].orEmpty())
                .filter { it.keyUri != keyUri }
            prefs[HLS_AES_KEYS_KEY] = current.joinToString("\n") { encodeLine(it) }
        }
    }

    override suspend fun clear() {
        dataStore.edit { prefs -> prefs.remove(HLS_AES_KEYS_KEY) }
    }

    private fun parseAll(raw: String): List<HlsAesKey> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { parseLine(it) }
    }

    private fun parseLine(line: String): HlsAesKey? {
        val parts = line.split('|')
        if (parts.size != 4) return null
        val keyUri = runCatching {
            String(Base64.getUrlDecoder().decode(parts[0]), Charsets.UTF_8)
        }.getOrNull() ?: return null
        if (keyUri.isBlank()) return null
        val updatedAt = parts[3].toLongOrNull() ?: return null
        val key = HlsAesKey(
            keyUri = keyUri,
            keyBase64 = parts[1],
            ivBase64 = parts[2].ifBlank { null },
            updatedAt = updatedAt,
        )
        if (!isValidKey(key.keyBase64)) return null
        if (key.ivBase64 != null && !isValidIv(key.ivBase64)) return null
        return key
    }

    private fun encodeLine(key: HlsAesKey): String {
        val uri = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(key.keyUri.toByteArray(Charsets.UTF_8))
        return "$uri|${key.keyBase64}|${key.ivBase64.orEmpty()}|${key.updatedAt}"
    }

    /** True when the base64 decodes to exactly 16 bytes (AES-128). */
    fun isValidKey(base64: String): Boolean =
        runCatching { Base64.getDecoder().decode(base64.trim()) }.getOrNull()?.size == 16

    /** True when the base64 decodes to exactly 16 bytes (the IV). */
    fun isValidIv(base64: String): Boolean =
        runCatching { Base64.getDecoder().decode(base64.trim()) }.getOrNull()?.size == 16

    companion object {
        val HLS_AES_KEYS_KEY: Preferences.Key<String> = stringPreferencesKey("hls_aes_keys")
    }
}
