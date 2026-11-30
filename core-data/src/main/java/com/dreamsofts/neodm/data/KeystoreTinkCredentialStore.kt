package com.dreamsofts.neodm.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Production credential store (Phase 3.6, FR-3.6-05/06/07, contracts
 * §6.2/§6.3): Keystore AES/GCM master key + Tink AEAD, encrypted blob
 * in DataStore, alias as [CredentialRef].
 *
 * How it works:
 * - The [masterKey] (AES, from the Android Keystore in production —
 *   built in [DataModule] — or an in-memory key in tests) encrypts a
 *   Tink keyset; the encrypted keyset is stored in DataStore.
 * - Credential values are encrypted with the Tink [Aead] (AES-256-GCM,
 *   alias as associated data) and stored as base64 blobs in DataStore.
 * - The value never appears in Room, a log, an error string, a backup,
 *   or a diagnostics export: only the alias (a reference) leaves this
 *   class, and [resolve] never logs.
 * - A lost/unreadable master key fails safe: the keyset cannot be
 *   decrypted, so a fresh keyset is generated and [resolve] returns
 *   null for every old alias — never a crash. Upstream (FTP/proxy)
 *   maps null to `FTP_CREDENTIAL_UNAVAILABLE` / a refused auth.
 *
 * `EncryptedSharedPreferences` / `security-crypto` is not used
 * (deprecated, contracts §6.2).
 */
class KeystoreTinkCredentialStore(
    private val dataStore: DataStore<Preferences>,
    private val masterKey: SecretKey,
) : CredentialStore {

    private val keysetMutex = Mutex()
    @Volatile
    private var cachedAead: Aead? = null

    init {
        AeadConfig.register()
    }

    override suspend fun resolve(ref: CredentialRef): CharArray? {
        val blob = dataStore.data.map { it[credentialKey(ref.alias)] }.first() ?: return null
        val ciphertext = try {
            Base64.getDecoder().decode(blob)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val plaintext = try {
            aead().decrypt(ciphertext, ref.alias.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            // Wrong key, corrupt blob, or lost master key: fail safe.
            return null
        }
        return String(plaintext, Charsets.UTF_8).toCharArray()
    }

    /** Stores [value] under [ref] (overwrites). The value is copied, never retained. */
    override suspend fun store(ref: CredentialRef, value: CharArray) {
        val plaintext = String(value).toByteArray(Charsets.UTF_8)
        val ciphertext = aead().encrypt(plaintext, ref.alias.toByteArray(Charsets.UTF_8))
        val blob = Base64.getEncoder().encodeToString(ciphertext)
        dataStore.edit { it[credentialKey(ref.alias)] = blob }
    }

    /** Deletes the stored value for [ref]. No-op when absent. */
    override suspend fun remove(ref: CredentialRef) {
        dataStore.edit { it.remove(credentialKey(ref.alias)) }
    }

    /** The Tink Aead, loaded (or created) once under [keysetMutex]. */
    private suspend fun aead(): Aead {
        cachedAead?.let { return it }
        return keysetMutex.withLock {
            cachedAead?.let { return it }
            val handle = loadOrCreateKeyset()
            val aead = handle.getPrimitive(Aead::class.java)
            cachedAead = aead
            aead
        }
    }

    /**
     * Loads the encrypted keyset from DataStore and decrypts it with
     * the master key; creates + stores a fresh keyset when none exists
     * or the stored one cannot be decrypted (lost key — the old values
     * are unrecoverable by design, and nothing crashes).
     */
    private suspend fun loadOrCreateKeyset(): KeysetHandle {
        val stored = dataStore.data.map { it[KEYSET_KEY] }.first()
        if (stored != null) {
            val decrypted = runCatching {
                val bytes = Base64.getDecoder().decode(stored)
                decryptWithMasterKey(bytes)
            }.getOrNull()
            if (decrypted != null) {
                val parsed = runCatching {
                    com.google.crypto.tink.CleartextKeysetHandle.read(
                        com.google.crypto.tink.JsonKeysetReader.withBytes(decrypted),
                    )
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        val fresh = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
        val out = ByteArrayOutputStream()
        com.google.crypto.tink.CleartextKeysetHandle.write(
            fresh,
            com.google.crypto.tink.JsonKeysetWriter.withOutputStream(out),
        )
        val encrypted = encryptWithMasterKey(out.toByteArray())
        val blob = Base64.getEncoder().encodeToString(encrypted)
        dataStore.edit { it[KEYSET_KEY] = blob }
        return fresh
    }

    /** AES/GCM encrypt with the master key; output is IV (12 B) + ciphertext. */
    private fun encryptWithMasterKey(plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plaintext)
    }

    /** AES/GCM decrypt with the master key; input is IV (12 B) + ciphertext. */
    private fun decryptWithMasterKey(bytes: ByteArray): ByteArray {
        require(bytes.size > 12) { "keyset blob too short" }
        val iv = bytes.copyOfRange(0, 12)
        val ciphertext = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun credentialKey(alias: String): Preferences.Key<String> =
        stringPreferencesKey("cred_$alias")

    companion object {
        private val KEYSET_KEY = stringPreferencesKey("tink_keyset_enc")
    }
}
