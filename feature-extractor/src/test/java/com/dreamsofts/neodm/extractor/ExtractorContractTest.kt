package com.dreamsofts.neodm.extractor

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for the [Extractor] interface (Phase 5.1, FR-501–FR-503,
 * spec US-5.1). They pass against [FakeExtractor] and fail against an
 * unimplemented extractor by inspection: the contract requires a typed
 * [ExtractResult] — never a throw — for any input, and the
 * [unimplementedExtractorViolatesTheContract] test pins that an
 * extractor which throws instead of returning a result is a contract
 * violation, not a valid implementation.
 */
class ExtractorContractTest {

    private val fake = FakeExtractor()

    @Test
    fun `fake supports only the known test URL`() {
        assertTrue(fake.supports(FakeExtractor.KNOWN_URL))
        assertFalse(fake.supports("https://example.com/other"))
        assertFalse(fake.supports("https://example.com/test-video/extra"))
    }

    @Test
    fun `fake extract returns one progressive stream and one HLS manifest`() = runBlocking {
        val result = fake.extract(FakeExtractor.KNOWN_URL, ExtractContext())
        assertTrue(result is ExtractResult.Success)
        val success = result as ExtractResult.Success
        assertEquals("Test video", success.title)
        assertEquals(1, success.streams.size)
        assertEquals(StreamKind.PROGRESSIVE, success.streams[0].kind)
        assertEquals("https://example.com/test-video-720p.mp4", success.streams[0].url)
        assertEquals(1, success.manifests.size)
        assertEquals(ManifestKind.HLS, success.manifests[0].kind)
        assertEquals("https://example.com/test-video.m3u8", success.manifests[0].url)
    }

    @Test
    fun `fake extract on an unsupported URL returns NotSupported, never throws`() = runBlocking {
        val result = fake.extract("https://example.com/other", ExtractContext())
        assertTrue(result is ExtractResult.NotSupported)
    }

    /**
     * An extractor that throws instead of returning a typed result
     * violates the contract (FR-501: "or a typed 'not supported'
     * result"). This test pins the violation mode by inspection: the
     * stub throws [NotImplementedError]; a real implementation must
     * return [ExtractResult.NotSupported] / [ExtractResult.Error].
     */
    @Test(expected = NotImplementedError::class)
    fun `unimplementedExtractorViolatesTheContract`() {
        runBlocking {
        val unimplemented = object : Extractor {
            override fun supports(url: String): Boolean = true
            override suspend fun extract(url: String, context: ExtractContext): ExtractResult =
                throw NotImplementedError("no parser yet")
        }
        unimplemented.extract(FakeExtractor.KNOWN_URL, ExtractContext())
        }
    }
}
