package com.dreamsofts.neodm.extractor

/**
 * Extractor registry (Phase 5.1, FR-501, T100, contracts §9.1): the
 * single [Extractor] the app binds. Extractors register in order —
 * the first one whose [Extractor.supports] matches a URL handles it.
 *
 * Registration is startup-only (the app registers its extractors
 * before the first extraction; the registry never mutates during a
 * download). `extract` reads a snapshot copy, so a concurrent register
 * can never see a half-built list.
 *
 * The fake extractor is the debug/test seam (T100): it is registered
 * only under `BuildConfig.DEBUG` (see `AppModule.provideExtractor`)
 * and in tests via [default]. Production extractors register here in
 * their own chunks — the generic manifest extractor in 5.2/5.3, the
 * site extractors in 5.6. No feature code ever holds a parser or a
 * concrete extractor directly (enforced by `ExtractorArchitectureTest`).
 */
class ExtractorRegistry : Extractor {

    private val extractors = mutableListOf<Extractor>()

    /** Registers [extractor] at the end of the order. Startup-only. */
    @Synchronized
    fun register(extractor: Extractor) {
        extractors += extractor
    }

    override fun supports(url: String): Boolean =
        synchronized(this) { extractors.any { it.supports(url) } }

    override suspend fun extract(url: String, context: ExtractContext): ExtractResult {
        val extractor = synchronized(this) { extractors.firstOrNull { it.supports(url) } }
            ?: return ExtractResult.NotSupported("no extractor handles this URL")
        return extractor.extract(url, context)
    }

    companion object {
        /**
         * A registry with only the fake extractor (T100) — the
         * debug/test seam. The app media flow can run end-to-end with
         * the fake before any real parser exists.
         */
        fun default(): ExtractorRegistry =
            ExtractorRegistry().also { it.register(FakeExtractor()) }
    }
}
