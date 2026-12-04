# Proof — CI-fix-33 Lane B: readErrorBodyPrefix crash (P0) + F09 403 investigation

Lane B, 2026-12-04. No push, no CI, no SSH/VPS from this lane.
Owner rule applied: fix properly ONCE, prove it locally, then E2E —
this crash must NOT be re-tested by run 8; run 8 only identifies the 403.

## 1. The crash (verified, not re-diagnosed)

E2E run 7 (47256931919) crashed 3×, all process `com.dreamsofts.neodm`,
all at the same line — `~/workspace/e2e-run7/logcat.txt`:

| # | Time (PKT) | PID / thread | Top frame |
|---|-----------|--------------|-----------|
| 1 | 03:22:33.375 | 8192 / DefaultDispatcher-worker-5 | `EngineImpl.readErrorBodyPrefix(EngineImpl.kt:5762)` |
| 2 | 03:28:19.815 | 10645 / DefaultDispatcher-worker-3 | same |
| 3 | 03:29:33.167 | 11132 / DefaultDispatcher-worker-4 | same |

Each crash lands ~28 ms after a `NeoDM/transfer:
host=download.thinkbroadband.com status=403 ua=present` line, via
`logErrorResponse(5785)` ← `downloadAttempt(6623)`. Exception:
`java.lang.NoSuchMethodError: No virtual method readNBytes(I)[B in
class Ljava/io/InputStream`.

Two defects in one function (`core-engine/.../engine/EngineImpl.kt`,
`readErrorBodyPrefix`):

- (a) It called `conn.body.readNBytes(512)`. `InputStream.readNBytes`
  is a Java 11 / Android **API 33+** API — `ApiSince=33` in the Android
  API reference (developer.android.com/reference/kotlin/java/io/InputStream;
  also Microsoft Learn's Xamarin binding lists
  `[Android.Runtime.Register("readNBytes", "(I)[B", ApiSince=33)]`),
  and "Since: 11" in the JDK docs. It compiles against the JDK 17
  classpath but does not exist at runtime on API 29–32. The emulator
  runs API 29; the owner's Poco M3 is API 29–31 — this crash would hit
  his phone on any 403. Regression from CI-fix-32's own new
  error-body logging code.
- (b) Its guard was `catch (_: Exception)`. `NoSuchMethodError` is an
  `Error`, not an `Exception`, so it escaped the fail-open guard —
  breaking the function's own documented promise ("Any read failure
  means 'no signal' — never a failure of its own").

## 2. The fix

### 2.1 New shared helper — `core-runtime/.../runtime/StreamCap.kt`

`fun readCappedBytes(stream: InputStream, maxBytes: Int): ByteArray`
— a manual `read(byte[], int, int)` loop (API level 1, safe on
minSdk 29). It **never throws**: any `Throwable` from the stream
(`IOException`, `NoSuchMethodError`, anything) ends the read and the
bytes read so far are returned (empty when the first read fails). The
stream is never closed by the helper. KDoc records the API-33 fact
with its sources (above).

### 2.2 `EngineImpl.kt`

- New `internal fun readErrorBodyPrefixFrom(stream: InputStream)`:
  `readCappedBytes(stream, 512)` + the existing sanitising (printable
  chars only, collapse whitespace, `take(300)`), wrapped in
  `catch (_: Throwable) → ""`. `internal` (not private) so the
  regression test can prove the guard directly. The private member
  `readErrorBodyPrefix(conn)` now delegates to it.
- `logErrorResponse` — whole body wrapped in `try / catch (Throwable)`:
  a diagnostic logger must never throw. Every step is guarded: the
  header reads, the body-prefix read, and the logcat write. (`HealLog.logDiagnostic`
  itself only catches `Exception`, so the outer guard is what makes
  the "never throws" promise hold for `Error`s too.) All three call
  sites are covered: `downloadAttempt` (6623, the crash site) and the
  two segment paths that pre-read the prefix (4473, 4965).

### 2.3 Tree sweep — same crash class, whole tree

Grep for `readNBytes | readAllBytes | transferTo | nullInputStream |
nullOutputStream | skipNBytes` over `*.kt` + `*.java` in `app`,
`core-*`, `feature-*`, `fulguris-core`, `harness`:

- **Main code, fixed (2 more sites):** `feature-browser/.../browser/MediaProber.kt`
  — `defaultPageFetcher` (:184) and `defaultByteFetcher` (:208) both
  called `readNBytes` inside a `catch (Exception)`. Same P0 crash on
  API 29 the first time the sniffer fetched a page/preview. Both now
  use `readCappedBytes` and `catch (Throwable)` (a fetcher returns
  null, never kills the caller's thread with an `Error`).
- **Test code only, harmless, left as-is:** `ProxySupportTest.kt:371,393`
  (`readNBytes`), `HealLogTest.kt:114,147` (`readAllBytes`),
  `ScenarioContractTest.kt:252` (`readAllBytes`) — all run on the JVM,
  where these APIs exist. No production code path reaches them.
- **Not the same class, no action:** Kotlin-stdlib `readBytes()` /
  `readText()` (`SessionRecovery.kt`, `OmniboxBar.kt`) — stdlib
  helpers implemented on `read(byte[], int, int)`, API-safe.
- **Main code after the fix: zero remaining API-33+ stream calls**
  (remaining `readNBytes` mentions are KDoc/comments only).

### 2.4 1DM research (research-first rule)

Searched `~/workspace/research_notes/1dm/` (decompiled 1DM 20.0 +
smali) for error-body reading. Every `getErrorStream()` hit is a
third-party SDK (AppLovin, Unity, Sentry, jsoup, ad SDKs) — **1DM's
own download engine has no error-body-reading pattern to copy**, so
there is nothing to port. The Android API-level facts in §1(a) are
the research for this fix, documented with sources in the `StreamCap`
KDoc and §1 above. No guessing.

## 3. Local proof (owner rule: FAIL old code, PASS new code)

### 3.1 New regression tests — `CiFix33Test.kt` (`:core-engine`)

10 tests, **10/10 pass**, fresh XML
`core-engine/build/test-results/testDebugUnitTest/TEST-com.dreamsofts.neodm.engine.CiFix33Test.xml`
(2026-12-04 04:13):

| Test | What it proves |
|------|----------------|
| `readCappedBytes returns the first 512 bytes and truncates longer bodies` | 600-byte body → exactly 512 bytes |
| `readCappedBytes returns short bodies whole` | "hello" round-trips |
| `readCappedBytes returns empty for zero or negative max` | guard |
| `readCappedBytes returns partial bytes when the stream fails midway` | "abc" then `IOException` → "abc" |
| `readCappedBytes never throws for an Error-throwing stream` | `read()` throwing `NoSuchMethodError` → empty, no throw |
| `error body prefix returns short and empty bodies` | "hello" → "hello", empty → "" |
| `error body prefix caps at 300 chars` | 600 bytes → 300 chars; 200 bytes → 200 chars |
| `error body prefix sanitises control characters and collapses whitespace` | `"a\0b\1c  \n\n  d\t\te"` → `"a b c d e"` |
| **`error body prefix swallows NoSuchMethodError from the stream`** | **THE regression guard — the exact run-7 condition; returns `""`, never throws** |
| `error body prefix swallows IOException from the stream` | `IOException` → `""` |

### 3.2 Both-directions proof — scratch test (run once, then deleted)

`CiFix33OldCodeScratchTest.kt` held a **verbatim copy of the pre-fix
function body** (`readNBytes(512)` + `catch (Exception)`) and two
tests; **2/2 pass** (XML 2026-12-04 ~04:14, file deleted afterwards,
no scratch file ships in this batch):

- `old code lets NoSuchMethodError escape on an Error-throwing stream`
  — **passes, i.e. the old code DOES throw**: the `NoSuchMethodError`
  escapes `catch (Exception)`. This is the run-7 crash, reproduced
  locally. The new code returns `""` for the same stream (§3.1).
- `old code passes the happy path on the JVM — why CI was green` —
  passes: `readNBytes` exists on the JVM test runtime, so a plain
  happy-path test can never catch this bug. Only the Error-stream
  test sees the API-29 condition.

### 3.3 Code-review note (what the JVM cannot reproduce, and why the proof still holds)

The literal API-29 condition — a runtime where `InputStream.readNBytes`
does not exist — **cannot be reproduced under JVM unit tests or
Robolectric**: the JVM classpath always provides the method, and
Robolectric's Android-all jar likewise shadows it. What CAN be
reproduced, and was, is the exact failure the missing method causes
at the call site: the invocation throws `NoSuchMethodError`, an
`Error` that the old `catch (Exception)` could not catch. The
Error-throwing stream in `CiFix33Test` throws that precise `Error`
from `read()`, which is what `readNBytes`'s own loop would hit on
API 29 — same exception type, same escape path, same worker death.
The new code's defence does not depend on the exception type at all:
**every I/O step is guarded** — each `read()` in `readCappedBytes`
is inside its own `try / catch (Throwable)`, the buffer bookkeeping
is inside an outer `try / catch (Throwable)`, the UTF-8 conversion
and sanitising in `readErrorBodyPrefixFrom` are inside
`try / catch (Throwable)`, and the whole `logErrorResponse` (header
reads + prefix read + logcat write) is inside `try / catch
(Throwable)`. There is no step left that can throw out of the
diagnostic path, whatever the runtime throws. The same standard was
applied to the `MediaProber` sweep fix: the shared helper is unit-
tested (§3.1); the two fetchers' wiring was verified by reading the
changed hunks (both now call the helper inside `catch (Throwable)`)
and by `MediaProberTest` staying green (§3.4). A JVM test of the
fetchers themselves could only exercise the happy path (network is
faked; `readNBytes` exists here), so it would prove nothing the
helper tests do not already prove — that is stated here rather than
padded with a vacuous test.

### 3.4 Delta verification (changed classes only)

| Check | Result |
|-------|--------|
| `CiFix33Test` (`:core-engine`) | **10/10 pass** (fresh XML, §3.1) |
| `CiFix31Test` (`:core-engine`, same logErrorResponse area) | **2/2 pass** (fresh XML 04:15) |
| `MediaProberTest` (`:feature-browser`, changed class) | **13/13 pass** (fresh XML 04:15) |
| `:app:assembleDebug` | **BUILD SUCCESSFUL** (04:16) |
| `ci.yml` md5 | `2d120c1f5a1db367e3f529162310bd91` — **unchanged** |

Gradle note: two runs hit the shared-daemon journal lock (other
lanes active); waited and retried per the shared-daemon rule —
no daemons killed, no `-Dorg.gradle.jvmargs` deviation (shared
2048m daemon throughout).

## 4. F09 — the 403 (secondary; crash fix was the priority)

### 4.1 What is now proven

- The StatFs fix from CI-fix-32 works: the transfer executes and
  logs `NeoDM/transfer: host=download.thinkbroadband.com status=403
  ua=present`. The remaining F09 piece is purely the 403 itself.
- **OkHttp + exact engine headers + HTTP/1.1 is NOT the cause.**
  From this VM, the engine's own OkHttp client (HTTP/1.1-only, same
  `User-Agent` / `Accept: */*` / `Accept-Encoding: identity`, trust-all
  TLS — scratch test, deleted) gets **200 for the transfer request
  and 206 for the probe request (`Range: bytes=0-0`)**,
  `server=nginx`. Plain curl agrees: 200 with the exact transfer
  header set, 206 with the probe header set, and 200 even with **no
  User-Agent at all**. (The `HeaderProfiles` comment "UA-less → 403
  from this VM" does **not** reproduce today — curl without a UA gets
  200; the guard's behaviour may be intermittent or IP-dependent.)
- The probe 403s too (`NeoDM/probe: ... status=403 reason=FORBIDDEN`
  03:22:32, ~1 s before the transfer 403): both engine paths fail the
  same way on the emulator, while every client from this VM succeeds.

### 4.2 What is ruled out

- Missing `Accept` (defaulted in CI-fix-32) — curl/OkHttp with the
  exact set get 200/206.
- `Accept-Encoding: identity` — already sent; curl with it gets 200.
- `Range` — probe-style `Range: bytes=0-0` gets 206, not 403.
- HTTP version — engine is HTTP/1.1-only and curl `--http1.1` gets 200.
- OkHttp's TLS/client fingerprint **from this VM** — OkHttp gets 200.
- A missing header in general: no header is provably required, because
  the full engine header set succeeds from this VM.

### 4.3 What is NOT ruled out — and a correction to an earlier claim

- **Emulator-egress IP reputation is still the prime suspect**
  (GitHub Actions Azure datacenter egress vs this VM's egress; the
  host is nginx, likely behind a bot guard that keys on datacenter
  IPs). It was previously recorded as "ruled out — WebView's own
  request succeeded". That is **not proven by the run-7 log**: the
  cited line (`sniffer: pipeline passed through .../1MB.zip`) only
  means `pipelineResponse == null` — the pipeline did not answer the
  request itself (`WebPageClient.kt:489`). It says nothing about the
  HTTP status WebView received, and no `onReceivedHttpError` line
  for thinkbroadband exists in the log. The sniffer observes the URL
  before any response. Egress-IP block is **not ruled out**.
- TLS fingerprint of OkHttp **on Android** vs this JVM's OkHttp may
  still differ slightly, but it cannot be isolated from this VM —
  only the response body can name the guard.

### 4.4 No header fix in this batch — deliberately

No fixable cause is proven, so no header was added. Guessing one
(e.g. adding `Accept-Language` / `Sec-Fetch-*` to mimic Chrome) would
violate the research-first rule and could not be verified off the
emulator. The fix for F09 is now the evidence path: with the crash
fixed, run 8's `logErrorResponse` will actually capture the body.

### 4.5 What run 8 must log (the identifier)

On flow 07 (thinkbroadband 1MB.zip), in logcat:

1. `NeoDM/probe: host=download.thinkbroadband.com status=...` — the
   probe's status (403 in run 7).
2. `NeoDM/transfer: host=download.thinkbroadband.com status=403 ua=present`
   — the transfer line (already present in run 7).
3. **New, the decisive line:** the `NeoDM/transfer` diagnostic from
   `logErrorResponse` — `server=... content-type=... content-length=...
   retry-after=... body=<first ≤300 chars of the error body>`. A
   bot-guard page names itself in the body ("Attention Required", a
   ray/request id, `connection_limit`, a challenge page); a plain
   nginx 403 names nothing. If `body=` is empty and `server=nginx`
   with a small `content-length`, the 403 is a bare server refusal
   and the next step is egress-IP evidence (compare the emulator's
   egress IP against the host's policy), not headers.
4. The download attempt must then proceed to its normal 403 handling
   (no crash, no worker death) — the absence of a `FATAL EXCEPTION`
   after the transfer line is itself the crash-fix verdict.

## 5. Files changed (Lane B only)

| File | Change |
|------|--------|
| `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/StreamCap.kt` | **New.** `readCappedBytes` — API-29-safe capped read, never throws. |
| `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` | `readErrorBodyPrefix` delegates to new `internal readErrorBodyPrefixFrom` (manual read + `catch Throwable`); `logErrorResponse` fully guarded with `catch (Throwable)`. |
| `feature-browser/src/main/java/com/dreamsofts/neodm/browser/MediaProber.kt` | Both fetchers: `readNBytes` → `readCappedBytes`, `catch (Exception)` → `catch (Throwable)`. |
| `core-engine/src/test/java/com/dreamsofts/neodm/engine/CiFix33Test.kt` | **New.** 10 regression tests (§3.1). |
| `specs/025-1dm-logic-parity/proof-ci-fix-33-lane-b.md` | This file. |

Deleted after use (not in the batch): `CiFix33OldCodeScratchTest.kt`
(both-directions proof), `ThinkbroadbandScratchTest.kt` (F09 OkHttp
discriminator). `ci.yml` untouched (md5 §3.4). No push, no CI run,
no SSH/VPS from this lane.

## 6. Readiness for the batch push

**Ready.** The crash is fixed and proven locally in both directions
(§3.1–§3.2), the sweep found and fixed the only other live
occurrences (§2.3), delta tests + `assembleDebug` are green (§3.4),
and F09 needs no code change — run 8's (manual, per the new
workflow_dispatch-only trigger) error-body capture is the identifier
(§4.5). One caveat for the parent: the run-7 memory note says
"IP block ruled out" — §4.3 corrects that; egress-IP reputation is
still the prime F09 suspect, and run 8's `body=` line is what will
confirm or kill it.
