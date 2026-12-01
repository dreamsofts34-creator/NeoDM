package com.dreamsofts.neodm.fulguris.view

import android.net.http.SslError
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Spec 021 A-07: an SslError's primary error maps to Chrome's
 * interstitial code.
 */
class SslErrorCodeTest {

    @Test
    fun `untrusted maps to authority invalid`() {
        assertEquals("NET::ERR_CERT_AUTHORITY_INVALID", sslErrorCode(SslError.SSL_UNTRUSTED))
    }

    @Test
    fun `expired and not-yet-valid and date-invalid map to date invalid`() {
        assertEquals("NET::ERR_CERT_DATE_INVALID", sslErrorCode(SslError.SSL_EXPIRED))
        assertEquals("NET::ERR_CERT_DATE_INVALID", sslErrorCode(SslError.SSL_NOTYETVALID))
        assertEquals("NET::ERR_CERT_DATE_INVALID", sslErrorCode(SslError.SSL_DATE_INVALID))
    }

    @Test
    fun `id mismatch maps to common name invalid`() {
        assertEquals("NET::ERR_CERT_COMMON_NAME_INVALID", sslErrorCode(SslError.SSL_IDMISMATCH))
    }

    @Test
    fun `invalid and unknown map to cert invalid`() {
        assertEquals("NET::ERR_CERT_INVALID", sslErrorCode(SslError.SSL_INVALID))
        assertEquals("NET::ERR_CERT_INVALID", sslErrorCode(999))
    }
}
