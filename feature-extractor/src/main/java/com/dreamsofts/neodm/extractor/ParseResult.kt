package com.dreamsofts.neodm.extractor

/**
 * The typed result of a manifest parse (Phase 5.2, FR-512–FR-516,
 * contracts §9.4–§9.6): a parser never throws for a bad input — it
 * returns [Err] with a clear reason. DRM is [Err] with reason exactly
 * `"DRM not supported"` (never a key fetch, never a circumvention
 * attempt); a malformed manifest is [Err] with a `"Malformed
 * manifest: …"` reason; a bound exceeded is [Err] naming the bound.
 * The extractor maps [Err] to `ExtractResult.Error` unchanged.
 */
sealed interface ParseResult<out T> {
    /** The manifest parsed cleanly. */
    data class Ok<T>(val value: T) : ParseResult<T>

    /** The manifest could not be used, for the stated reason. */
    data class Err(val reason: String) : ParseResult<Nothing>
}
