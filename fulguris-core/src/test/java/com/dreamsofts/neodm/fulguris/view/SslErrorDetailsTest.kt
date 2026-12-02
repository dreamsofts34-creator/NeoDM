package com.dreamsofts.neodm.fulguris.view

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Spec 025 H (§14): the SSL error details are joined with " - "
 * separators — no "❌ " prefix, no blank lines between them.
 */
@RunWith(RobolectricTestRunner::class)
class SslErrorDetailsTest {

    @Test
    fun `several details join with dash separators`() {
        assertEquals(
            "The certificate is not trusted - The certificate has expired",
            joinSslErrorDetails(listOf("The certificate is not trusted", "The certificate has expired")),
        )
    }

    @Test
    fun `one detail stays itself`() {
        assertEquals("The certificate is not trusted", joinSslErrorDetails(listOf("The certificate is not trusted")))
    }

    @Test
    fun `no details join to empty`() {
        assertEquals("", joinSslErrorDetails(emptyList()))
    }
}
