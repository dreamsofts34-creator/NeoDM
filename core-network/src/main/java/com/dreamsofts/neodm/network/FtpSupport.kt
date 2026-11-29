package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore
import java.io.IOException
import java.net.URI

/**
 * Phase 2.9 (FR-906/FR-907, contracts §5.6–§5.7): the credential
 * store is unavailable (no store bound — the Keystore+Tink store is
 * Phase 3.6) or the alias is absent, while the download carries a
 * credential reference. Never-retry: a missing store cannot appear
 * mid-download, so retrying would only burn the episode. Mapped in
 * [com.dreamsofts.neodm.engine.ErrorClassifier].
 */
class FtpCredentialException(message: String) : IOException(message)

/**
 * Phase 2.9 (contracts §5.2): the FTP server refused the login. The
 * transport turns this into an error connection with the mapped status
 * (530 → `FTP_AUTH_FAILED`, never retried); the probe turns it into a
 * failure reason (`FTP_AUTH_FAILED` for 530, `NETWORK_ERROR` otherwise).
 */
class FtpLoginRefusedException(val replyCode: Int) : IOException(
    "FTP login refused (reply $replyCode)",
)

/** Parsed `ftp://` / `ftps://` URL: host, port, path. No credentials — see [parseFtpUrl]. */
internal data class FtpUrl(val host: String, val port: Int, val path: String)

/**
 * Parses an FTP(S) URL. The default port is 21 for both schemes —
 * implicit FTPS (port 990) is never attempted (FR-904), so an
 * `ftps://` URL without a port still uses 21 with explicit `AUTH TLS`.
 *
 * A password embedded in the URL userinfo is rejected at enqueue time
 * by the engine (FR-906: no credential value may be stored in Room);
 * a bare username in userinfo is ignored here — credentials come only
 * from a [CredentialRef] (or anonymous login).
 */
internal fun parseFtpUrl(url: String): FtpUrl {
    val uri = try {
        URI(url)
    } catch (e: Exception) {
        throw IOException("malformed FTP URL: $url", e)
    }
    val scheme = uri.scheme?.lowercase()
    require(scheme == "ftp" || scheme == "ftps") { "not an FTP(S) URL: $url" }
    val host = uri.host ?: throw IOException("FTP URL has no host: $url")
    val port = if (uri.port != -1) uri.port else 21
    val path = uri.path?.takeIf { it.isNotEmpty() } ?: "/"
    return FtpUrl(host, port, path)
}

/**
 * Resolves the login pair for one FTP connection (contracts §5.6).
 *
 * - No reference → anonymous login (`anonymous` / `anonymous@neodm`).
 * - A reference → [CredentialStore.resolve] at connect time. The
 *   stored value encodes `user:password` (split on the FIRST `:`, so
 *   a password may contain `:`); a value without `:` is a username
 *   with an empty password. The resolved [CharArray] is a fresh copy
 *   per resolve (the in-memory provider copies on resolve); the
 *   caller MUST clear it immediately after the login call — see
 *   [login] — so the value is held only for that one call.
 *
 * @throws FtpCredentialException when a reference is present but no
 *   store is bound or the alias is absent.
 */
internal suspend fun resolveLogin(
    credentialStore: CredentialStore?,
    credential: CredentialRef?,
): Pair<String, CharArray> {
    if (credential == null) return "anonymous" to "anonymous@neodm".toCharArray()
    val store = credentialStore
        ?: throw FtpCredentialException(
            "FTP credential store unavailable (Phase 3.6) for reference '${credential.alias}'",
        )
    val value = store.resolve(credential)
        ?: throw FtpCredentialException("FTP credential not found for reference '${credential.alias}'")
    try {
        return splitCredential(value)
    } finally {
        // The resolved array holds the full `user:password` value; the
        // split copies (username String + password CharArray) are what
        // the caller holds, and login() clears the password copy.
        value.fill('\u0000')
    }
}

/** Splits a stored `user:password` value on the first `:` (see [resolveLogin]). */
internal fun splitCredential(value: CharArray): Pair<String, CharArray> {
    val text = value.concatToString()
    val colon = text.indexOf(':')
    return if (colon < 0) {
        text to CharArray(0)
    } else {
        text.substring(0, colon) to text.substring(colon + 1).toCharArray()
    }
}

/**
 * Logs in, holding the password only for the login call: the password
 * [CharArray] is cleared in `finally` (the [String] materialised for
 * Commons Net's `login(String, String)` is a transient local — the API
 * takes no char array — and is never stored, logged, or placed in an
 * error string).
 *
 * @throws FtpLoginRefusedException when the server refuses the login
 *   (any code, including 530): the caller maps the code to an error
 *   connection / probe failure reason instead of retrying.
 */
internal fun login(
    client: org.apache.commons.net.ftp.FTPClient,
    user: String,
    password: CharArray,
) {
    try {
        val passwordString = password.concatToString()
        val ok = client.login(user, passwordString)
        if (!ok) throw FtpLoginRefusedException(client.replyCode)
    } finally {
        password.fill('\u0000')
    }
}

/** Maps an FTP reply code to the HTTP-like status the engine's taxonomy reads. */
internal fun mapFtpReplyToStatus(code: Int): Int = when (code) {
    550 -> 404
    530 -> 530
    421, 425, 426, 450, 451 -> 503
    500, 501, 502, 504, 553 -> 500
    else -> if (code in 400..499) 503 else 500
}

/** Best-effort disconnect: never throws, never logs (no reply strings here). */
internal fun disconnectQuietly(client: org.apache.commons.net.ftp.FTPClient) {
    try {
        if (client.isConnected) client.disconnect()
    } catch (_: Exception) {
    }
}
