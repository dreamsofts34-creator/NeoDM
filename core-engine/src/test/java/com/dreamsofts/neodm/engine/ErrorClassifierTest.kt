package com.dreamsofts.neodm.engine

import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Taxonomy / retry unit tests (T049, FR-031–FR-033).
 *
 * Every status code's class — including 408 retryable and 410/507
 * never-retry per FR-031 — `Retry-After` cap 300 s, backoff 2 s → 60 s
 * with ±25% jitter, the 5-attempt cap, and the 20 s stall threshold.
 * Pure Kotlin, no server.
 */
class ErrorClassifierTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `retryable statuses - timeouts resets 408 429 and 5xx except 507`() {
        for (status in listOf(408, 429, 500, 502, 503, 504, 501, 505, 599)) {
            assertEquals("status $status must be retryable", FailureClass.RETRYABLE, ErrorClassifier.classifyStatus(status))
        }
    }

    @Test
    fun `never-retry statuses - client errors plus 410 and 507`() {
        for (status in listOf(400, 401, 403, 404, 405, 410, 413, 415, 422, 451, 507)) {
            assertEquals("status $status must never retry", FailureClass.NEVER_RETRY, ErrorClassifier.classifyStatus(status))
        }
    }

    @Test
    fun `unknown 4xx never retries and unknown 5xx retries`() {
        assertEquals(FailureClass.NEVER_RETRY, ErrorClassifier.classifyStatus(418))
        assertEquals(FailureClass.NEVER_RETRY, ErrorClassifier.classifyStatus(499))
        assertEquals(FailureClass.RETRYABLE, ErrorClassifier.classifyStatus(599))
        assertEquals(FailureClass.RETRYABLE, ErrorClassifier.classifyStatus(520))
    }

    @Test
    fun `exceptions - timeouts and io retry, non-io never retries`() {
        assertEquals(FailureClass.RETRYABLE, ErrorClassifier.classifyException(SocketTimeoutException()))
        assertEquals(FailureClass.RETRYABLE, ErrorClassifier.classifyException(IOException("reset by peer")))
        assertEquals(FailureClass.NEVER_RETRY, ErrorClassifier.classifyException(IllegalStateException("bug")))
    }

    @Test
    fun `tls certificate and hostname failures never retry`() {
        assertEquals(
            FailureClass.NEVER_RETRY,
            ErrorClassifier.classifyException(
                SSLPeerUnverifiedException("Hostname cdn.example.com not verified"),
            ),
        )
        assertEquals(
            FailureClass.NEVER_RETRY,
            ErrorClassifier.classifyException(
                SSLHandshakeException("certificate rejected").apply {
                    initCause(CertificateException("self-signed certificate"))
                },
            ),
        )
        // Android/Conscrypt may wrap the validator failure below one
        // or more intermediate causes; the whole chain is inspected.
        assertEquals(
            FailureClass.NEVER_RETRY,
            ErrorClassifier.classifyException(
                SSLHandshakeException("handshake failed").apply {
                    initCause(
                        IOException(
                            "validation failed",
                            CertPathValidatorException("Trust anchor for certification path not found"),
                        ),
                    )
                },
            ),
        )
    }

    @Test
    fun `transient tls transport failures retry with the TLS_ERROR reason`() {
        val failures = listOf(
            SSLHandshakeException("Connection closed by peer").apply {
                initCause(IOException("Connection reset by peer"))
            },
            SSLException("Read error: I/O error during system call, Connection reset by peer"),
            SSLProtocolException("protocol error"),
        )
        for (failure in failures) {
            assertEquals(
                "$failure must retry on a fresh connection",
                FailureClass.RETRYABLE,
                ErrorClassifier.classifyException(failure),
            )
            assertEquals("TLS_ERROR", ErrorClassifier.reasonForException(failure))
        }
    }

    @Test
    fun `reasons are machine-readable codes`() {
        assertEquals("NOT_FOUND", ErrorClassifier.reasonForStatus(404))
        assertEquals("LINK_EXPIRED", ErrorClassifier.reasonForStatus(410))
        assertEquals("SERVER_STORAGE_FULL", ErrorClassifier.reasonForStatus(507))
        assertEquals("RATE_LIMITED", ErrorClassifier.reasonForStatus(429))
        assertEquals("TIMEOUT", ErrorClassifier.reasonForStatus(408))
        assertEquals("SERVICE_UNAVAILABLE", ErrorClassifier.reasonForStatus(503))
        assertEquals("HTTP_418", ErrorClassifier.reasonForStatus(418))
        assertEquals("TLS_ERROR", ErrorClassifier.reasonForException(SSLException("x")))
        assertEquals("TIMEOUT", ErrorClassifier.reasonForException(SocketTimeoutException()))
        assertEquals("TRUNCATED_BODY", ErrorClassifier.reasonForException(IOException("unexpected end of stream")))
    }

    @Test
    fun `retry-after is honoured on 429 and 503 and capped at 300s`() {
        assertEquals(5_000L, ErrorClassifier.retryDelayMs(429, "5", 0, now))
        assertEquals(5_000L, ErrorClassifier.retryDelayMs(503, "5", 0, now))
        // A larger value waits 300 s, not longer.
        assertEquals(300_000L, ErrorClassifier.retryDelayMs(429, "3600", 0, now))
        assertEquals(300_000L, ErrorClassifier.retryDelayMs(503, "600", 0, now))
        // HTTP-date form: 10 s in the future.
        assertEquals(
            10_000L,
            ErrorClassifier.retryDelayMs(429, "Wed, 01 Jan 2025 00:00:10 GMT", 0, 1_735_689_600_000L),
        )
    }

    @Test
    fun `retry-after is not honoured on other retryable statuses`() {
        // 500 with a Retry-After header still uses exponential backoff.
        val delay = ErrorClassifier.retryDelayMs(500, "30", 0, now, random = { 0.5 })
        assertEquals(2_000L, delay)
    }

    @Test
    fun `exponential backoff starts at 2s doubles and caps at 60s`() {
        val noJitter = { 0.5 } // jitter term is zero at random == 0.5
        assertEquals(2_000L, ErrorClassifier.backoffMs(0, noJitter))
        assertEquals(4_000L, ErrorClassifier.backoffMs(1, noJitter))
        assertEquals(8_000L, ErrorClassifier.backoffMs(2, noJitter))
        assertEquals(16_000L, ErrorClassifier.backoffMs(3, noJitter))
        assertEquals(32_000L, ErrorClassifier.backoffMs(4, noJitter))
        assertEquals(60_000L, ErrorClassifier.backoffMs(5, noJitter))
        assertEquals(60_000L, ErrorClassifier.backoffMs(10, noJitter))
    }

    @Test
    fun `backoff jitter stays within plus-minus 25 percent`() {
        for (attempt in 0..6) {
            val base = minOf(2_000L shl attempt, 60_000L)
            val low = ErrorClassifier.backoffMs(attempt) { 0.0 }
            val high = ErrorClassifier.backoffMs(attempt) { 1.0 }
            assertTrue("attempt $attempt low $low within band", low >= base * 3 / 4)
            assertTrue("attempt $attempt high $high within band", high <= base * 5 / 4)
            assertEquals("jitter span is half the base", base / 2, high - low)
        }
    }

    @Test
    fun `five-attempt cap - the sixth failure fails the download`() {
        for (attempt in 0..4) {
            assertTrue("attempt $attempt must still retry", ErrorClassifier.retryDelayMs(503, null, attempt, now) != null)
        }
        assertNull("attempt 5 must fail, not retry", ErrorClassifier.retryDelayMs(503, null, 5, now))
        assertNull("attempt 6 must fail, not retry", ErrorClassifier.retryDelayMs(503, null, 6, now))
        assertEquals(5, ErrorClassifier.MAX_ATTEMPTS_PER_EPISODE)
    }

    @Test
    fun `never-retry statuses return no delay at any attempt`() {
        for (status in listOf(400, 401, 403, 404, 405, 410, 413, 415, 422, 451, 507)) {
            assertNull("status $status must never delay/retry", ErrorClassifier.retryDelayMs(status, null, 0, now))
        }
    }

    @Test
    fun `stall threshold is 20 seconds`() {
        assertEquals(20_000L, StallWatchdog.DEFAULT_THRESHOLD_MS)
        var clock = 100_000L
        val watchdog = StallWatchdog(clockMs = { clock })
        assertTrue("silence under 20 s is not a stall", !watchdog.isStalled(90_000L))
        assertTrue("silence at exactly 20 s is not a stall", !watchdog.isStalled(80_000L))
        clock = 100_001L
        assertTrue("silence over 20 s is a stall", watchdog.isStalled(80_000L))
        // A slow-but-moving connection (bytes 1 s ago) never trips it.
        assertTrue(!watchdog.isStalled(99_500L))
    }

    @Test
    fun `retry-after cap constant is 300 seconds`() {
        assertEquals(300_000L, ErrorClassifier.RETRY_AFTER_CAP_MS)
        assertEquals(2_000L, ErrorClassifier.BACKOFF_INITIAL_MS)
        assertEquals(60_000L, ErrorClassifier.BACKOFF_CAP_MS)
        assertEquals(0.25, ErrorClassifier.JITTER_FRACTION, 0.0)
    }

    // ---- Phase 2.4 (T004): the 403 evidence rule (contract §2) ----

    @Test
    fun `evidence - 403 with a transferring sibling is host limit`() {
        assertEquals(
            EvidenceOutcome.HOST_LIMIT,
            ErrorClassifier.classifyWithEvidence(403, null, isFirstRequest = false, siblingTransferring = true),
        )
    }

    @Test
    fun `evidence - first-request 403 is auth expired even with no sibling`() {
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(403, null, isFirstRequest = true, siblingTransferring = false),
        )
    }

    @Test
    fun `evidence - 403 on all connections is auth expired not host limit`() {
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(403, null, isFirstRequest = false, siblingTransferring = false),
        )
    }

    @Test
    fun `evidence - single-worker 403 is auth expired`() {
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(403, null, isFirstRequest = false, siblingTransferring = false),
        )
    }

    @Test
    fun `evidence - 403 naming connection_limit in the body is host limit with no sibling`() {
        // Gate fix (FR-004, Phase 2 combined gate): the `connection-limit`
        // scenario answers 403 `{"error":"connection_limit"}` while no
        // sibling has received a byte yet; timing alone misclassifies
        // it as expired. The explicit body signal wins.
        assertEquals(
            EvidenceOutcome.HOST_LIMIT,
            ErrorClassifier.classifyWithEvidence(
                403, null, isFirstRequest = false, siblingTransferring = false,
                bodyNamesConnectionLimit = true,
            ),
        )
    }

    @Test
    fun `evidence - 403 naming connection_limit on the first request stays auth expired`() {
        // A first request cannot be refused for a connection limit —
        // nothing else is connected — so the body signal does not
        // override the first-request guard.
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(
                403, null, isFirstRequest = true, siblingTransferring = false,
                bodyNamesConnectionLimit = true,
            ),
        )
    }

    @Test
    fun `evidence - 403 with no body signal and no sibling stays auth expired`() {
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(
                403, null, isFirstRequest = false, siblingTransferring = false,
                bodyNamesConnectionLimit = false,
            ),
        )
    }

    @Test
    fun `evidence - 429 with no transferring sibling is retryable not refresh`() {
        assertEquals(
            EvidenceOutcome.RETRYABLE,
            ErrorClassifier.classifyWithEvidence(429, null, isFirstRequest = false, siblingTransferring = false),
        )
        assertEquals(
            EvidenceOutcome.RETRYABLE,
            ErrorClassifier.classifyWithEvidence(429, null, isFirstRequest = true, siblingTransferring = false),
        )
    }

    @Test
    fun `evidence - 429 with a transferring sibling is host limit`() {
        assertEquals(
            EvidenceOutcome.HOST_LIMIT,
            ErrorClassifier.classifyWithEvidence(429, null, isFirstRequest = false, siblingTransferring = true),
        )
    }

    @Test
    fun `evidence - reset with a transferring sibling is host limit, without is retryable`() {
        val reset = IOException("Connection reset by peer")
        assertEquals(
            EvidenceOutcome.HOST_LIMIT,
            ErrorClassifier.classifyWithEvidence(null, reset, isFirstRequest = false, siblingTransferring = true),
        )
        assertEquals(
            EvidenceOutcome.RETRYABLE,
            ErrorClassifier.classifyWithEvidence(null, reset, isFirstRequest = false, siblingTransferring = false),
        )
    }

    @Test
    fun `evidence - 410 is always auth expired even with a transferring sibling`() {
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(410, null, isFirstRequest = false, siblingTransferring = true),
        )
        assertEquals(
            EvidenceOutcome.AUTH_EXPIRED,
            ErrorClassifier.classifyWithEvidence(410, null, isFirstRequest = true, siblingTransferring = false),
        )
    }

    @Test
    fun `evidence - other statuses fall back to the static taxonomy`() {
        assertEquals(
            EvidenceOutcome.RETRYABLE,
            ErrorClassifier.classifyWithEvidence(503, null, isFirstRequest = false, siblingTransferring = false),
        )
        assertEquals(
            EvidenceOutcome.NEVER_RETRY,
            ErrorClassifier.classifyWithEvidence(404, null, isFirstRequest = false, siblingTransferring = false),
        )
        assertEquals(
            EvidenceOutcome.NEVER_RETRY,
            ErrorClassifier.classifyWithEvidence(507, null, isFirstRequest = false, siblingTransferring = true),
        )
    }

    @Test
    fun `isReset matches connection reset case-insensitively through causes`() {
        assertTrue(ErrorClassifier.isReset(IOException("Connection reset by peer")))
        assertTrue(ErrorClassifier.isReset(IOException("CONNECTION RESET")))
        assertTrue(ErrorClassifier.isReset(IOException("socket closed", IOException("connection reset"))))
        assertTrue(!ErrorClassifier.isReset(IOException("unexpected end of stream")))
        assertTrue(!ErrorClassifier.isReset(SocketTimeoutException()))
        assertTrue(!ErrorClassifier.isReset(IOException()))
    }

    // ---- Phase 2.4 (T045): jitter never shortens a Retry-After wait ----

    @Test
    fun `retry-after wait is never shortened by jitter`() {
        // Random at both extremes of the jitter band: the parsed wait is
        // returned exactly, never shortened (and never extended either —
        // jitter applies to exponential backoff only).
        assertEquals(10_000L, ErrorClassifier.retryDelayMs(429, "10", 0, now, random = { 0.0 }))
        assertEquals(10_000L, ErrorClassifier.retryDelayMs(429, "10", 0, now, random = { 1.0 }))
        assertEquals(300_000L, ErrorClassifier.retryDelayMs(429, "600", 0, now, random = { 0.0 }))
        assertEquals(300_000L, ErrorClassifier.retryDelayMs(503, "600", 0, now, random = { 1.0 }))
        assertEquals(5_000L, ErrorClassifier.retryDelayMs(503, "5", 4, now, random = { 0.0 }))
    }
}
