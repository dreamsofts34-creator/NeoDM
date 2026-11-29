# Feature Specification: Phase 1 — Core Engine Vertical Slice

**Feature Branch**: `003-phase-1-engine-vertical-slice`

**Created**: 2026-11-26

**Status**: Draft

**Input**: User description: "Phase 1 — Core engine vertical slice (docs/plan.md Phase 1): 1.1 Probe (GET Range bytes=0-0 first, HEAD only fallback; size, Accept-Ranges, strong ETag/Last-Modified validators, Content-Disposition filename RFC 5987 decode, filename sanitization, redirect/Authorization rules, text/html trap, >=4 GiB Long), 1.2 Data model + state machine, 1.3 Single-stream download to .part then publish via MediaStore, 1.4 Pause/resume (single-stream), 1.5 Vertical-slice proof gate, 1.6 Health + runtime skeleton (:core-runtime). Include the NIA Sprint 1 reliability behaviors that belong to this slice (docs/automation-design.md): 1-byte ranged probe with ETag/Last-Modified safe resume (refuse resume on validator mismatch), error taxonomy with Retry-After honoured and never-retry classes, disk-space preflight + crash-safe manifest. Reference docs/plan.md, docs/architecture.md, docs/automation-design.md. No UI screens in this phase beyond what the proof gate needs."

**Sources**: `docs/plan.md` Phase 1 (§1.1–§1.6), `docs/architecture.md` §1.1–§1.3, §2, §3, §4, §5, §13.1–§13.2 (skeleton only), `docs/automation-design.md` NIA Sprint 1, `.specify/memory/constitution.md` (principles I, II, III, V, VI, VII, VIII, X). Depends on Phase 0: project scaffolding (spec 001) and the fault-injection harness (spec 002) — the harness scenarios are the verification instrument for this phase.

## Clarifications

### Session 2026-11-26

- Q: The plan says the publish step is a copy (~2× disk space) but also mentions a possible direct-MediaStore-FD benchmark. Which is the Phase 1 behavior? → A: Private-then-copy is the Phase 1 behavior; the 1 GiB copy-time benchmark (and, if feasible, a direct-MediaStore-FD random-write speed comparison) is recorded as data in the proof report (1.5) and may change a later phase's decision — it does not change Phase 1 behavior.
- Q: How much of the NIA toggle / adaptive intelligence is in this slice? → A: None of the adaptive intelligence (no work-stealing, no BBR model, no per-host learning, no NIA toggle UI). Only the NIA Sprint 1 **reliability** behaviors listed in FR-029–FR-036: 1-byte probe, safe resume on validator match, error taxonomy with Retry-After, disk preflight + crash-safe manifest. The engine in this phase uses safe fixed defaults (single stream, default 8-connection cap does not apply — one connection only).
- Q: What UI, if any, ships in this phase? → A: No user-facing screens. Only a test/debug trigger (test activity or debug screen) to start a download and a debug Health screen (1.6) that shows the engine's reported health. No download list, no add-download dialog, no notifications UI beyond the minimal foreground-service notification the platform requires for the service to run.
- Q: What are the concrete retry numbers behind "capped", "exponential backoff with jitter" and "demoted" (FR-031–FR-032)? → A: `Retry-After` is honoured on 429 **and** 503, capped at **300 s** (a larger value waits 300 s); other retryable failures use exponential backoff starting at **2 s**, doubling each attempt, capped at **60 s**, with **±25% jitter**; at most **5 retry attempts per failure episode**, then the download goes FAILED with the recorded reason (no infinite loop). "Demote mirror" (automation-design.md Sprint 1) does not apply in Phase 1 — there is a single connection and no mirrors; demotion is a Phase 2 multi-mirror behavior.
- Q: What is the file-name length cap in FR-006? → A: **255 UTF-8 bytes** (the filesystem file-name limit); longer names are truncated preserving the extension.
- Q: How many redirects may the probe follow before failing (FR-007 edge case)? → A: At most **20 redirects** (the OkHttp default); a loop or a 21st redirect fails with a clear "too many redirects" reason.
- Q: Which hash algorithm does verify use, and in what format is an expected hash supplied (FR-019, FR-038)? → A: **SHA-256** (per architecture.md §2.7 / plan 2.7); an expected hash is a **64-character lowercase hex SHA-256** (user-supplied or `.sha256` sidecar). MD5/SHA-1 are not accepted in this phase.
- Q: Are WAITING_NETWORK / WAITING_LIMIT / REFRESHING_LINK reachable in Phase 1 (FR-012–FR-013)? → A: No — they exist in the Room schema and transition table so later phases need no migration, but the engine **never enters them in Phase 1**: a dropped connection is a retryable error (ERROR → RETRY_WAIT → RUNNING); network callbacks are Phase 2.11, the data cap/scheduler is Phase 3.5, and no `LinkRefresher` implementor exists (FR-046). Tests must not require entering them.

### Session 2026-11-26 (Analyze repair round 1 — resolutions, no scope change)

- Q: Which status codes are never-retry, and what about 408 / 410 / 507 (FR-031)? → A: Retryable is timeouts, resets, **408**, 429, 5xx **except 507**; never-retry is 400/401/403/404/405/413/415/422/451 **plus 410 Gone and 507 Insufficient Storage** (410: permanently unavailable per RFC 9110, refresh has no Phase 1 implementor → FAILED `LINK_EXPIRED`; 507: the harness `disk-full` scenario's server-side simulated full disk — retrying wastes the episode). FR-031 now lists all three explicitly.
- Q: What is the pass/fail criterion for verify+publish when no expected hash was supplied (FR-019)? → A: With an expected hash, the streaming SHA-256 MUST match it. **Without one, the criterion is: bytes copied == declared size** (when the size is known — the size check of FR-019); when the size is unknown (chunked/stream mode) the copy completing without error IS the pass criterion, and `actualHash` is still recorded. A mismatch (or a short copy) fails the download and deletes the pending entry, exactly as with a hash mismatch.
- Q: What happens when Wi-Fi drops mid-download (no network callbacks in Phase 1)? → A: There is **no pause-on-Wi-Fi-drop behavior in Phase 1** — no FR mandates it and no network callbacks exist (Phase 2.11). A Wi-Fi drop surfaces as a dropped connection: ERROR → RETRY_WAIT → RUNNING, resuming from the durable offset (FR-031–FR-033, FR-037). The manual check asserts the download does **not** FAIL and resumes from its offset; it does NOT assert a PAUSED state.
- Q: Who owns file-name collision resolution (FR-006)? → A: **The Publisher, at publish time only** (FR-019/FR-020). The sanitizer is pure Kotlin with no storage access and owns only sanitization; it provides no collision helper. Collision is resolved by the Publisher choosing `name (1).ext` against the actual `Download/` contents and writing the final name back to the record.
- Q: Is FAILED → QUEUED a legal transition (manual retry)? → A: **No.** FAILED is terminal for that row. A manual retry after FAILED is a **fresh `enqueue` creating a new row** (contracts/download-engine.md §3), never a same-row re-enqueue. `resume` on a FAILED row is a no-op (T039).
- Q: Does "disk-full" mean one behavior or two (FR-018 vs harness 507)? → A: Two distinct behaviors sharing a label: **local disk-full** (ENOSPC on the device — preflight refuses before writing, mid-download fills pause with `OUT_OF_SPACE`, FR-018) vs **server 507 Insufficient Storage** (the harness `disk-full` scenario's simulated server-side full disk — never-retry FAILED, FR-031/T045/T050). The spec now states the distinction in both FRs.

## User Scenarios & Testing *(mandatory)*

The "user" of this feature is the developer (and the later teams) who must prove one file can travel the whole path — add → download → complete → public Download folder — on a real phone, with pause/resume and crash recovery that do not corrupt the file. There are no end-user screens yet; the value is a proven vertical slice that later phases build on, instead of a pile of unproven parts. Phase 2 does not open until the proof gate (1.5) passes.

### User Story 1 - Probe a URL and learn the truth about it (Priority: P1)

A developer gives the engine a URL. The probe discovers the file's real size, whether the server supports ranged requests, the validators that make resume safe, and a safe file name — without trusting HEAD alone and without ever letting a server-supplied name escape into a dangerous path.

**Why this priority**: Every later decision (resume, segments, publish) depends on the probe being right. A wrong probe (trusting HEAD, accepting a weak ETag as a resume validator, trusting a `../` file name) corrupts everything downstream.

**Independent Test**: Run the probe against harness scenarios (range-supporting, no-range, HEAD=405, weak-ETag, chunked/unknown-length, redirect chain incl. cross-host, `text/html` trap, path-traversal `Content-Disposition`) and check each probe result against the documented expected result.

**Acceptance Scenarios**:

1. **Given** a server that supports ranges, **When** the probe runs, **Then** it reports the total size from `Content-Range` and range support as true, having issued `GET` with `Range: bytes=0-0` (not HEAD first).
2. **Given** a server that answers HEAD with 405, **When** the probe runs, **Then** it still succeeds via the `GET Range: bytes=0-0` path and does not fail on the HEAD rejection.
3. **Given** a server that sends only a weak (`W/`) ETag, **When** the probe runs, **Then** the probe records that no strong validator exists and resume is unsafe (restart-only), never treating the weak ETag as an `If-Range` validator.
4. **Given** a response whose `Content-Disposition` contains `../` or an absolute path, **When** the probe derives a file name, **Then** the resulting name contains no path separators, no parent traversal, and no control characters, and it is length-capped.
5. **Given** a URL that redirects to a different host, **When** the probe follows it, **Then** no Authorization header or Cookie from the first host is sent to the new host.
6. **Given** a response with `Content-Type: text/html` where a file was expected, **When** the probe runs, **Then** the probe flags it as a trap (login/error page) instead of reporting a downloadable file.
7. **Given** a file of 4 GiB or larger, **When** the probe reports its size, **Then** the size is exact (64-bit, no 32-bit truncation).

### User Story 2 - One file downloads end to end and appears in Downloads (Priority: P1)

A developer triggers a download of a file (100 MB or larger on a real phone). It downloads through a single connection into a private `.part` file, verifies, and is published into the public `Download/` folder where other apps (Files, gallery) can see it.

**Why this priority**: This is the vertical slice itself — the plan's Phase 1 goal. If this path does not work on a real phone, nothing else in the project has a foundation.

**Independent Test**: On a real phone, download a 100 MB+ file from the harness (or a known-good server), kill the app mid-download, reopen it, let it finish, and check the published file in `Download/` with a matching hash.

**Acceptance Scenarios**:

1. **Given** a probed download with enough free space, **When** it runs, **Then** bytes are written to an app-private `.part` file and the download completes with the file's hash matching the source.
2. **Given** a download that completes, **When** publishing runs, **Then** the file appears in the public `Download/` folder visible to other apps, the `.part` file is kept until publishing is verified, and the final stored name is written back to the record.
3. **Given** a download whose free-space preflight fails (file size + publish copy does not fit), **When** it is started, **Then** it does not start writing and reports a clear out-of-space reason instead of failing mid-download.
4. **Given** the app is killed mid-download and reopened, **When** the download state is read back, **Then** the state comes from the stored record (not memory) and the download can continue from its durable offset.

### User Story 3 - Pause and resume without re-downloading or corrupting (Priority: P1)

A developer pauses a download, then resumes it. Resume continues from the saved offset when the server and file are unchanged, and restarts cleanly (never splicing two different versions) when the file changed.

**Why this priority**: Resume is the core promise of the whole app (constitution VI). A resume that splices a changed file produces a silently corrupt file — worse than a failed download.

**Independent Test**: Against the harness: pause → resume on an unchanged file (hash matches, no byte range fetched twice); pause → resume after the harness changes the file mid-download (ETag changes) — the download restarts from zero and the final hash matches the new file; request an out-of-range offset and observe a clean 416 handling.

**Acceptance Scenarios**:

1. **Given** a paused download with a matching strong ETag (or Last-Modified), **When** it resumes, **Then** it sends `Range` + `If-Range`, the server answers 206, the `Content-Range` start offset is checked against the saved offset, and downloading continues from there.
2. **Given** a resumed download where the server answers 200 to the ranged request, **When** the response arrives, **Then** the partial file is discarded and the download restarts from zero (the server ignored Range or the file changed).
3. **Given** a resumed download where the stored validator no longer matches the server's, **When** resume is attempted, **Then** the engine refuses to splice and restarts instead, and the user-facing reason says the file changed.
4. **Given** a resume request for an offset the server rejects, **When** the server answers 416, **Then** the engine handles it with a clear reason (re-probe / restart) instead of looping or crashing.

### User Story 4 - Failures are classified, retried only when retrying is sane (Priority: P2)

A developer runs downloads against failing servers. Timeouts, 5xx and 429 responses are retried with backoff that honours the server's `Retry-After`; 404 and the other never-retry classes fail at once with a clear reason; a stalled connection is dropped and its work re-queued from its offset.

**Why this priority**: Blind retry wastes battery, bandwidth and the user's time, and can get the app rate-limited or banned. Correct classification is the NIA Sprint 1 reliability behavior that this slice must already prove.

**Independent Test**: Against the harness: 429+`Retry-After`, 503, connection drop, truncated body, and 404 scenarios — observe the retry/wait/fail decision and the recorded reason for each.

**Acceptance Scenarios**:

1. **Given** a 429 response carrying `Retry-After`, **When** the engine retries, **Then** it waits at least the requested interval (capped at **300 s**) before retrying, with jitter.
2. **Given** a 404 response, **When** the engine handles it, **Then** it fails immediately with no retry and a clear "not found" reason.
3. **Given** a download that receives no bytes for more than 20 seconds while the connection is open, **When** the stall is detected, **Then** the connection is dropped and the unfinished work is re-queued from its offset.
4. **Given** a 400/401/403/404/405/410/413/415/422/451/507 response, **When** the engine handles it, **Then** it does not retry and surfaces the reason (never silently retries a client error or a permanently-gone / server-full response).

### User Story 5 - The engine reports its health and survives its own faults (Priority: P2)

A developer (or the debug Health screen) can see whether the engine is healthy, degraded, or failed. A fault injected inside the engine (e.g. a `.part`/database open failure) is reported on the health channel and does not crash the app. This phase only observes — repair comes in Phase 2.

**Why this priority**: Self-heal starts with observation (constitution VIII, plan 1.6). Without a health skeleton now, Phase 2's supervisor has nothing to observe.

**Independent Test**: Force an exception inside the engine (e.g. make the `.part` file unopenable), observe FAILED/DEGRADED on the health channel, and confirm the app does not crash; check the engine's module descriptor is registered.

**Acceptance Scenarios**:

1. **Given** the engine is running normally, **When** its health is read, **Then** it reports OK.
2. **Given** an injected fault inside the engine, **When** it occurs, **Then** the health channel reports FAILED or DEGRADED with a reason, and the app stays alive.
3. **Given** the app starts, **When** the runtime skeleton initializes, **Then** the engine's module descriptor is registered and its tier detection reports a device tier (LOW/MID/HIGH).

### User Story 6 - The proof gate: evidence, not claims (Priority: P1)

A reviewer reads one proof report and can see, from test results, harness logs, on-device runs and hash matches, that the whole slice works. Phase 2 does not open until this gate passes review.

**Why this priority**: The plan makes 1.5 an explicit gate (constitution X: a feature is delivered when its proof exists). Without it, Phase 2 would build on an unverified foundation.

**Independent Test**: The proof report exists, cites the test/harness/on-device evidence listed in SC-001–SC-008, and passes parent review.

**Acceptance Scenarios**:

1. **Given** all Phase 1 work is complete, **When** the proof report is written, **Then** it contains test results, on-device run details, and file-hash matches for the vertical slice, plus the 1 GiB publish benchmark numbers.
2. **Given** the proof report, **When** it is reviewed, **Then** it passes review before any Phase 2 work starts.

### Edge Cases

- Unknown/chunked length: probe reports size as unknown; download proceeds in stream mode with no total-size promise, and progress shows bytes received, never a fabricated percentage.
- Server returns 200 to a ranged probe: treated as no-range (stream mode), not as an error and not as range support.
- `Content-Disposition` missing entirely: file name falls back to the URL's last path segment, sanitized the same way; if that is empty, a safe default name is used.
- Redirect chain that loops or exceeds **20** hops: probe fails with a clear "too many redirects" reason.
- Self-signed / TLS-error URL: never silently accepted; the download does not proceed without the user being asked (in this phase: fails with a clear TLS reason, since there is no user-facing prompt UI yet).
- Disk fills mid-download: the download pauses with a clear out-of-space reason; no partial publish happens.
- `.part` file missing or shorter than the stored durable offset at recovery: only the verified durable portion is trusted; the rest is re-downloaded.
- Power loss / reboot between a byte write and its checkpoint: at most one checkpoint interval of work is re-downloaded, and the final hash still matches.
- Publish interrupted (crash during PUBLISHING): on restart, the leftover pending public entry is found and either resumed/completed or cleaned up — never left as a visible half-file, never published twice.
- Orphan pending public entries from an earlier crash are cleaned up on startup.
- File name collision in `Download/`: a new name is chosen (`name (1).ext` pattern) and the final name is written back to the record.
- A download whose expected hash (when supplied) does not match after verify+publish: the public entry is deleted and the download fails with a clear reason.

## Requirements *(mandatory)*

### Functional Requirements

#### 1.1 Probe

- **FR-001**: Probe MUST issue `GET` with `Range: bytes=0-0` and `Accept-Encoding: identity` first, and MUST use HEAD only as a fallback; it MUST NOT trust HEAD alone for size or range support.
- **FR-002**: Probe MUST derive total size from `Content-Range: bytes 0-0/TOTAL` when present, and MUST report size as unknown for chunked/unknown-length responses.
- **FR-003**: Probe MUST report range support as proven only when the ranged GET returns 206 with a valid `Content-Range`; a 200 response to a ranged request MUST be treated as no-range (stream mode), not as an error.
- **FR-004**: Probe MUST record validators: strong ETag (no `W/` prefix) usable for `If-Range`, and Last-Modified as fallback; a weak (`W/`) ETag MUST be recorded as not usable for resume validation.
- **FR-005**: Probe MUST decode `Content-Disposition` `filename*=` per RFC 5987 (charset + percent-decoding) and fall back to plain `filename=`; when no file name is present it MUST fall back to the URL's last path segment, sanitized.
- **FR-006**: File-name sanitization MUST remove `../`, absolute paths, path separators, control characters, and reserved names; MUST cap the name length at **255 UTF-8 bytes** (truncating the base name while preserving the extension). Collision resolution is **not** the sanitizer's job: the **Publisher owns collisions at publish time**, choosing a `name (1).ext` pattern against the actual `Download/` contents and writing the final name back to the record (FR-019/FR-020). A server-supplied name MUST never be used directly as a path.
- **FR-007**: On a cross-host redirect, probe MUST NOT forward Authorization headers or Cookies from the original host to the new host; redirect loops / more than **20** hops MUST fail with a clear "too many redirects" reason.
- **FR-008**: Probe MUST flag a `text/html` response (when a file was expected) as a trap (login/error page), not a downloadable file.
- **FR-009**: Probe MUST represent sizes of 4 GiB and above exactly using 64-bit values (no 32-bit truncation) end to end.
- **FR-010**: Probe MUST NOT silently accept self-signed or otherwise invalid TLS; such a URL MUST fail with a clear TLS reason (no user-prompt UI exists in this phase).

#### 1.2 Data model + state machine

- **FR-011**: The data model MUST store downloads and segments with: URL, referrer, sanitized file name, MIME type, total bytes (nullable for unknown length), strong-ETag flag + validator values, `transferKind` (RANGE / STREAM / PLAYLIST / TORRENT), status, `.part` path, published URI, publish state (NONE / PENDING_ENTRY / DONE), expected/actual hash, error reason, retry count, next-retry time, and created/updated timestamps.
- **FR-012**: The state machine MUST support these states: QUEUED, PROBING, RUNNING, PAUSED, WAITING_NETWORK, WAITING_LIMIT, REFRESHING_LINK, ERROR, RETRY_WAIT, VERIFYING, PUBLISHING, COMPLETED, FAILED, CANCELLED — including the PUBLISHING and WAITING_* states that a publish step and scheduler/limit waits require. The WAITING_* states are defined in the schema and transition table in this phase but are **dormant (never entered)** — see the Clarifications session 2026-11-26.
- **FR-013**: The state machine MUST allow only the defined transitions (QUEUED → PROBING → RUNNING ⇄ PAUSED; RUNNING → WAITING_NETWORK / WAITING_LIMIT / REFRESHING_LINK → RUNNING; ERROR → RETRY_WAIT → RUNNING; RUNNING → VERIFYING → PUBLISHING → COMPLETED; any state → FAILED / CANCELLED) and MUST reject invalid transitions. The WAITING_* transitions exist for later phases; in this phase a dropped connection follows the ERROR → RETRY_WAIT → RUNNING path instead. **FAILED and COMPLETED are terminal for that row**: there is no FAILED → QUEUED transition — a manual retry after FAILED is a fresh `enqueue` that creates a new row, and `resume` on a FAILED row is a no-op. There is no PROBING → PAUSED transition either: pausing a download that is not RUNNING is a no-op (the probe finishes first, then RUNNING → PAUSED applies).
- **FR-014**: The stored record (Room) MUST be the single source of truth for download state; there MUST be no sidecar file holding a second copy of segment/download state.
- **FR-015**: The engine MUST expose the defined public surface: enqueue, pause, resume, cancel, and observing one download and all downloads as event streams — and MUST NOT expose UI classes, and MUST NOT call the browser or extractor directly (expired-link refresh is an injected callback/interface, not a direct call).

#### 1.3 Single-stream download → `.part` → publish

- **FR-016**: Downloads in this phase MUST use a single connection (one stream); multi-connection/parallel workers are Phase 2 and MUST NOT be built here.
- **FR-017**: Bytes MUST be written to an app-private `.part` file with random-access writes at the correct offset; the download client MUST use HTTP/1.1 (one connection per worker, no HTTP/2 multiplexing collapsing connections).
- **FR-018**: Before writing, the engine MUST run a free-space preflight covering file size plus the publish copy (~2× the file) and MUST reserve space for the `.part` file (allocation, not merely sparse `setLength`); if space is insufficient the download MUST NOT start and MUST report a clear out-of-space reason. For unknown-length downloads the size-based preflight is skipped (the size cannot be computed); a disk-full mid-download then pauses with a clear out-of-space reason instead of failing. **"Disk-full" here means local device ENOSPC only** — it is distinct from a server 507 Insufficient Storage response, which is a never-retry FAILED per FR-031 (the harness `disk-full` scenario simulates the server side).
- **FR-019**: On completion the engine MUST check the downloaded size, then verify + publish in a single pass: read the `.part` file while computing its **SHA-256** hash and simultaneously writing to a MediaStore entry created with pending state; on hash match the entry is finalized (COMPLETED), on mismatch the entry is deleted and the download FAILS with a clear reason. **Pass criterion: when an expected hash was supplied, the computed SHA-256 MUST equal it; when none was supplied, the bytes copied MUST equal the declared size (when the size is known), and when the size is unknown the copy completing without error is the pass criterion** — in all cases `actualHash` is recorded. Collision at publish time is resolved by the Publisher with a `name (1).ext` pattern, and the final name is written back to the record.
- **FR-020**: The `.part` file MUST be kept until publishing is verified; a crash during PUBLISHING MUST be recoverable on restart (resume/complete the publish or clean up the leftover pending entry — never a visible half-file, never a double publish).
- **FR-021**: A minimal foreground service (dataSync, started from an activity) MUST host the download in this phase, so "app killed/backgrounded mid-download" is tested for real rather than assumed.
- **FR-022**: Every ranged request MUST send `Accept-Encoding: identity`, so compressed and uncompressed byte offsets can never mismatch.
- **FR-023**: A 1 GiB file's `.part` → publish copy time MUST be measured and recorded in the proof report, with a direct-MediaStore-FD random-write speed comparison if feasible; the recorded numbers are data for a later decision, not a behavior change in this phase. The benchmark file is served by the harness as a **1 GiB deterministic stream** (the harness's repeatable byte pattern extended to 1 GiB, with its hash precomputed from the pattern) — no 1 GiB fixture is stored on the phone or the harness host.

#### 1.4 Pause / resume (single-stream)

- **FR-024**: Pause MUST save the durable offset (bytes fsynced before the stored record claims them); resume MUST send `Range` + `If-Range` using the strong ETag when available, otherwise Last-Modified.
- **FR-025**: On resume, if the stored validator no longer matches the server's, the engine MUST refuse to splice and MUST restart from zero with a clear "file changed" reason.
- **FR-026**: On resume, a 206 response MUST have its `Content-Range` start offset checked against the saved offset before writing continues; a 200 response to a ranged resume MUST discard the partial file and restart from zero.
- **FR-027**: A 416 response on resume MUST be handled with a clear reason (re-probe / restart), not a retry loop and not a crash.
- **FR-028**: If neither a strong ETag nor Last-Modified exists, resume MUST be reported as unsafe and the user MUST be offered restart (in this phase: restart is the behavior, with the reason recorded).

#### NIA Sprint 1 reliability (belongs to this slice)

- **FR-029**: The 1-byte ranged probe (`GET Range: bytes=0-0` → 206) MUST be the proof of range support; HEAD or `Accept-Ranges` alone MUST NOT be treated as proof.
- **FR-030**: Safe resume MUST re-probe and compare ETag/Last-Modified; on mismatch the download MUST restart, never splice two versions of a file.
- **FR-031**: Error taxonomy MUST classify: retryable — timeouts, resets, **408**, 429, 5xx **except 507** (with `Retry-After` honoured on 429 **and** 503, capped at **300 s**; there is a single connection and no mirrors in this phase, so mirror demotion is a Phase 2 multi-mirror behavior and does not apply here); never-retry — 400/401/403/404/405/410/413/415/422/451/507, which MUST surface their reason with no retry. **Local device disk-full (ENOSPC) is not a taxonomy class**: it pauses with `OUT_OF_SPACE` per FR-018, while server 507 is the never-retry FAILED above — the two must not be conflated.
- **FR-032**: Retry MUST use exponential backoff with jitter — initial delay **2 s**, doubling each attempt, capped at **60 s**, jitter **±25%**; a failed download MUST wait before retrying (not retry immediately in a tight loop). At most **5 retry attempts per failure episode** (a stall re-queue counts as one attempt); after the 5th failure the download goes FAILED with the recorded reason.
- **FR-033**: A stall (no bytes received for more than 20 seconds on an open connection) MUST drop the connection and re-queue the unfinished work from its offset.
- **FR-034**: A disk-space preflight MUST run before writing (FR-018); the crash-safe manifest (chunk map, validators, mirrors, hashes — in this phase: segment map + validators + hash state) MUST be fsynced on checkpoint.
- **FR-035**: Durability ordering MUST be: bytes written to `.part` → `FileChannel.force(false)` (fsync) → only then the stored record's `downloadedBytes` is committed. The reverse order MUST NOT occur.
- **FR-036**: State checkpoints MUST happen on segment completion plus a throttled periodic flush — at most every **3 s on LOW-tier, 2 s on MID-tier, 1–2 s on HIGH-tier** devices (architecture.md §14.1 tier table) or every few MB, in one batched transaction — NOT on every buffer write. Live progress is kept in memory; the stored record holds checkpointed progress.
- **FR-037**: Recovery on app start MUST read RUNNING/PAUSED records from storage, check the `.part` size and validators, and resume from the durable offset. Process-kill/force-stop/swipe-away MUST cost zero re-downloaded bytes; power-loss/reboot MUST cost at most one checkpoint interval of re-downloaded work, and the final hash MUST still match.
- **FR-038**: An optional whole-file hash (user-supplied or sidecar `.sha256`) MUST be verified with a streaming **SHA-256** hash (no extra read pass); the expected value is a **64-character lowercase hex SHA-256**; on mismatch the download MUST fail with a clear reason.

#### 1.6 Health + runtime skeleton (`:core-runtime`)

- **FR-039**: A `:core-runtime` module MUST exist with: `ModuleDescriptor` registry, `HealthBus` (OK / DEGRADED / FAILED), `DeviceProfile` tier detection (LOW/MID/HIGH), `HealLog`, and `FaultInjector` hooks (debug/test builds only).
- **FR-040**: The engine MUST register a `ModuleDescriptor` and report its health on the `HealthBus`; a `.part`/database-open failure inside the engine MUST be reported as FAILED/DEGRADED and MUST NOT crash the app.
- **FR-041**: This phase observes only — no repair/supervisor restarts, no Doctor reconciliation, no Safe Mode. Repair behavior is Phase 2 (plan 2.12) and MUST NOT be built here.
- **FR-042**: A debug Health screen MUST show the engine's reported health (the only UI in this phase besides the debug/test download trigger). The debug download trigger is a debug screen with a URL text field plus Start / Pause / Resume / Cancel controls and a live status/progress readout — the minimum needed to drive the SC-001/SC-002 on-device proof without user-facing screens.

#### Scope boundaries (what this phase does NOT build)

- **FR-043**: NO user-facing screens beyond the debug/test trigger and the debug Health screen: no download list, no add-download dialog, no categories, queues, scheduler, settings screens, or notifications UI (beyond the platform-required foreground-service notification).
- **FR-044**: NO multi-connection downloads, dynamic segmentation / work-stealing, per-host learned limits, speed limiter, FTP/proxy, or execution ladder — all Phase 2.
- **FR-045**: NO NIA adaptive intelligence (no BBR model as pacing, no per-host predictive profiles, no content-aware priority, no NIA toggle, no thermal/battery shaping) — only the Sprint 1 reliability behaviors FR-029–FR-038.
- **FR-046**: NO browser, extractor, torrent, MCP/remote, or automation command layer in this phase; the engine MUST NOT depend on any of them. The expired-link refresh contract exists only as an injected interface with no implementor wired in this phase.

### Key Entities

- **Download**: one file to fetch — URL, referrer, sanitized file name, MIME type, total bytes (nullable), validators (strong ETag / Last-Modified), transfer kind (RANGE/STREAM), status, `.part` path, published URI, publish state, expected/actual hash, error reason, retry count, next-retry time, timestamps.
- **Segment**: one byte range of a download (in this phase: a single segment covering the whole file) — start byte, end byte, downloaded bytes (committed only after fsync), state.
- **ProbeResult**: what the probe learned — size (or unknown), range support (proven or not), validators, file name, MIME type, trap flag, redirect trail.
- **ModuleDescriptor / HealthReport**: a module's identity, its health (OK/DEGRADED/FAILED + reason), and its start/stop/restart contract — the runtime skeleton's view of the engine.
- **DeviceProfile**: the device tier (LOW/MID/HIGH) plus live signals (memory pressure, thermal, battery saver) as observed inputs; in this phase only tier detection is required.
- **HealLog entry**: a record of what failed, in which module, and what was observed — the visible log of health events (no repair actions in this phase).

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: One file (100 MB or larger) downloads end to end on a real phone — add → download → complete → visible in the public `Download/` folder — with the published file's hash matching the source.
- **SC-002**: The app is killed mid-download and reopened; the download state returns from storage and the download finishes with a matching hash and zero bytes re-downloaded after a process kill.
- **SC-003**: Pause → resume on an unchanged file resumes from the saved offset (no byte range fetched twice, verified against the harness request log) and the final hash matches.
- **SC-004**: Pause → resume after the file changes mid-download restarts from zero (never splices) and the final hash matches the new file.
- **SC-005**: All probe cases pass against the harness: range-supporting, no-range, HEAD=405, weak-ETag, chunked/unknown-length, redirect chain (incl. cross-host, credentials not forwarded), `text/html` trap, and path-traversal file name.
- **SC-006**: The error taxonomy behaves as specified on harness faults: 429 honours `Retry-After`, 404 fails at once with no retry, a >20 s stall drops and re-queues from offset, and a truncated body is detected (download does not complete with a short file).
- **SC-007**: The proof report (1.5) exists with test results, on-device run details, hash matches, and the 1 GiB publish benchmark, and it passes parent review — before any Phase 2 work starts.
- **SC-008**: An injected engine fault is reported as FAILED/DEGRADED on the health channel and the app does not crash; the engine's module descriptor is registered and a device tier is reported.
- **SC-009**: No Phase 1 verification depends on an unproven claim: every "done" statement in the proof report cites a test, a harness run, or an on-device check.

## Traceability (FR/SC → tasks)

Every functional requirement and success criterion is carried by at least one named task; nothing is covered "by inference" only. Scope exclusions (FR-044–FR-046) are asserted by the absence test in T059/T062, not by a feature task.

| FR / SC | Tasks |
|---|---|
| FR-001, FR-029 | T018, T022, T025 |
| FR-002 | T018, T022, T025 |
| FR-003 | T018, T022, T025, T040, T043 |
| FR-004 | T018, T022, T025, T039, T043 |
| FR-005 | T018, T020, T022 |
| FR-006 | T018, T021 (sanitization only), T031 (Publisher owns collisions) |
| FR-007 | T018, T022, T025 |
| FR-008 | T018, T022, T025 |
| FR-009 | T018, T022 |
| FR-010 | T018, T022, T025 |
| FR-011 | T005, T006, T009, T017 |
| FR-012, FR-013 | T013, T014 |
| FR-014 | T008, T009, T010, T017 |
| FR-015 | T027, T028, T059 |
| FR-016 | T032, T037 |
| FR-017 | T023, T029, T032, T037 |
| FR-018 | T030, T038, T044 (true disk-full manual check) |
| FR-019 | T031 (Publisher owns verify+publish + collision rename), T037 |
| FR-020 | T031, T033 |
| FR-021 | T035 |
| FR-022 | T022, T023, T032, T037 |
| FR-023 | T056, T057 |
| FR-024–FR-028 | T032, T039, T040, T042, T043 |
| FR-029 | T018, T022, T025 |
| FR-030 | T039, T042, T043 |
| FR-031, FR-032 | T045, T046, T048, T049, T050 |
| FR-033 | T047, T048, T050 |
| FR-034 | T030, T041 |
| FR-035 | T029, T033, T042 |
| FR-036 | T041, T042 |
| FR-037 | T033, T043, T044 |
| FR-038 | T027, T031 (Publisher owns whole-file SHA-256 verify; T041 references it, does not restate it) |
| FR-039–FR-042 | T015, T016, T051–T055 |
| FR-043 | T036, T054, T060 |
| FR-044, FR-045, FR-046 | T059 (architecture/boundary test asserts the absence: no multi-connection code, no NIA toggle/adaptive code, no browser/extractor/torrent/MCP dependency), T062 |
| SC-001 | T038 (V2) |
| SC-002 | T044 (V3) |
| SC-003 | T043, T044 (V4) |
| SC-004 | T043 (V5) |
| SC-005 | T025, T026 (V1) |
| SC-006 | T049, T050 (V6) |
| SC-007 | T056, T057 (V8) |
| SC-008 | T053, T054, T055 (V7) |
| SC-009 | T057, T058 (V9) |

## Assumptions

- The fault-injection harness from Phase 0.4 (spec 002) exists and is the verification instrument; its scenarios (range-ok, no-range, dropped/reset, file-change, weak-ETag, HEAD=405, 416, 429, 503, truncated body, redirect chain, disk-full simulation) are available to this phase's tests.
- The project scaffolding from Phase 0.3 (spec 001) exists: Gradle version catalog, module map (`:core-engine`, `:core-data`, `:core-network`, `:core-runtime`, `:app`), Hilt, Compose theme shell.
- `minSdk 29`, `targetSdk 36`; MediaStore `Download/` publishing without a storage permission works from API 29; the publish step is a copy (~2× temporary disk space) as the plan locks in.
- A real phone (or the sandbox local-build path) is available for the on-device checks in 1.3/1.5; the proof gate is a parent review, not an automated pass.
- The NIA toggle and all adaptive intelligence are out of scope here; the engine uses safe fixed defaults (single stream) and the Sprint 1 reliability behaviors only.
- No user-facing prompt exists yet for TLS decisions, so self-signed/invalid-TLS URLs fail with a clear reason in this phase; a user prompt is a later-phase UX decision.
- The 1 GiB publish benchmark may show the private-then-copy cost is high; that data informs a later phase and does not change Phase 1 behavior.
- Dependency versions (OkHttp, Room, Hilt, Coroutines) follow the Phase 0 scaffolding's version catalog; any new dependency passes the license check (permissive only, no GPL) per constitution II.
- Verification is local only (sandbox Gradle runs): no GitHub push and no CI in this phase, per the owner's local-first rule — all phases complete locally first.
- The numeric defaults fixed in the Clarifications session 2026-11-26 (Retry-After cap 300 s, backoff 2 s → 60 s ±25% jitter, 5 attempts per episode, 20 redirect hops, 255-byte file-name cap) are Phase 1 defaults chosen from project sources (OkHttp default, architecture.md §14.1, plan 2.7); a later phase may retune them with measured evidence, but Phase 1 tests assert exactly these values.
