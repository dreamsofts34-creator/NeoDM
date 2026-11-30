# Phase 1 — Research

**Feature**: `003-phase-1-engine-vertical-slice` | **Date**: 2026-11-26
**Spec**: `specs/003-phase-1-engine-vertical-slice/spec.md`
**Sources**: `docs/plan.md` Phase 1 (§1.1–§1.6), `docs/architecture.md`,
`docs/automation-design.md` NIA Sprint 1, `.specify/memory/constitution.md`.
**Method**: every external fact below was checked against the project's own
docs first, then verified against the pinned library version or the platform
docs / RFC text. No version in `gradle/libs.versions.toml` changes in this
phase — every decision below works with the pinned versions.

## Decision 1 — Two OkHttp clients (download vs probe)

- **Decision**: `:core-network` owns two `OkHttpClient` instances from the
  pinned OkHttp **5.4.0** (catalog; changelog 2026-06-08 confirms 5.4.0 is a
  real release; 5.5.1 exists but there is no reason to upgrade mid-phase).
  (a) **Download client**: `protocols = [Protocol.HTTP_1_1]`,
  `retryOnConnectionFailure = false` (the engine owns retry — OkHttp's
  silent recovery would hide failures from the taxonomy),
  `followRedirects = false` (see Decision 2),
  `CookieJar = NO_COOKIES` (default; Phase 1 sends no cookies at all),
  `connectTimeout = 10 s` (OkHttp default, kept),
  `readTimeout = 0` (disabled; the stall watchdog in Decision 9 owns the
  20 s rule — OkHttp's default 10 s read timeout would fire *before* the
  spec's 20 s stall threshold and misclassify stalls as timeouts).
  (b) **Probe/general client**: default protocols (HTTP/2 + HTTP/1.1),
  probe connect timeout **10 s** and read timeout **10 s** (OkHttp
  defaults kept — the probe is one small request). These are the
  probe's own timeouts: they do **not** inherit the download client's
  `readTimeout = 0` (Decision 9). Used for the probe and any later
  preview/health calls.
- **Rationale**: architecture.md §1.3/§2.3 already locks this in (HTTP/2
  multiplexes all of a host's requests onto one TCP connection, which
  would collapse multi-connection downloading in Phase 2 and hides
  per-connection behaviour now). `protocols(List<Protocol>)` is a stable
  `OkHttpClient.Builder` API in 5.4.0.
- **Alternatives considered**: one client with per-request protocol
  override — rejected, OkHttp has no per-request protocol override;
  Cronet/HTTP-3 — rejected, out of scope until Sprint 3 and OkHttp has no
  HTTP/3.
- **Note**: OkHttp 5.x initialises via AndroidX Startup automatically; do
  not disable the initializer and do not call `OkHttp.initialize()`
  manually. If a future build disables Startup, this becomes a crash —
  recorded here so the Analyze gate can check the manifest.

## Decision 2 — Redirects: manual loop, not OkHttp's follower

- **Decision**: `followRedirects = false` on both clients. The probe and
  the download worker implement their own redirect loop: follow 301/302/
  303/307/308 via the `Location` header, at most **20 hops** (spec
  clarification), recording each hop's URL + status into
  `ProbeResult.redirectTrail`. A 21st redirect or a repeated URL (loop)
  fails with reason `TOO_MANY_REDIRECTS`. On a cross-host hop
  (scheme/host/port differ) the loop **drops** `Authorization` and any
  `Cookie` header before the next request; same-host hops keep them.
- **Rationale**: OkHttp's own `RetryAndFollowUpInterceptor` also caps at
  `MAX_FOLLOW_UPS = 20` and also strips `Authorization` on a
  cross-host redirect (verified from OkHttp source), so the *numbers*
  agree — but OkHttp's counter also counts auth challenges, it throws a
  bare `ProtocolException("Too many follow-up requests")` with no trail,
  and it gives the engine no hop list for `ProbeResult`. The spec needs
  an exact hop count, a trail, and a clear reason string, so the loop
  belongs in our code. The harness `redirect-chain` scenario (3 hops,
  same-host → cross-scheme/port to TLS `range-ok`) exercises the loop.
- **Alternatives considered**: keep `followRedirects = true` and map the
  `ProtocolException` — rejected (no trail, ambiguous count, reason
  string is OkHttp-internal wording).
- **Gap found**: the harness has **no >20-hop / loop scenario** — the
  longest chain is 3 hops. The loop/timeout behaviour therefore cannot
  be proven against the harness as-is. The Implement team must add one
  harness scenario (`redirect-loop`: a 2-URL loop) following
  `harness/SCENARIOS.md` "Adding a scenario" (one `Scenario` definition
  + one doc entry; the doc test enforces the 1:1 count). Until then the
  >20-hop test is a unit test against a fake `Call.Factory`, not a
  harness proof — the proof report (1.5) must say so.

## Decision 3 — Probe order: GET Range 0-0 first, HEAD only as fallback

- **Decision**: `ProbeClient.probe(url)` issues `GET` with
  `Range: bytes=0-0` + `Accept-Encoding: identity` first. Only if that
  request fails at the transport level with no response (or returns a
  status the probe cannot interpret, e.g. 405 on GET — rare) does it fall
  back to `HEAD`. A HEAD 405 never fails the probe (harness `head-405`).
  Size comes from `Content-Range: bytes 0-0/TOTAL` on a 206; a 200 to the
  ranged GET means **no-range / stream mode**, not an error (harness
  `range-200`). `Accept-Ranges: bytes` alone is **never** proof of range
  support (CDNs misreport it) — only 206 + valid `Content-Range` is
  (FR-029). Chunked / no-`Content-Length` → `totalBytes = null`
  (harness `chunked`).
- **Rationale**: constitution VI + plan 1.1; the harness scenarios
  (`range-ok`, `no-range`, `head-405`, `range-200`, `chunked`,
  `weak-etag`) exist precisely to pin this order.
- **Alternatives considered**: HEAD first (cheaper) — rejected by the
  spec and by evidence (HEAD 405 servers, wrong HEAD lengths).

## Decision 4 — Validators: strong ETag or Last-Modified date only

- **Decision**: `If-Range` carries the **strong** ETag (no `W/` prefix)
  when one was recorded, else the `Last-Modified` HTTP-date. A weak
  (`W/`) ETag is stored as `etagWeak` for display/diagnostics only and
  is **never** sent as `If-Range` and never marks resume safe. If
  neither validator exists, resume is unsafe → restart with reason
  `RESUME_UNSAFE_NO_VALIDATOR` (FR-028). On resume the engine first
  re-probes and compares validators; on mismatch it restarts from zero
  with reason `FILE_CHANGED` (FR-025/FR-030) — it does **not** rely on
  the server's 200-vs-206 fork alone, because a server may answer 206
  to a stale offset.
- **Rationale**: RFC 9110 §13.1.5 — `If-Range` accepts an entity-tag or
  an HTTP-date; a weak tag "by rule cannot match" (verified against RFC
  summaries and the harness: `weak-etag` answers 200 to a weak
  `If-Range`, i.e. full-body). A strong ETag promises byte-for-byte
  identity; `Last-Modified` has 1-second resolution, so it is the
  fallback, not the equal — a same-second edit can slip past it, which
  the final SHA-256 verify (Decision 11) still catches.
- **Alternatives considered**: `If-Match`/`If-Unmodified-Since`
  alongside `If-Range` — rejected, RFC 9110 says a server must ignore
  `Range` when `If-Range` is combined with other conditionals.

## Decision 5 — Content-Disposition: custom RFC 5987 parser

- **Decision**: `:core-network` ships a small pure-Kotlin
  `ContentDisposition` parser (unit-testable, no Android): prefer
  `filename*=` — `charset'lang'percent-encoded` per RFC 5987 (decode
  percent-escapes with the named charset, UTF-8 default; unknown
  charset → fall back to `filename=`); then quoted/unquoted `filename=`;
  then the URL's last path segment; then a safe default
  (`download` + extension from MIME if known). OkHttp exposes no public
  Content-Disposition API, so there is nothing to reuse.
- **Rationale**: FR-005. The harness has no dedicated
  Content-Disposition scenario file — the path-traversal case is a
  probe assertion in the spec (US-1 #4); the Implement team writes unit
  tests with hand-built headers (including `../`, absolute paths,
  `filename*=UTF-8''%E2%82%AC...`, and malformed values).
- **Alternatives considered**: Apache Commons / Retrofit converter —
  rejected, a 100-line parser beats a new dependency for one header.

## Decision 6 — File-name sanitization

- **Decision**: sanitizer (pure Kotlin, `:core-network`, shared with the
  publish step) strips: `/`, `\`, NUL + all control chars (U+0000–
  U+001F, U+007F), `: * ? " < > |`, leading `.`s, trailing spaces/dots,
  and Windows reserved stems (`CON PRN AUX NUL COM1–9 LPT1–9`,
  case-insensitive — the file may later be shared to Windows). Empty
  result → `download` (+ extension). Length cap **255 UTF-8 bytes**
  (spec clarification), truncating the *base* name while preserving the
  extension (truncate on a UTF-8 boundary, never split a code point).
  Collision in `Download/` → `name (1).ext`, `name (2).ext`, … — but
  collision resolution is the **Publisher's job at publish time**
  (spec FR-006/FR-019), not the sanitizer's: the sanitizer is pure
  Kotlin with no storage access and ships no collision helper. The
  final name is written back to the record (FR-006/FR-020). A
  server-supplied name is never used as a path.
- **Rationale**: FR-006; 255 bytes is the ext4/f2fs file-name limit
  (bytes, not chars — hence UTF-8 counting, not `String.length`).
- **Alternatives considered**: MediaStore's own auto-rename only —
  rejected, the name must already be safe before it reaches the
  `DISPLAY_NAME` (a `../` must never be *offered* to the provider).

## Decision 7 — Error taxonomy (spec lists + two principled additions)

- **Decision**: classification lives in `:core-engine`
  (`ErrorClassifier`, pure Kotlin, unit-tested against every harness
  fault):
  - **Retryable**: timeouts (`SocketTimeoutException`,
    connect/read/connect-timeout), resets mid-body (`IOException` on
    read / unexpected EOF), truncated body (bytes < declared
    `Content-Length` — OkHttp surfaces this as `ProtocolException`
    "unexpected end of stream"), 408, 429, 500/502/503/504.
    `Retry-After` honoured on **429 and 503** (parse seconds *or*
    HTTP-date; cap **300 s**; a larger value waits 300 s), other
    retryable failures use exponential backoff **2 s → doubling → cap
    60 s, ±25% jitter**, at most **5 attempts per failure episode**,
    then FAILED with the recorded reason (spec clarifications).
  - **Never-retry**: 400/401/403/404/405/413/415/422/451 (spec) **plus
    410 Gone and 507 Insufficient Storage**. 410: RFC 9110 defines Gone
    as permanently unavailable — retrying the same URL cannot succeed,
    and the refresh path (`LinkRefresher`) has no Phase 1 implementor,
    so it must fail at once with reason `LINK_EXPIRED` (the harness
    `signed-url-expiry` scenario answers 410 after expiry). 507: the
    harness `disk-full` scenario answers 507 for a *simulated* full
    disk; retrying a full disk inside an episode wastes the 5 attempts
    and delays the clear error. **Status (Analyze repair round 1,
    2026-11-26): CONFIRMED — both additions are now normative in spec
    FR-031, as is 408 in the retryable list; the taxonomy tests assert
    exactly the FR-031 lists.** Note the label split: server 507 is
    this never-retry class, while a *local* device disk-full (ENOSPC)
    pauses with `OUT_OF_SPACE` per FR-018 — the two must not be
    conflated.
  - **Stall**: no bytes for **>20 s** on an open connection → drop the
    connection, re-queue from the durable offset; counts as one retry
    attempt (FR-032/FR-033).
  - **416**: never a retry loop — re-probe, then restart from zero with
    reason `OFFSET_REJECTED` (FR-027; harness `out-of-range-416`).
  - **200 to a ranged resume**: discard `.part`, restart from zero
    (FR-026; harness `range-200`, `mid-download-change`).
  - **TLS errors** (`SSLHandshakeException`, `SSLPeerUnverifiedException`,
    certificate errors): fail at once with reason `TLS_ERROR` — never
    silently accepted, no user prompt exists in this phase (FR-010).
    Note OkHttp's `retryOnConnectionFailure` is **off** on the download
    client so none of the above is double-retried inside OkHttp.
- **Rationale**: FR-031/FR-032 + automation-design.md Sprint 1; the
  harness scenarios `rate-limited-429` (Retry-After 5 s), `unavailable-503`,
  `dropped-connection`, `reset-connection`, `truncated-body`,
  `signed-url-expiry`, `disk-full`, `mid-download-change` each map to
  exactly one class above.
- **Alternatives considered**: blanket "all 5xx retryable" — rejected
  for 507 (see above); OkHttp's built-in retry — rejected, it is
  connection-level only and invisible to the taxonomy/retry-count.

## Decision 8 — Retry-After parsing

- **Decision**: parse `Retry-After` as decimal seconds first; if that
  fails, parse as an IMF-fixdate HTTP-date and compute
  `max(0, date - now)`; unparseable/missing → fall back to the
  exponential backoff for that attempt. Cap at 300 s either way.
  Jitter (±25%) applies to the *backoff* path; a server-directed
  `Retry-After` wait is honoured as given (up to the cap) — jittering a
  server's explicit instruction would disobey it.
- **Rationale**: RFC 9110 §10.2.3 defines both forms. The harness sends
  seconds (`Retry-After: 5`).

## Decision 9 — Stall detection: watchdog, not readTimeout

- **Decision**: download client `readTimeout = 0` (infinite). The
  worker wraps the response `BufferedSource` in a `ForwardingSource`
  that records the last-byte timestamp; a watchdog coroutine (same
  scope, `delay`-loop) cancels the `Call` when `now - lastByte > 20 s`.
  Cancellation surfaces as an `IOException` classified retryable
  (Decision 7) and the unfinished work re-queues from the durable
  offset. Slow-but-moving servers (harness `slow`, 256 KiB/s) never
  trip the watchdog because bytes keep arriving.
- **Rationale**: OkHttp's `readTimeout` is per-read, not per-stall, and
  its 10 s default is *shorter* than the spec's 20 s stall rule — using
  it would misclassify stalls. A byte-timestamp watchdog is the only
  mechanism that measures "no bytes for 20 s".
- **Alternatives considered**: `readTimeout(25 s)` — rejected, a
  single slow read (e.g. a 30 s chunk gap on a throttled server) would
  be killed even though bytes were flowing before; per-read timeouts
  measure gaps between reads, not total silence, only approximately.

## Decision 10 — Storage: preflight + reservation

- **Decision**: before writing, the engine runs a free-space preflight
  with `StatFs` on the `.part` volume: required =
  `totalBytes + totalBytes` (file + publish copy, FR-018) when the size
  is known; unknown length → size preflight skipped, disk-full
  mid-download pauses with `OUT_OF_SPACE` (FR-018). It then reserves
  space with `StorageManager.allocateBytes(FileDescriptor, bytes)` on
  the open `.part` file — verified against Android docs: the
  FD-overload needs **no permission**, guarantees allocation or throws,
  and fast allocation is supported in private app-data directories
  (exactly where `.part` lives). Guard with `isAllocationSupported(fd)`;
  where unsupported, fall back to `setLength(totalBytes)` + the StatFs
  preflight (documented as weaker: sparse files do not reserve).
  `getAllocatableBytes(uuid)` is the pre-check for "will allocation
  even succeed" before attempting it.
- **Rationale**: architecture.md §2.3/§5 (G-08: sparse `setLength`
  does not reserve; a mid-download disk-full is the failure to avoid).
- **Alternatives considered**: `posix_fallocate` via JNI — rejected,
  `allocateBytes` is the platform API for this; writing a probe file —
  rejected, wasteful and racy.

## Decision 11 — Verify + publish in one pass (MediaStore)

- **Decision**: on completion the engine (a) size-checks `.part`
  against `totalBytes` when known, (b) inserts a MediaStore entry into
  `MediaStore.Downloads` with `DISPLAY_NAME` (sanitized, Decision 6),
  `MIME_TYPE`, `RELATIVE_PATH = "Download/"`,
  `IS_PENDING = 1`, (c) streams `.part` → the entry's
  `ContentResolver.openOutputStream(uri)` while feeding a streaming
  `MessageDigest` (SHA-256) — **one read pass, no extra verify pass** —
  (d) on hash match (against `expectedHash` when supplied, else against
  the probe-time expectation of "bytes copied == size" — the FR-019
  fallback: with no expected hash the pass criterion is bytes copied
  == declared size when the size is known, and a clean copy when it is
  unknown) sets
  `IS_PENDING = 0` and marks COMPLETED; on mismatch deletes the entry
  (`ContentResolver.delete(uri)`) and FAILS with reason
  `HASH_MISMATCH`. **The Publisher is the single owner of whole-file
  SHA-256 verification** (spec FR-019/FR-038); checkpointing code
  references it and does not restate it. The `.part` is deleted only after the publish is
  verified. A crash in PUBLISHING leaves `publishState = PENDING_ENTRY`
  + the pending URI in Room; the startup Doctor (Phase 1 observes only
  — the *reconcile* itself is a Phase 2.12 job, but the *record* that
  makes reconcile possible is written here) finds it via the stored
  URI; Phase 1 recovery rule: on restart, a PENDING_ENTRY whose URI
  still exists with `IS_PENDING = 1` is **deleted** (never left as a
  visible half-file, never published twice) and the download returns
  to VERIFYING to re-publish from the intact `.part` (FR-020).
- **Rationale**: verified against Android docs + architecture.md §5:
  `IS_PENDING` + `RELATIVE_PATH` exist from **API 29** (minSdk is 29,
  so no version branch is needed), and inserting into
  `MediaStore.Downloads` needs **no storage permission** and no
  `MANAGE_EXTERNAL_STORAGE` (constitution IX). `openOutputStream` is
  sequential — correct for the copy pass; random-access FD writing is
  only the *benchmark* variant (Decision 12).
- **Alternatives considered**: DownloadManager system service —
  rejected, it owns its own queue/state and cannot give the engine
  Range/resume/verify control; direct `File` write to `Download/` —
  rejected, blocked by scoped storage since API 29.

## Decision 12 — 1 GiB publish benchmark (data, not behaviour)

- **Decision**: the benchmark uses the harness itself:
  `--file-size 1GiB` serves the same deterministic byte pattern
  extended to 1 GiB (no 1 GiB fixture stored anywhere), with the
  expected SHA-256 computed from the pattern
  (`DeterministicBytes.sha256(1 GiB)`). Measure on a real phone:
  (1) `.part` → MediaStore copy time + throughput; (2) *if feasible*,
  a direct-MediaStore-FD variant — `openFileDescriptor(uri, "rw")` +
  `FileChannel` positional writes of the same 1 GiB — and its speed.
  Both numbers go into the proof report (1.5); neither changes Phase 1
  behaviour (spec clarification).
- **Rationale**: spec FR-023; the harness `--file-size` flag already
  accepts sizes (`10MiB` syntax), so no harness change is needed for
  the benchmark itself.

## Decision 13 — Durability ordering + checkpoints (Room is the only truth)

- **Decision**: worker writes bytes to `.part` via `FileChannel` →
  `FileChannel.force(false)` (fsync) → **only then** a Room transaction
  commits `downloadedBytes` (FR-035). Checkpoints: on segment
  completion + a throttled periodic flush — **LOW tier 3 s, MID 2 s,
  HIGH 1–2 s** (architecture.md §14.1 tier table; FR-036) — in one
  batched transaction, never per buffer write. Live progress stays in
  memory (`StateFlow`). Recovery on start: read RUNNING/PAUSED rows,
  compare `.part` length with the committed offset, trust only
  `min(fileLength, committedOffset)`; validators re-checked by
  re-probe (FR-037). **No sidecar file**: Room is the single source of
  truth (FR-014, constitution VI); the crash-safe "manifest" of
  automation-design.md Sprint 1 *is* the Room row + segment row in this
  phase (segment map + validators + hash state), fsynced via the
  force-before-commit ordering, not a second file.
- **Rationale**: architecture.md §2.4 (G-03) — the reverse order
  (commit-then-fsync) reports bytes on disk that never reached disk
  after a power loss, i.e. silent corruption. `FileChannel.force(false)`
  flushes file content (metadata flush `true` is unnecessary for the
  `.part` — size is re-derived from the file on recovery).
- **Alternatives considered**: fsync per buffer — rejected (flash wear
  + throughput, FR-036 forbids it); a JSON manifest file beside Room —
  rejected (two sources of truth, FR-014 forbids it).

## Decision 14 — Room schema v1, no migration yet

- **Decision**: Phase 1 ships the **first** real Room schema
  (`version = 1`, `exportSchema = true`, schema JSON committed).
  No `Migration` is needed — Phase 0 shipped no tables. The schema is
  written *forward-compatible*: all Phase 1 states (including dormant
  WAITING_NETWORK / WAITING_LIMIT / REFRESHING_LINK), `transferKind`,
  `publishState`, `expectedHash`/`actualHash`, `retryCount`/
  `nextRetryAt` are present now so Phase 2 needs no migration for them
  (FR-011–FR-013). Indices on `downloads(status)` and
  `segments(downloadId)`.
- **Rationale**: architecture.md §3; FR-012's dormant-states rule only
  works if the states exist in the schema from day one.
- **Toolchain check (verified 2026-11-26)**: the catalog pins KSP
  2.3.12 + Kotlin 2.4.21 + AGP 9.5.3. Kotlin's own KSP docs state
  **KSP 2.3.12 supports KGP 2.3.20–2.4.x and AGP 8.13.0+**, so the
  combination is supported — no version change. Caveat, recorded
  honestly: Phase 0 never ran KSP annotation processing (no Room/Hilt
  entities existed), so the first Room build is the first real proof;
  the Implement team must compile `:core-data` early and treat a KSP
  failure as a Phase 1 blocker, not a surprise at the end.

## Decision 15 — Execution: minimal dataSync foreground service only

- **Decision**: Phase 1 hosts the engine in a **minimal foreground
  service, `foregroundServiceType = "dataSync"`, started from the
  debug activity** (FR-021), with the `FOREGROUND_SERVICE_DATA_SYNC`
  permission declared and a low-priority progress notification (the
  platform-required one). No UIDT job, no WorkManager, no scheduler in
  this phase — the execution ladder is Phase 2.8's work (architecture
  §4). Noted for the proof runs: Android 15 caps dataSync FGS at
  **6 h / 24 h**; Phase 1 proof downloads are minutes long, so the cap
  is not hit, but the service must still handle `onTimeout` by
  checkpointing state and stopping cleanly.
- **Rationale**: FR-021's explicit wording ("so 'app killed/
  backgrounded mid-download' is tested for real"); the service is the
  smallest host that makes SC-002 (kill mid-download) a real test.
- **Alternatives considered**: UIDT job now — rejected, it belongs to
  the 2.0 spike / 2.8 ladder and would drag platform-behaviour
  questions into the vertical slice; running the engine in the bare
  activity process — rejected, the kill test would be meaningless.

## Decision 16 — Health + runtime skeleton: observe only

- **Decision**: `:core-runtime` ships the skeleton from architecture.md
  §13.1: `ModuleRegistry` (`ModuleDescriptor`: id, `dependsOn`,
  `health()`, `start()/stop()/restart()`, `safeModeEligible`,
  `recoveryPolicy`), `HealthBus` (a `StateFlow<Map<String,
  HealthReport>>`, states OK / DEGRADED / FAILED + reason),
  `DeviceProfile` (tier LOW/MID/HIGH from `isLowRamDevice()`,
  `memoryClass`, total RAM, CPU cores; live signals out of scope except
  the tier), `HealLog` (Room `heal_log` ring buffer — see data-model),
  `FaultInjector` hooks **in the `debug` source set only** so release
  builds cannot contain them. The engine registers its descriptor and
  reports health; a `.part`/DB-open failure inside the engine is
  reported FAILED/DEGRADED and never crashes the app (FR-039/FR-040).
  **No** Supervisor restarts, no Doctor reconciliation, no Safe Mode in
  this phase (FR-041) — the Doctor's *inputs* (orphan `IS_PENDING`
  scan, `.part` reconcile) are recorded in the data model, the repair
  itself is Phase 2.12.
- **Rationale**: constitution VIII + plan 1.6; "observe first, repair
  later" is the only way Phase 2's Supervisor has something to observe.
- **Alternatives considered**: building the Supervisor now — rejected,
  FR-041 forbids it.

## Decision 17 — Debug UI: stock Material 3, no new library

- **Decision**: the only UI in this phase is the debug download trigger
  (URL field + Start / Pause / Resume / Cancel + live status/progress)
  and the debug Health screen (FR-042), hosted in `MainActivity` behind
  the project's existing `NeoDMTheme` (warm cream / ink / `#F2501B`
  tokens from `design-tokens.md`) with **official Compose Navigation
  2.10.2** (already in the catalog) for the two debug destinations.
  No new UI library is added: the compose-ui-libraries skill was
  checked (Composive, Composables UI, catalog) and none of its
  components is needed for two debug screens — Composive is for
  responsive/adaptive production layouts, Composables UI for polished
  standard components; inventing a dependency for a debug screen would
  violate the skill's own "keep it light" rule. The 8-segment progress
  bar from the design tokens is used for the progress readout (it is a
  project token, not a library component). UI/UX Pro Max governs the
  polish of these screens; Hallmark is the pre-delivery gate (sloplint
  + Floor checklist) at the end of the phase.
- **Rationale**: FR-042/FR-043 (no user-facing screens); library-first
  means *use the library when it fits*, not *add a library per screen*.

## Decision 18 — No new dependencies in Phase 1

- **Decision**: everything Phase 1 needs is already in
  `gradle/libs.versions.toml`: OkHttp 5.4.0, Room 2.8.5, Hilt 2.60.1,
  coroutines 1.11.0, navigation-compose 2.10.2, JUnit 4.13.2,
  ArchUnit 1.5.1. **Zero new dependencies ⇒ zero new license checks**
  (constitution II) and zero catalog changes. If the Implement team
  finds it needs one, it must pass the permissive-license check first
  and the plan must be amended — it may not silently add it.
- **Rationale**: the Phase 0 scaffold already wired all ten modules;
  the engine slice is deliberately built from the pinned stack.

## Decision 19 — Harness scenario → requirement map (verification instrument)

All 21 harness scenarios are usable in Phase 1 except where noted.
The mapping is the test matrix for `quickstart.md`.

| Harness scenario | Proves (spec) | Notes |
|---|---|---|
| `range-ok` | FR-001–004, FR-016–019, SC-001 baseline | Clean baseline; hash from `DeterministicBytes` |
| `no-range` | FR-003 (200 = stream mode), FR-028 | Single-stream, no resume by range |
| `slow` (256 KiB/s) | FR-033 negative (slow ≠ stall) | Must complete; watchdog must NOT trip |
| `dropped-connection` | FR-033, FR-037, SC-002 | Pause, resume from offset, no byte twice (`/__harness/log`) |
| `reset-connection` | FR-033 (RST variant) | Pause, not failure |
| `mid-download-change` | FR-025/FR-030, SC-004 | ETag flip → restart, never splice |
| `weak-etag` | FR-004, FR-028 | Weak ETag never validates resume |
| `gzip-range` | FR-022 | `Accept-Encoding: identity` on ranged requests |
| `chunked` | FR-002 (unknown length), FR-018 skip | Stream mode, bytes progress, no % |
| `head-405` | FR-001 | Probe survives HEAD 405 |
| `range-200` | FR-003, FR-026 | 200 to Range → restart from zero |
| `out-of-range-416` | FR-027 | 416 → re-probe / restart, no loop |
| `truncated-body` | FR-019 size check, SC-006 | Short read never completes |
| `rate-limited-429` | FR-031/FR-032, SC-006 | `Retry-After` honoured (cap 300 s) |
| `unavailable-503` | FR-031/FR-032 | Same, on 503 |
| `connection-limit` (403) | — | **Not a Phase 1 target**: single connection never trips a 2-connection limit; the 403 it returns is a never-retry class, which the taxonomy test can still assert. Full use is Phase 2.6 |
| `signed-url-expiry` (410) | Decision 7 (410 never-retry) | No `LinkRefresher` in Phase 1 → FAILED `LINK_EXPIRED`, no retry |
| `redirect-chain` (3 hops) | FR-007, SC-005 | Cross-scheme/port hop; no credential forwarding |
| `disk-full` (507) | Decision 7 (507 never-retry) | Simulated only; true disk-full is on-device |
| `wifi-mobile-switch` | FR-037 (manual) | Manual on-device procedure in SCENARIOS.md — restated: Wi-Fi drop surfaces as ERROR → RETRY_WAIT → RUNNING from the durable offset; asserts no-FAIL + resume-from-offset, **not** a PAUSED state (Phase 1 has no network callbacks) |
| `http2-only` | — | **Not a Phase 1 download target**: the download client is HTTP/1.1-only by design, so it fails the h2-only handshake by design. The *probe* client (default protocols) may use it. Full use is Phase 2.1 (N TCP connections proof) |

## Open items / risks for the Analyze gate

1. **Decision 7 additions (410, 507) + 408** — RESOLVED by Analyze
   repair round 1 (2026-11-26): all three are now normative in spec
   FR-031; the taxonomy tests assert the final lists.
2. **Redirect-loop harness scenario** (Decision 2) does not exist yet —
   add it or accept a unit-test-only proof for the >20-hop rule.
3. **First KSP/Room build** (Decision 14) is unproven in this project
   until `:core-data` compiles — schedule it first, not last.
4. **1 GiB benchmark on a real phone** needs a phone + LAN harness +
   ~2 GiB free (file + copy); if no phone is available at implement
   time, the benchmark is the one proof item that stays open — the
   proof report must mark it open, not claim it.
5. **`Last-Modified` 1-second resolution** (Decision 4) can miss a
   same-second file change; the final SHA-256 verify is the backstop —
   a same-second change that also collides in size would still be
   caught by the hash, but only when an `expectedHash` exists or the
   size differs. When *no* expected hash exists and size is unchanged,
   a same-second content swap is undetectable under the FR-019
   fallback (bytes copied == size) — record as a known limitation,
   not a bug.
