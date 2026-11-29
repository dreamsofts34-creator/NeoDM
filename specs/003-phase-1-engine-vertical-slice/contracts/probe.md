# Contract: `ProbeClient` (`:core-network`)

**Feature**: `003-phase-1-engine-vertical-slice` | **Spec**: FR-001–FR-010,
FR-029 | **Research**: `../research.md` Decisions 2–6

## Interface (Kotlin, `:core-network`)

```kotlin
interface ProbeClient {
    /** Never throws for HTTP-level outcomes — failures are in ProbeResult. */
    suspend fun probe(url: String): ProbeResult
}

data class RedirectHop(val url: String, val status: Int)

data class ProbeResult(
    val finalUrl: String,
    val redirectTrail: List<RedirectHop>,
    val totalBytes: Long?,          // null = unknown / chunked
    val rangeSupported: Boolean,    // true ONLY on 206 + valid Content-Range
    val etag: String?,              // strong ETag only
    val etagWeak: String?,          // W/ ETag, diagnostics only
    val lastModified: String?,      // raw Last-Modified header
    val fileName: String,           // sanitized (see below)
    val mimeType: String?,
    val isTrap: Boolean,            // Content-Type text/html where a file was expected
    val failureReason: String?,     // null on success
)
```

## Behavioural contract

1. **Request order**: `GET` + `Range: bytes=0-0` +
   `Accept-Encoding: identity` first; `HEAD` only as a fallback
   (research Decision 3). The probe body is **never** read beyond the
   first byte (the 1-byte range) — the response body is closed
   immediately after headers are read.
2. **Redirects**: manual loop, max **20 hops**, trail recorded; 21st
   hop or a repeated URL → `failureReason = "TOO_MANY_REDIRECTS"`.
   Cross-host hops drop `Authorization`/`Cookie` (research Decision 2).
3. **Size**: from `Content-Range: bytes 0-0/TOTAL` on a 206. A 200 to
   the ranged GET → `rangeSupported = false`, `totalBytes` from
   `Content-Length` when present, else null (stream mode, not an
   error). Sizes are `Long` end to end (≥4 GiB exact, FR-009).
4. **Validators**: strong ETag (no `W/` prefix) → `etag`; `W/` ETag →
   `etagWeak` only; `Last-Modified` → `lastModified` verbatim.
5. **File name**: `Content-Disposition` `filename*=` (RFC 5987) →
   `filename=` → URL last path segment → `download` fallback; then
   sanitization (research Decision 6): no separators/control chars/
   reserved names, **255 UTF-8 bytes** max preserving the extension,
   collision resolved by the *caller* at publish time (`name (1).ext`) —
   that caller is the Publisher (spec FR-006/FR-019), the single owner
   of collision resolution; the sanitizer ships no collision helper.
6. **Trap**: `Content-Type: text/html` (ignoring parameters, e.g.
   `; charset=…`) → `isTrap = true`; the caller must not treat it as
   a downloadable file (FR-008).
7. **TLS**: self-signed / invalid TLS → `failureReason = "TLS_ERROR"`,
   never silently accepted (FR-010). The probe client uses the default
   `X509TrustManager` — no custom trust manager exists in Phase 1.
8. **Timeouts**: probe connect 10 s, read 10 s (OkHttp defaults kept —
   the probe is one small request; the download client's
   `readTimeout = 0` rule does **not** apply here).

## Test contract

Every probe assertion in spec US-1 maps to a harness scenario
(research Decision 19): `range-ok`, `no-range`, `head-405`,
`weak-etag`, `chunked`, `range-200`, `redirect-chain`, plus unit tests
for `Content-Disposition` parsing and sanitization (no harness
scenario covers those headers).
