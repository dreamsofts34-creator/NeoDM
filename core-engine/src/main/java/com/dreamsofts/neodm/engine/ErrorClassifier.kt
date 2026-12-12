package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.network.FtpCredentialException
import com.dreamsofts.neodm.network.ProxyUnreachableException
import com.dreamsofts.neodm.network.ProxyUnsupportedException
import com.dreamsofts.neodm.network.RetryAfter
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.math.pow

/**
 * Error taxonomy + retry policy (T045/T046, FR-031–FR-032, research
 * Decisions 7–8). Pure Kotlin, unit-tested against every harness fault.
 *
 * - Retryable: timeouts, resets, 408, 429, 5xx **except 507**.
 *   `Retry-After` honoured on 429 **and** 503, capped at 300 s.
 * - Never-retry: 400/401/403/404/405/410/413/415/422/451/507, plus
 *   TLS certificate-validation and hostname-verification failures.
 *   Other TLS failures (a handshake aborted or reset by the network,
 *   a protocol/read error) are retryable transport failures: B21's
 *   phone evidence had 430 sibling HLS segments succeed over TLS to
 *   one host while one handshake died transiently on cellular.
 *   410 → FAILED `LINK_EXPIRED` (no `LinkRefresher` in Phase 1);
 *   507 is the *server-side* simulated full disk — local device disk-full
 *   (ENOSPC) is NOT a taxonomy class: it pauses with `OUT_OF_SPACE` per
 *   FR-018 and must never be classified as server 507.
 * - Other retryable failures: exponential backoff starting at 2 s,
 *   doubling each attempt, capped at 60 s, with ±25% jitter.
 * - At most 5 retry attempts per failure episode (a stall re-queue counts
 *   as one attempt); after the 5th failure the download goes FAILED.
 */
enum class FailureClass {
    RETRYABLE,
    NEVER_RETRY,
}

/**
 * Phase 2.4 (FR-004/FR-006, contract §2): the outcome of the 403
 * evidence rule. A 403 never means one thing by itself — the evidence
 * at the moment of failure decides.
 */
enum class EvidenceOutcome {
    /** A new connection failed while a sibling transfers: not an error. */
    HOST_LIMIT,
    /** First-request or all-connections 403/410: the link is dead/unauthorised. */
    AUTH_EXPIRED,
    /** Ordinary retryable failure: normal FR-001 backoff, no refresh flow. */
    RETRYABLE,
    /** Never-retry failure (static list, minus the 403/410 evidence cases). */
    NEVER_RETRY,
}

object ErrorClassifier {

    const val MAX_ATTEMPTS_PER_EPISODE = 5
    const val RETRY_AFTER_CAP_MS = RetryAfter.CAP_MS
    const val BACKOFF_INITIAL_MS = 2_000L
    const val BACKOFF_CAP_MS = 60_000L
    const val JITTER_FRACTION = 0.25

    private val RETRYABLE_STATUSES = setOf(408, 429, 500, 502, 503, 504)
    private val NEVER_RETRY_STATUSES =
        setOf(400, 401, 403, 404, 405, 410, 413, 415, 422, 451, 507) +
            // Phase 2.9 (FR-907, T049): FTP 530 authentication — a bad
            // password must never be retried in a loop. 530 is a 5xx,
            // so without this entry the `500..599 → RETRYABLE` rule
            // below would swallow it.
            setOf(530)

    /** Classifies an HTTP status code. Unknown 5xx → retryable; unknown 4xx → never-retry. */
    fun classifyStatus(status: Int): FailureClass = when {
        status in RETRYABLE_STATUSES -> FailureClass.RETRYABLE
        status in NEVER_RETRY_STATUSES -> FailureClass.NEVER_RETRY
        status in 500..599 -> FailureClass.RETRYABLE
        status in 400..499 -> FailureClass.NEVER_RETRY
        else -> FailureClass.NEVER_RETRY
    }

    /**
     * Classifies a transport failure.
     *
     * B21 (build-16 phone verdict): TLS is split by cause, not by the
     * broad [SSLException] type. A hostname mismatch
     * ([SSLPeerUnverifiedException]) or a certificate-validation
     * failure (a [CertificateException] anywhere in the cause chain,
     * including CertPathValidatorException) cannot be fixed by trying
     * the same connection again, so it never retries. Every other TLS
     * failure is a transport failure on this connection (handshake
     * aborted/reset, protocol error, read error) and retries on a
     * fresh connection like any other reset.
     */
    fun classifyException(e: Throwable): FailureClass = when (e) {
        is SSLPeerUnverifiedException -> FailureClass.NEVER_RETRY
        is SSLException ->
            if (hasCertificateFailure(e)) FailureClass.NEVER_RETRY
            else FailureClass.RETRYABLE
        // Phase 2.9 (T049): a missing credential store cannot appear
        // mid-download — retrying would only burn the episode.
        is FtpCredentialException -> FailureClass.NEVER_RETRY
        // Phase 2.10 (FR-1002/FR-1005, contracts §6.2/§6.5): a dead
        // proxy or an unhonourable proxy configuration never recovers
        // by retrying — and retrying a dead proxy would burn the
        // episode while the proxy is down.
        is ProxyUnreachableException,
        is ProxyUnsupportedException -> FailureClass.NEVER_RETRY
        is SocketTimeoutException,
        is InterruptedIOException,
        is IOException -> FailureClass.RETRYABLE
        else -> FailureClass.NEVER_RETRY
    }

    /**
     * True when [e] or any cause is a certificate-validation failure.
     * [CertPathValidatorException] is checked separately: it extends
     * GeneralSecurityException, NOT [CertificateException], and
     * Conscrypt can surface it directly in the chain (B21 gate caught
     * the missing check — the nested shape classified RETRYABLE).
     */
    private fun hasCertificateFailure(e: Throwable): Boolean {
        var current: Throwable? = e
        while (current != null) {
            if (current is CertificateException ||
                current is CertPathValidatorException
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    /** Machine-readable reason for an HTTP status. */
    fun reasonForStatus(status: Int): String = when (status) {
        400 -> "BAD_REQUEST"
        401 -> "UNAUTHORIZED"
        403 -> "FORBIDDEN"
        404 -> "NOT_FOUND"
        405 -> "METHOD_NOT_ALLOWED"
        // Phase 2.10 (FR-1004, contracts §6.4): a 407 from the proxy
        // is a proxy-auth failure — never retried, and the engine
        // recognises "PROXY_AUTH_FAILED", not "HTTP_407".
        407 -> "PROXY_AUTH_FAILED"
        408 -> "TIMEOUT"
        410 -> "LINK_EXPIRED"
        413 -> "PAYLOAD_TOO_LARGE"
        415 -> "UNSUPPORTED_MEDIA_TYPE"
        422 -> "UNPROCESSABLE"
        429 -> "RATE_LIMITED"
        451 -> "UNAVAILABLE_FOR_LEGAL_REASONS"
        500 -> "SERVER_ERROR"
        502 -> "BAD_GATEWAY"
        503 -> "SERVICE_UNAVAILABLE"
        504 -> "GATEWAY_TIMEOUT"
        507 -> "SERVER_STORAGE_FULL"
        // Phase 2.9 (FR-907, T049): FTP authentication failure.
        530 -> "FTP_AUTH_FAILED"
        else -> "HTTP_$status"
    }

    /** Machine-readable reason for a transport failure. */
    fun reasonForException(e: Throwable): String = when {
        e is SSLException -> "TLS_ERROR"
        e is FtpCredentialException -> "FTP_CREDENTIAL_UNAVAILABLE"
        // Phase 2.10 (FR-1002/FR-1005, contracts §6.2/§6.5).
        e is ProxyUnreachableException -> "PROXY_UNREACHABLE"
        e is ProxyUnsupportedException -> "PROXY_UNSUPPORTED"
        e is SocketTimeoutException || e is InterruptedIOException -> "TIMEOUT"
        e is IOException && isTruncation(e) -> "TRUNCATED_BODY"
        e is IOException -> "NETWORK_ERROR"
        else -> "UNKNOWN_ERROR"
    }

    /** OkHttp surfaces a short read as `ProtocolException: unexpected end of stream`. */
    fun isTruncation(e: Throwable): Boolean {
        val message = e.message ?: return false
        return message.contains("unexpected end of stream", ignoreCase = true) ||
            message.contains("unexpected EOF", ignoreCase = true)
    }

    /**
     * Phase 2.4 (contract §2, research Decision 3): a transport failure
     * counts as a reset (RST) when the exception message — or any cause's
     * message — contains "connection reset" (case-insensitive). OkHttp
     * surfaces a connect-time TCP RST as a plain `SocketException`, so a
     * message match is the available discriminator; it only gates the
     * evidence rule, never the retry decision on its own.
     */
    fun isReset(e: Throwable): Boolean {
        var current: Throwable? = e
        while (current != null) {
            if (current.message?.contains("connection reset", ignoreCase = true) == true) {
                return true
            }
            current = current.cause
        }
        return false
    }

    /**
     * Phase 2.4 (contract §2): the 403 evidence rule (G-09).
     *
     * - 410 is always [EvidenceOutcome.AUTH_EXPIRED], never `HOST_LIMIT`.
     * - 403/410 with a sibling actively transferring ([siblingTransferring])
     *   and not the first request → `HOST_LIMIT` (403 only; 410 never).
     * - 403/410 on the first request, or with no sibling transferring →
     *   `AUTH_EXPIRED` (refresh flow, no retry episode).
     * - 429 or a reset with a sibling transferring → `HOST_LIMIT`;
     *   with no sibling transferring → `RETRYABLE` (normal FR-001 backoff,
     *   no refresh flow — a 429/RST never takes the refresh path for lack
     *   of a transferring sibling).
     * - Anything else falls back to the static taxonomy: retryable →
     *   `RETRYABLE`, never-retry → `NEVER_RETRY`.
     *
     * [status] is the HTTP status when the failure has one (null for a
     * pure transport failure); [exception] is the transport failure when
     * the failure has one. When both are present the status governs.
     */
    fun classifyWithEvidence(
        status: Int?,
        exception: Throwable?,
        isFirstRequest: Boolean,
        siblingTransferring: Boolean,
        /**
         * Gate fix (FR-004, Phase 2 combined gate): true when the 403
         * response body names `connection_limit`. An explicit server
         * signal is host-limit evidence outright — the server says why
         * it refused — independent of sibling timing. A launch-time
         * 403 arrives before any sibling has received a byte, so
         * timing alone cannot tell a connection limit from an expired
         * link; the body can. Only the literal code counts: a
         * `forbidden` / `invalid_signature` body still takes the
         * timing rule. Still gated on `!isFirstRequest`: a first
         * request cannot be refused for a connection limit (nothing
         * else is connected), so the probe keeps its auth-expired
         * path. Default false keeps every existing caller unchanged.
         */
        bodyNamesConnectionLimit: Boolean = false,
    ): EvidenceOutcome {
        if (status == 410) return EvidenceOutcome.AUTH_EXPIRED
        if (status == 403) {
            return if (!isFirstRequest && (siblingTransferring || bodyNamesConnectionLimit)) {
                EvidenceOutcome.HOST_LIMIT
            } else {
                EvidenceOutcome.AUTH_EXPIRED
            }
        }
        val reset = exception != null && isReset(exception)
        if (status == 429 || reset) {
            return if (siblingTransferring) EvidenceOutcome.HOST_LIMIT else EvidenceOutcome.RETRYABLE
        }
        if (status != null) {
            return when (classifyStatus(status)) {
                FailureClass.RETRYABLE -> EvidenceOutcome.RETRYABLE
                FailureClass.NEVER_RETRY -> EvidenceOutcome.NEVER_RETRY
            }
        }
        if (exception != null) {
            return when (classifyException(exception)) {
                FailureClass.RETRYABLE -> EvidenceOutcome.RETRYABLE
                FailureClass.NEVER_RETRY -> EvidenceOutcome.NEVER_RETRY
            }
        }
        return EvidenceOutcome.NEVER_RETRY
    }

    /**
     * Parses a `Retry-After` header (decimal seconds, or an IMF-fixdate
     * HTTP-date) into a wait in ms, capped at 300 s. Null when the header
     * is missing/unparseable (caller falls back to exponential backoff).
     * A server-directed wait is honoured as given (up to the cap) — no
     * jitter is applied to it. Shared with the probe via [RetryAfter].
     */
    fun parseRetryAfter(header: String?, nowMs: Long): Long? =
        com.dreamsofts.neodm.network.RetryAfter.parse(header, nowMs)

    /**
     * Exponential backoff for attempt [attempt] (0-based): 2 s, doubling,
     * capped at 60 s, with ±25% jitter. [random] supplies [0, 1) and is
     * injectable for deterministic tests.
     */
    fun backoffMs(attempt: Int, random: () -> Double = Math::random): Long {
        val base = (BACKOFF_INITIAL_MS * 2.0.pow(attempt.coerceAtLeast(0))).toLong()
            .coerceAtMost(BACKOFF_CAP_MS)
        val jitter = ((random() * 2 - 1) * JITTER_FRACTION * base).toLong()
        return (base + jitter).coerceAtLeast(0)
    }

    /**
     * The wait before the next attempt after a retryable failure, or null
     * when the download must fail now (never-retry, or the attempt cap
     * is reached). [attempt] is 0-based; [retryAfterHeader] is honoured on
     * 429/503 when present. [maxAttempts] is the episode cap — the
     * row's `maxRetries` (spec 025 G2, §26) where the row is in scope,
     * else [MAX_ATTEMPTS_PER_EPISODE] (the probe path runs before any
     * row exists, so it cannot read one).
     */
    fun retryDelayMs(
        status: Int?,
        retryAfterHeader: String?,
        attempt: Int,
        nowMs: Long,
        random: () -> Double = Math::random,
        maxAttempts: Int = MAX_ATTEMPTS_PER_EPISODE,
    ): Long? {
        if (attempt >= maxAttempts) return null
        if (status != null) {
            if (classifyStatus(status) == FailureClass.NEVER_RETRY) return null
            if (status == 429 || status == 503) {
                parseRetryAfter(retryAfterHeader, nowMs)?.let { return it }
            }
            return backoffMs(attempt, random)
        }
        return backoffMs(attempt, random)
    }
}
