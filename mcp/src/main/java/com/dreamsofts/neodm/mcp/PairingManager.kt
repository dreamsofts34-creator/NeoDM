package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Phase 7.5 (T064/T066, spec FR-741–FR-747, contracts §10): pairing.
 *
 * The phone generates a single-use pairing key (128 bits, base64url)
 * and shows link + key as text and QR. The client presents the key;
 * the phone answers with a per-device token (256 bits, base64url)
 * that the client sends as a header afterwards. The token is stored
 * encrypted via [CredentialStore] (Phase 3.6 Keystore + Tink) and
 * NEVER appears in any Room column, log, or error string — the row
 * holds only the [CredentialRef] alias.
 *
 * Owner-delegated decisions, recorded (no owner call needed):
 * - Re-pairing revokes ALL other devices' tokens (single active
 *   client; §10.6 "the old token never works again"). Pairing a
 *   second device kicks the first; the screen says so.
 * - The pending pairing key lives IN MEMORY ONLY (a [Mutex]-guarded
 *   slot). Process death drops it — the user regenerates. A key is
 *   never written to DataStore, Room, or disk (§10.7 forbids token
 *   storage there; the key gets the same treatment).
 * - The link format follows `docs/muse-connect-flow.md`: the key
 *   rides in the link pre-pairing (`<base>/connect?device=<id>&key=
 *   <pairing-key>`). The TOKEN never goes in a URL (§10.7).
 * - Expiry (10 min) kills only the pending key, never a paired
 *   token (§10.5).
 *
 * Token hygiene: [completePairing] returns the token once, in a
 * [PairingResult] the caller sends to the client and then wipes
 * ([PairingResult.clearToken]). [authenticate] wipes the resolved
 * copy after comparing and never wipes the caller's array. Nothing
 * in this class logs a key or a token.
 */
data class PairingOffer(
    /** Device id, `dev_<32 hex chars>`, minted with the offer. */
    val deviceId: String,
    /** The single-use pairing key (128 bits, base64url, 22 chars). */
    val key: String,
    /** `<base>/connect?device=<id>&key=<key>` — shown as text + QR. */
    val link: String,
    /** Epoch ms when the key stops working (10 min after generation). */
    val expiresAtMs: Long,
)

/** Returned once by [PairingManager.completePairing]; send, then wipe. */
data class PairingResult(
    val deviceId: String,
    val displayName: String,
    /** The per-device token. The caller sends it once, then calls [clearToken]. */
    val token: CharArray,
    val transport: String,
) {
    fun clearToken() {
        token.fill('\u0000')
    }
}

class PairingManager(
    private val devices: PairedDeviceDao,
    private val credentials: CredentialStore,
    /** Called with the pairing time on every successful pairing (writes `mcp_last_pairing_at`). */
    private val onPaired: suspend (epochMs: Long) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val random = SecureRandom()
    private val pendingMutex = Mutex()

    /** The pending offer, if any (null once used or expired). */
    private val _pendingOffer = MutableStateFlow<PairingOffer?>(null)
    val pendingOffer: StateFlow<PairingOffer?> = _pendingOffer.asStateFlow()

    /** In-memory only — see the class KDoc. */
    private var pending: PendingOffer? = null

    private data class PendingOffer(
        val deviceId: String,
        val key: String,
        val expiresAtMs: Long,
    )

    /**
     * Mints a device id + single-use key and returns the offer to show.
     * Generating a fresh offer invalidates any previous pending key
     * (only one pending key exists at a time). [baseUrl] is the
     * server origin the client connects to (LAN endpoint or relay);
     * it must be non-blank — the screen disables pairing while the
     * server is down instead of showing a key to nowhere.
     */
    suspend fun startPairing(baseUrl: String): PairingOffer {
        require(baseUrl.isNotBlank()) { "baseUrl must not be blank" }
        val deviceId = "dev_" + randomBytes(DEVICE_ID_BYTES).toHex()
        val key = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(randomBytes(KEY_BYTES))
        val expiresAtMs = clockMs() + KEY_VALIDITY_MS
        val offer = PairingOffer(
            deviceId = deviceId,
            key = key,
            link = baseUrl.trimEnd('/') + "/connect?device=$deviceId&key=$key",
            expiresAtMs = expiresAtMs,
        )
        pendingMutex.withLock {
            pending = PendingOffer(deviceId, key, expiresAtMs)
            _pendingOffer.value = offer
        }
        return offer
    }

    /**
     * Completes pairing with a presented [key]. Returns null when the
     * key is wrong, already used, or expired — the caller maps that to
     * one generic "invalid or expired pairing key" (no detail leaks
     * whether the key existed). On success the pending key is consumed,
     * all other devices' tokens are revoked (FR-746), the new token
     * is stored encrypted, the row is written, and [onPaired] fires.
     * A storage failure throws (the key stays pending, so the client
     * can retry with the same key).
     */
    suspend fun completePairing(
        key: String,
        displayName: String,
        transport: String,
    ): PairingResult? {
        // The whole operation runs under the mutex: two concurrent
        // presentations of the same key must not both succeed (the
        // key is single-use, and the check + consume must be atomic).
        return pendingMutex.withLock {
            val now = clockMs()
            val offer = pending ?: return@withLock null
            if (now > offer.expiresAtMs) {
                if (pending?.deviceId == offer.deviceId) {
                    pending = null
                    _pendingOffer.value = null
                }
                return@withLock null
            }
            if (!constantTimeEquals(key.toCharArray(), offer.key.toCharArray())) {
                return@withLock null
            }
            val name = sanitizeDisplayName(displayName)
            val normalizedTransport = normalizeTransport(transport)
            val token = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(randomBytes(TOKEN_BYTES))
            val tokenChars = token.toCharArray()
            try {
                // FR-746: the old token never works again — revoke every
                // other device before the new one lands.
                for (device in devices.getAll()) {
                    if (device.id != offer.deviceId) {
                        devices.delete(device.id)
                        runCatching { credentials.remove(CredentialRef(device.tokenRef)) }
                    }
                }
                credentials.store(CredentialRef(tokenAliasFor(offer.deviceId)), tokenChars)
                devices.upsert(
                    PairedDeviceEntity(
                        id = offer.deviceId,
                        displayName = name,
                        tokenRef = tokenAliasFor(offer.deviceId),
                        transport = normalizedTransport,
                        createdAt = now,
                        lastSeenAt = now,
                    ),
                )
            } catch (e: Exception) {
                // No row without a token and no token without a row.
                runCatching { credentials.remove(CredentialRef(tokenAliasFor(offer.deviceId))) }
                throw e
            } finally {
                tokenChars.fill('\u0000')
            }
            if (pending?.deviceId == offer.deviceId) {
                pending = null
                _pendingOffer.value = null
            }
            // Bookkeeping only (the last-pairing display) — a failure
            // here must not fail a pairing that already landed.
            runCatching { onPaired(now) }
            PairingResult(
                deviceId = offer.deviceId,
                displayName = name,
                // The result carries its own copy; the caller wipes it.
                token = token.toCharArray(),
                transport = normalizedTransport,
            )
        }
    }

    /**
     * Authenticates a presented token for [deviceId]. Reads Room on
     * every call — no caching of revocation, so [disconnect] takes
     * effect at once (FR-744). The resolved copy is wiped after the
     * comparison; the caller's array is never wiped here.
     */
    suspend fun authenticate(deviceId: String, token: CharArray): Boolean {
        val row = devices.get(deviceId) ?: return false
        val stored = credentials.resolve(CredentialRef(row.tokenRef)) ?: return false
        try {
            if (!constantTimeEquals(stored, token)) return false
        } finally {
            stored.fill('\u0000')
        }
        // Bookkeeping must never break auth.
        runCatching {
            devices.upsert(row.copy(lastSeenAt = clockMs()))
        }
        return true
    }

    /** Revokes one device at once: row delete + credential delete (FR-744). Idempotent. */
    suspend fun disconnect(deviceId: String) {
        val row = devices.get(deviceId) ?: return
        devices.delete(deviceId)
        runCatching { credentials.remove(CredentialRef(row.tokenRef)) }
    }

    /** Revokes every paired device. */
    suspend fun disconnectAll() {
        val rows = devices.getAll()
        devices.revokeAll()
        for (row in rows) {
            runCatching { credentials.remove(CredentialRef(row.tokenRef)) }
        }
    }

    fun observeDevices(): Flow<List<PairedDeviceEntity>> = devices.observeAll()

    suspend fun pairedDevices(): List<PairedDeviceEntity> = devices.getAll()

    /** Client-supplied, sanitized, max 64 chars; blank falls back to "Muse". */
    internal fun sanitizeDisplayName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\p{Cntrl}]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_DISPLAY_NAME_LENGTH)
            .trim()
        return cleaned.ifBlank { "Muse" }
    }

    internal fun normalizeTransport(raw: String): String =
        when (raw.trim().uppercase()) {
            "LAN", "RELAY" -> raw.trim().uppercase()
            else -> "LAN"
        }

    internal fun tokenAliasFor(deviceId: String): String = TOKEN_ALIAS_PREFIX + deviceId

    private fun randomBytes(count: Int): ByteArray =
        ByteArray(count).also { random.nextBytes(it) }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (b in this@toHex) {
            append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
        }
    }

    /** Length difference leaks only the length (tokens are fixed-length); content never leaks. */
    private fun constantTimeEquals(a: CharArray, b: CharArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    companion object {
        /** 128 bits. */
        internal const val KEY_BYTES = 16

        /** 256 bits. */
        internal const val TOKEN_BYTES = 32

        /** 16 bytes → 32 hex chars in `dev_<32 hex>`. */
        internal const val DEVICE_ID_BYTES = 16

        /** 10 minutes (FR-745). */
        const val KEY_VALIDITY_MS = 10 * 60 * 1000L

        internal const val MAX_DISPLAY_NAME_LENGTH = 64

        internal const val TOKEN_ALIAS_PREFIX = "mcp_token_"
    }
}
