# Feature Specification: Phase 2.5–2.13 Combined — Full Engine (Mister-level power)

**Feature Branch**: `008-phase-2-5-to-2-13-combined`

**Created**: 2026-11-27

**Status**: Draft

**Input**: User description: "Phase 2.5–2.13 combined spec — speed limiter, per-host learned limits, checksum verification + publish, execution ladder, FTP/FTPS, proxy support, network policy, self-heal core, low-end performance foundation"

**Sources**: `docs/plan.md` §2.5–§2.13 (Rev 3, final 2026-11-25) + §2.0 spike, `docs/architecture.md` §2.5, §2.6, §3, §4, §13, §14, `docs/features.md` (v1 rows), `docs/review.md` G-04, G-05, G-06, G-07, G-09, G-12, G-13, G-22, `.specify/memory/constitution.md`. Builds on Phase 1 (spec 003), Phase 2.1 (spec 004: planner, per-segment retry, HTTP/1.1-only client), Phase 2.2 (spec 005: re-splitting), Phase 2.3 (spec 006: Room single source of truth, durability order, recovery), and Phase 2.4 (spec 007: retry taxonomy + backoff, 403 evidence rule, `LinkRefresher`, queue-level re-try, host-wide `Retry-After`).

**Workflow (owner decision 2026-11-27 — full-phase build, then one test pass):** 2.1–2.3 are done/proven and are not rebuilt. 2.4's remaining code/audit work finishes under spec 007; its verification folds into the combined Phase 2 test pass. 2.5–2.13 are built together under this one combined spec + plan (no separate pipeline per micro-phase), implemented in per-user-story chunks with **compile checks only**. Testing happens once, after the full phase: one verification gate + one proof report for 2.4–2.13. Test names attribute failures to their micro-phase (e.g. `RetryHarnessTest` = 2.4, `SpeedLimiterHarnessTest` = 2.5). There is **no per-micro-phase proof.md, no per-micro-phase suite run, and no per-micro-phase gate** in this spec. The success criteria below are proven in that combined pass, not earlier.

## Scope boundary — what this combined spec is and is not

This spec completes the Phase 2 engine: the download is throttled fairly (2.5), the engine learns per-host connection limits from evidence only 2.4 produces (2.6), a finished download is verified and published in one pass with a clear failure when the bytes are wrong (2.7), the app runs on Android's real execution rules instead of promises the platform cannot keep (2.8, decided by the 2.0 spike), FTP/FTPS joins HTTP behind one transport interface (2.9), downloads can go through an authenticated proxy (2.10), the engine reacts to the network it actually has (2.11), the engine heals itself within bounds and says so (2.12), and everything above is tuned for a low-end phone instead of a flagship (2.13).

It does **not** build:

- **The 2.0 spike device measurements.** The spike (throwaway app/harness measuring UIDT screen-off behaviour, dataSync FGS timeout, WorkManager at 02:00 in Doze, exact-alarm → FGS start, post-reboot behaviour, OEM battery killers on Android 14/15/16) needs a real phone. Its **design and results table** are specified here (§2.8 + plan.md); the **measurements stay OPEN** until a phone runs them. 2.8's ladder is designed from the platform rules already verified in the docs (developer.android.com sources in review.md G-04/G-05); where a rule can only be settled by a device measurement, the ladder takes the conservative branch and the spec says so.
- **The multi-queue system, scheduler UI, downloads UI, Settings screens (Phase 3).** 2.5–2.13 add *settings hooks* (DataStore keys, row columns, engine APIs) and one diagnostics screen (2.12 "Self-heal activity"); the user-facing Settings/downloads UI that writes those hooks is Phase 3. No Phase 3 screen is built here.
- **The data cap / `WAITING_LIMIT`.** `WAITING_LIMIT` stays dormant. The data-cap feature (N MB per H hours, "Waiting: limit reached") has no owning phase in plan.md Rev 3; it is not built here and no task wires it. `WAITING_NETWORK` (2.11) is the only dormant state this spec wakes.
- **Torrent (Phase 9), the Phase 9 arbiter, MCP/remote (Phase 7), NIA adaptive policy (Phase 6.1), HLS/DASH (Phase 5).** Each is named only where this spec must not collide with it: 2.5 excludes torrent from the HTTP buckets (G-12); 2.6 writes the one host-history table 6.1 reuses (G-22); 2.9/2.10 store credential *references* while the Keystore+Tink store itself is a Phase 3.6 deliverable.
- **A second host-history table, a second refresh path, a second speed limiter, or a second supervisor.** One of each, in the place this spec names.
- **Silent background WebView refresh.** Prohibited in 2.4 and prohibited here — it does not work on captcha/click sites, by design.

**Terminology (canonical, used identically in spec, plan, tasks, research, data-model, and contracts):** a speed limit is always a **cap** in bytes/second; the token-bucket mechanism is always a **bucket** (per-download bucket, global bucket); the rate a download actually gets is its **effective rate** = min(per-download cap, global cap); **presence** means screen ON and the app in the foreground; a **host-limit evidence** is always the 2.4 FR-004 observation (never "host-limit signal" except as the `HostLimitEvidence` event's payload field); the 2.8 rungs are always named **execution ladder** (never "background mode"); a **heal step** is one rung of the 2.12 stall ladder; **Safe Mode** is always the 2.12 crash-loop state (never "safe mode" for anything else).

## Clarifications

### Resolved from project context (not re-asked)

- **2.5 numbers are adopted defaults, not Mister's.** The plan prescribes the mechanism (shared token buckets, `ForwardingSource` wrap, blocking wait on the worker thread, no hot-path allocation) but no numbers. Burst capacity, the minimum cap, the wait slice, and the presence rule are adopted defaults below, each changeable by the owner at plan review without redesign.
- **2.6 evidence comes only from 2.4's rule.** Only "new connection fails with 403/429/RST while a sibling transfers" (spec 007 FR-004) is evidence. A heal-driven connection reduction (2.12), a user pause, a stall, or a slow host is never evidence and never lowers a learned limit.
- **2.7 reuses the Publisher; it does not rewrite it.** `Publisher.copyWithHash` already streams `.part` → MediaStore while computing SHA-256 in one pass and throws `PublishException` (`HASH_MISMATCH` / `SIZE_MISMATCH`); `EngineImpl.publishStep` already enters `VERIFYING`, then `PUBLISHING`, then `COMPLETED`, and `failRow` already records the reason. What 2.7 adds is the corrupted-byte proof, MD5/SHA-1 compatibility, the `actualHash` persistence rule, and the PUBLISHING-crash recovery wiring (which 2.12's Doctor runs).
- **2.8 removes promises; it does not add them.** "02:00:00 exact start", "auto-start on reboot", and "overnight without the user on every phone" are removed promises (plan §2.8). The ladder promises only what the platform allows, and every rung states what it does not promise.
- **T048 auto-start policy is decided here, in 2.8.** Spec 006 T048 decided (owner-delegated, 2026-11-27): crashed RUNNING downloads rest at PAUSED (option B, as built); the auto-start policy itself is revisited in the 2.8 execution ladder. FR-810 settles it: no auto-start on recovery/boot; auto-start happens only through a ladder rung the user entered (user-visible UIDT/FGS start, exact-alarm rung, or a permitted background chunk).
- **2.9/2.10 credentials are references, never values.** FTP/proxy usernames and passwords are never stored in Room, never logged, and never passed as plain strings through the engine. They ride as an opaque `CredentialRef` (Keystore alias reference); the Keystore+Tink store that resolves it is a Phase 3.6 deliverable. Harness proof uses an in-memory test credential provider; production wiring plugs into the same interface in 3.6.
- **2.11's metered rule defaults to permissive.** Downloads work on mobile data by default. Wi-Fi-only is opt-in (global toggle or per-download flag). A Wi-Fi-only download that meets mobile data stops and waits; it never silently spends mobile data.
- **2.12's mirror step is a hook, not a source.** There is no mirror/alternate-URL store in the engine yet (multi-source is NIA v2 research, not a Phase 2 deliverable). The stall ladder's "mirror try" step calls a `MirrorProvider` with no implementor in 2.12; the step is skipped with a HealLog entry until a mirror source exists.
- **2.13's budgets are targets until measured.** Architecture §14.2 numbers (cold start ≤ ~1.5 s, jank < ~5%, install size) are starting targets, not measured values. They become budgets only after measurement on the reference low-end device (≈2 GB RAM, A53-class) — which stays an open on-device row without a phone. 2.13 delivers the tiers, knobs, pools, dispatchers, profiles, benchmark harness, and the budgets doc; calibration is not claimed.

### Adopted defaults (spec decisions, owner-changeable at plan review without redesign)

- **2.5 burst capacity** = max(rate, 32 KiB). A fresh bucket holds one second of tokens at the cap, but never less than 32 KiB, so a single 8 KiB read never waits on a full bucket.
- **2.5 minimum cap** = 1 KiB/s. A cap below 1 KiB/s is clamped to 1 KiB/s; 0/null = unlimited. The floor plus the throttle heartbeat (FR-510) makes a false stall impossible by construction: at 1 KiB/s an 8 KiB chunk waits at most ~8 s, far under the 20 s watchdog.
- **2.5 wait slice** = 100 ms. A throttle wait parks in slices of at most 100 ms and checks pause/cancel each slice, so a pause or cancel is noticed within 100 ms even at the minimum cap.
- **2.5 presence** = screen ON **and** app in the foreground. The architecture's "X minutes without interaction" is not directly observable without invasive touch tracking, so the spec adopts the screen+foreground proxy and records the difference.
- **2.5 full-speed-when-away** defaults OFF. A cap the user set is a promise; lifting it when the screen goes off must be opt-in, not silent. The toggle lives in `EngineSettings`; Phase 3 UI writes it.
- **2.6 learned-limit step** = −1 on evidence (floor 1), +1 per completed download (ceiling = the tier max, or 128 when the many-connections toggle is on). Starting count for a host with no history = the tier default (LOW 4, MID/HIGH 8).
- **2.6 throughput learning** uses unthrottled segments only. A throttled download's throughput is the cap's, not the host's; recording it would teach the table a lie. Throttled segments are excluded from `avgThroughput`.
- **2.8 exact-alarm grace**: an exact alarm fires a one-shot window; if the user does not interact and the window's work is not user-visible, the engine checkpoints and stops rather than holding a foreground service open.
- **2.11 resume delay after network return** reuses the 2.4 backoff numbers (2 s doubling, 60 s cap, ±25% jitter) — no new numbers are invented for it.
- **2.12 breaker** = ≥3 failures of one module in 10 minutes → OPEN; cooldown 10 minutes → HALF-OPEN one try; user retry allowed at any time. Crash-loop guard = ≥3 process crashes in the sliding window (adopted window: 10 minutes) → Safe Mode.
- **2.13 tier knobs** are architecture §14.1's table as the starting point (LOW 4/16 connections, MID/HIGH 8/32, 128 advanced; buffers 32/64/128 KiB pooled; progress tick 1 Hz LOW / 2 Hz MID / 2–4 Hz HIGH; checkpoint 3 s / 2 s / 1–2 s). 2.1's proven connection numbers are not changed without measurement.

## User Scenarios & Testing *(mandatory)*

The "user" of this combined spec is the person downloading on a real phone: on a capped connection, on a flaky host, on mobile data, overnight, on a 2 GB device — and the developer proving the engine behaves sanely in each case. Nothing in this spec adds a user-facing downloads screen (Phase 3); the only new user-visible surfaces are the 2.12 diagnostics screen and the notifications 2.8/2.11 post.

### 2.5 — Speed limiter

#### User Story 5.1 — One download obeys its own cap (Priority: P1)

A download has a per-download speed cap. It downloads at that cap — not faster, not much slower — while other downloads run at their own speeds. The cap is a promise the engine keeps for the whole download, and the file still arrives intact.

**Independent Test**: Against the harness (fast server, 64 MiB file): set a per-download cap, measure the effective rate from wall time over the transfer; assert within ±10% of the cap and the final hash matches. Repeat at two different caps.

**Acceptance Scenarios**:

1. **Given** a download with a per-download cap of C, **When** it runs, **Then** its measured effective rate is within ±10% of C and the final hash matches the source.
2. **Given** a download with no per-download cap and no global cap, **When** it runs, **Then** it runs at full speed (within noise of the unthrottled baseline) — the limiter adds no slowdown when nothing is capped.
3. **Given** a download with a per-download cap, **When** its segments are re-split (2.2), **Then** the cap still binds the download as a whole — the thief and the victim share the one per-download bucket and the measured rate stays within ±10%.

#### User Story 5.2 — The global cap binds all downloads together (Priority: P1)

A global cap is set. Several downloads run at once. Their combined speed stays at the global cap — no download starves, and the sum never exceeds the cap by more than the measurement tolerance.

**Independent Test**: Against the harness: two downloads under one global cap; measure each download's rate and the sum; assert the sum is within ±10% of the cap and each download makes progress (no starvation).

**Acceptance Scenarios**:

1. **Given** a global cap of C and two concurrent downloads, **When** both run, **Then** their combined measured rate is within ±10% of C and both complete with matching hashes.
2. **Given** a global cap and a per-download cap on the same download, **When** it runs, **Then** its effective rate is the smaller of the two (min rule) — both caps apply, neither is bypassed.
3. **Given** several workers of one download drawing on the global bucket, **When** another download starts, **Then** the second download still gets tokens — the bucket serves waiting workers first-in-first-out and no worker waits indefinitely while others keep acquiring.

#### User Story 5.3 — A cap changed mid-download takes effect at once (Priority: P1)

A download is running at one cap. The cap is changed while it runs. The download's speed changes to the new cap without restarting, re-probing, or losing bytes.

**Independent Test**: Against the harness: start a download at cap X, change the cap to Y mid-download, measure the rate before and after the change; assert the post-change rate is within ±10% of Y and the final hash matches.

**Acceptance Scenarios**:

1. **Given** a running download at cap X, **When** the cap is changed to Y, **Then** the measured rate moves to Y (within ±10%) from the next read onward — no restart, no re-probe, no bytes re-downloaded.
2. **Given** a running download, **When** its cap is removed (set to unlimited), **Then** it accelerates to full speed without restarting.
3. **Given** a download whose cap changed, **When** its persisted state is read back, **Then** the stored cap matches the new value — the change survives a restart.

#### User Story 5.4 — Full speed when away (Priority: P2)

The user enables "full speed when away". While the user is present (screen on, app in foreground) the caps apply. When the user leaves (screen off, or the app backgrounded) the caps lift and the download runs at full speed. When the user returns, the caps apply again.

**Independent Test**: Against the harness with a test-controlled presence source: cap set, presence = present → rate is capped; presence = away → rate is full speed; presence = present again → rate is capped again; final hash matches throughout.

**Acceptance Scenarios**:

1. **Given** "full speed when away" enabled and a cap set, **When** presence changes to away, **Then** the download runs at full speed until presence returns.
2. **Given** "full speed when away" disabled (the default), **When** presence changes to away, **Then** the cap still applies — the toggle, not the screen, decides.
3. **Given** the toggle enabled, **When** the app is killed and restarted, **Then** the toggle's stored value is honoured — it is a persisted setting, not a session flag.

#### User Story 5.5 — A throttled download never looks stalled, and pause/cancel still answer at once (Priority: P2)

A download is throttled to a very low cap. It keeps making progress, slowly. The stall watchdog never fires on it — throttling is not stalling. And when the user pauses or cancels it, it stops within a moment, not after the throttle wait drains.

**Independent Test**: Against the harness at the minimum cap (1 KiB/s): assert the download completes with no stall event and a matching hash; separately, pause mid-throttle and assert the pause lands within ~100 ms + scheduling, with the durable offset intact.

**Acceptance Scenarios**:

1. **Given** a download throttled to 1 KiB/s, **When** it runs, **Then** no stall is detected for the whole download (the throttle heartbeat keeps the watchdog fed) and it completes with a matching hash.
2. **Given** a download parked in a throttle wait, **When** the user pauses it, **Then** the pause is honoured within 100 ms of the next wait slice and the download rests at PAUSED at its durable offset.
3. **Given** a download parked in a throttle wait, **When** the user cancels it, **Then** the cancel is honoured within the same bound and no partial publish happens.

#### User Story 5.6 — Throttling is honest and leaves torrent alone (Priority: P3)

The caps a download shows are the caps the engine enforces. Torrent traffic never touches the HTTP buckets — the global cap is an HTTP budget until the Phase 9 arbiter exists, and the spec says so instead of pretending otherwise.

**Independent Test**: Read back the persisted per-download cap and the settings global cap after every change and assert they match the engine's enforced rates; inspect the build for any bucket reference in `:feature-torrent` and assert there is none.

**Acceptance Scenarios**:

1. **Given** any cap change, **When** the row and the settings are read back, **Then** they match the enforced caps — no cap is shown that the engine does not enforce.
2. **Given** the codebase, **When** it is inspected, **Then** `:feature-torrent` contains no reference to the HTTP token buckets, and the Phase 9 arbiter is recorded as the handoff that will join the budgets.
3. **Given** a download that was throttled, **When** its throughput is considered for host learning (2.6), **Then** its throttled segments are excluded from `avgThroughput` — the table never learns the cap as the host's speed.

### 2.6 — Per-host learned limits

#### User Story 6.1 — A host that refuses extra connections is learned, not fought (Priority: P1)

A host accepts 4 connections and refuses the 5th (the 2.4 evidence rule fires). The engine records the limit for that host and never opens a 5th connection to it again — the download completes on 4, and the user sees no error.

**Independent Test**: Against the harness (host that 403s above 4 connections): assert the engine settles at 4 connections, the download completes with a matching hash, no error is shown, and the host-history row records limit 4.

**Acceptance Scenarios**:

1. **Given** a host that refuses connections above 4, **When** a download runs against it, **Then** the engine settles at 4 connections, completes with a matching hash, and the host-history row records `learnedConnectionLimit = 4`.
2. **Given** a host with a learned limit, **When** a new download to that host starts, **Then** it starts at the learned limit — it does not re-probe with 8 and get refused again.
3. **Given** a host-limit evidence event, **When** the download later completes, **Then** the host's limit is lowered by exactly 1 per evidence event (floor 1) — one refusal costs one connection, not the whole table.

#### User Story 6.2 — A healthy host earns its connections back (Priority: P2)

A host that used to refuse connections now serves cleanly. Each completed download against it raises its learned limit by 1, up to the tier ceiling — the engine recovers capacity it once lost, slowly and measurably.

**Independent Test**: Against the harness: seed a host row at limit 2, complete downloads against a now-healthy host, assert the limit rises by 1 per completed download and stops at the ceiling.

**Acceptance Scenarios**:

1. **Given** a host row at limit 2 on a healthy host, **When** downloads complete against it, **Then** the limit rises by 1 per completed download.
2. **Given** a host row at the tier ceiling, **When** more downloads complete, **Then** the limit does not exceed the ceiling (tier max, or 128 when many-connections is on).
3. **Given** a host row, **When** the app restarts, **Then** the row survives — the learned limit is persisted in Room, not memory.

#### User Story 6.3 — The learned table is the one table (Priority: P3)

The host-history table this phase writes is the same table Phase 6.1's adaptive policy will read. No second table is built, here or there — 6.1 adds only the live marginal-gain controller on top of it.

**Independent Test**: Inspect the schema: exactly one host-history table exists; the 6.1 handoff in the plan names this table as its input and adds no table of its own.

**Acceptance Scenarios**:

1. **Given** the schema, **When** it is inspected, **Then** exactly one `host_history` table exists with the columns this spec names.
2. **Given** a throttled download (2.5), **When** its segments complete, **Then** their throughput is not recorded in `avgThroughput`.
3. **Given** a heal-driven connection reduction (2.12), **When** it happens, **Then** no host-limit evidence is emitted and the learned limit is unchanged.

### 2.7 — Checksum verification + publish

#### User Story 7.1 — A corrupted download fails verification with a clear reason (Priority: P1)

A download finishes but one byte in the file is not what the server sent. Verification catches it: the download goes FAILED with a clear `HASH_MISMATCH` reason, the pending MediaStore entry is deleted, and nothing half-published is left behind.

**Independent Test**: Against the harness (corrupted-byte scenario, expected SHA-256 supplied at enqueue): assert the download enters `VERIFYING`, fails with `HASH_MISMATCH`, the pending entry is deleted, and no file is published.

**Acceptance Scenarios**:

1. **Given** a completed download whose bytes do not match the supplied SHA-256, **When** verification runs, **Then** the download goes FAILED with reason `HASH_MISMATCH` and the pending MediaStore entry is deleted.
2. **Given** a completed download with no expected hash, **When** verification runs, **Then** the byte count is checked against the declared size (and a clean copy passes) — verification still runs, it does not silently skip.
3. **Given** a verification failure, **When** the user retries the download, **Then** it is a fresh enqueue (the FAILED row is terminal, per spec 003 FR-013) — a failed verification never auto-retries the same bytes.

#### User Story 7.2 — MD5 and SHA-1 work for compatibility (Priority: P2)

Some sources publish MD5 or SHA-1 checksums. The engine accepts them as expected hashes for comparison — SHA-256 stays the default and the computed hash, but a supplied MD5/SHA-1 is honoured instead of rejected.

**Independent Test**: Enqueue downloads with MD5 and SHA-1 expected hashes (correct and incorrect values); assert correct values pass verification and incorrect values fail with `HASH_MISMATCH`.

**Acceptance Scenarios**:

1. **Given** an MD5 expected hash that matches, **When** verification runs, **Then** the download completes.
2. **Given** a SHA-1 expected hash that does not match, **When** verification runs, **Then** the download fails with `HASH_MISMATCH`.
3. **Given** an expected hash of the wrong length or non-hex characters, **When** it is supplied at enqueue, **Then** it is rejected at enqueue with a clear error — a malformed hash never reaches verification.

#### User Story 7.3 — A crash during publish recovers cleanly (Priority: P2)

The app is killed while a download is being published. On restart, the half-published entry is found and resolved — resumed or cleaned — and the download does not end up both published and missing, or published twice.

**Independent Test**: Simulate a kill during `PUBLISHING` (pending entry recorded, copy incomplete); on recovery assert the orphan is resolved (republish from the intact `.part` or clean delete) and the row ends in exactly one terminal state.

**Acceptance Scenarios**:

1. **Given** a crash during `PUBLISHING` with a recorded pending entry, **When** recovery runs, **Then** the entry is resolved exactly once — republished if the `.part` is intact, deleted if it is not.
2. **Given** a completed download, **When** its row is read, **Then** `actualHash` holds the computed SHA-256 — verification's result is persisted, not recomputed on every read.
3. **Given** the verify+publish pass, **When** it runs, **Then** it is still one read pass (hash while copying) — verification does not add a second full read of a large file.

### 2.8 — Execution ladder

#### User Story 8.1 — A download started by the user keeps running while the user watches (Priority: P1)

The user starts a download with the app open, or taps a notification action. The engine runs under the user-visible rung (UIDT on API 34+, dataSync FGS on API 29–33) — exempt from standard job quotas, with a progress notification the user can see and stop.

**Independent Test**: On-device (Android 14/15/16 — open rows without a phone): long download under UIDT/FGS; assert it runs past the background limits, the notification shows, and a user Stop ends it cleanly with a checkpoint. Harness proves the engine-side contract (one UIDT job for the whole engine, `setEstimatedNetworkBytes` after probe) without a device.

**Acceptance Scenarios**:

1. **Given** the app is user-visible and a download starts, **When** the engine runs, **Then** exactly one UIDT job (API 34+) or one dataSync FGS (API 29–33) hosts the whole engine — never one job per file.
2. **Given** a UIDT job, **When** the user presses Stop in Task Manager, **Then** the process dies at once with no `onStopJob` — and the download still resumes from its durable offset, because crash safety (2.3) is the protection, not the callback.
3. **Given** a dataSync FGS on Android 15, **When** the 6h/24h budget is exhausted, **Then** `onTimeout` checkpoints all state and stops cleanly — the engine never pretends the budget does not exist.

#### User Story 8.2 — A scheduled window runs what the platform allows, and says what it did not (Priority: P1)

The scheduler has a window (Phase 3.5). When the window comes and the app is not visible, the engine runs in background chunks (WorkManager/JobScheduler, ~10-minute pieces with checkpoints) — or, where the platform forbids it, it does not run and tells the user why instead of silently doing nothing.

**Independent Test**: On-device (open rows): scheduled window on a real device; record how much ran, when it stopped, and what the user was told. Harness proves the chunk contract (work stops at the chunk boundary with a checkpoint; a later chunk resumes from it).

**Acceptance Scenarios**:

1. **Given** a scheduled window with the app in the background, **When** the window runs, **Then** the engine works in bounded chunks and checkpoints at every chunk boundary — a chunk that is killed loses at most one chunk of progress.
2. **Given** a background chunk that the platform will not start (Doze, quota, bucket), **When** it is refused, **Then** the user gets a "tap to resume" notification instead of silence — the tap is the exemption that opens rung 1.
3. **Given** a scheduled window, **When** it is described anywhere, **Then** it is described as a window, never as an exact start time — "02:00:00 sharp" is a removed promise.

#### User Story 8.3 — The user may allow exact alarms, and only then (Priority: P2)

The user grants exact-alarm access in system settings (with an in-app guide). An exact alarm fires and the engine may start a foreground service from it. Without the grant, no exact start is attempted and no exact-alarm permission is requested directly.

**Independent Test**: On-device (open rows): grant `SCHEDULE_EXACT_ALARM`, fire an alarm, assert the FGS starts from the exemption; without the grant, assert no exact start is attempted. Harness proves the alarm→start wiring with a fake alarm source.

**Acceptance Scenarios**:

1. **Given** the user granted exact-alarm access, **When** an alarm fires, **Then** the engine may start its foreground service from the exemption and run the scheduled work.
2. **Given** the user did not grant it, **When** a scheduled window arrives, **Then** no exact start is attempted — the window falls back to WorkManager chunks or tap-to-resume.
3. **Given** any exact-alarm request, **When** it is made, **Then** it uses `SCHEDULE_EXACT_ALARM` only — `USE_EXACT_ALARM` is never requested (it is for alarm/clock apps only) and battery-optimization exemption is never requested directly (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`); the user is guided to the system settings screen instead.

#### User Story 8.4 — Reboot and crash never lose the queue, and never silently restart it (Priority: P2)

The phone reboots. The queue, the downloads, and their durable offsets are all still there. Nothing auto-starts on boot: the user gets a resume notification (or a background chunk, where allowed), and the auto-start policy from T048 is honoured — crashed RUNNING downloads rest at PAUSED until a ladder rung starts them.

**Independent Test**: On-device (open rows): reboot with queued/running downloads; assert the queue survives, nothing auto-starts, and a resume tap starts the queue. Harness proves the recovery-side contract (rows reconcile, no auto-start by recovery).

**Acceptance Scenarios**:

1. **Given** a reboot with queued and running downloads, **When** the phone comes back, **Then** every row and durable offset survives, and nothing starts by itself — recovery leaves them QUEUED/PAUSED as they were.
2. **Given** a boot, **When** the app first runs, **Then** WorkManager is re-scheduled and a resume notification is posted — boot is a re-schedule + a prompt, not a start.
3. **Given** a crashed RUNNING download (T048), **When** recovery runs, **Then** it rests at PAUSED — auto-start happens only through a ladder rung the user entered (user-visible start, exact-alarm rung, or a permitted background chunk), never from recovery or boot alone.

### 2.9 — FTP / FTPS

#### User Story 9.1 — An FTP file downloads in segments and resumes (Priority: P1)

A file on an FTP server downloads with several connections and resumes after a drop — the same planner, workers, and durable offsets as HTTP, behind the new transport interface.

**Independent Test**: Against the harness FTP server: multi-connection FTP download + hash match; drop mid-download and resume from the durable offset; assert the same segment table and checkpoint rules as HTTP.

**Acceptance Scenarios**:

1. **Given** an FTP URL, **When** it downloads, **Then** it uses `REST`+`RETR` per segment connection, completes with a matching hash, and resumes from its durable offset after a drop.
2. **Given** an FTP server that does not support `REST`, **When** a download runs against it, **Then** it falls back to single-stream (no resume) with a clear note — it never pretends to resume where it cannot.
3. **Given** an FTP download, **When** its transport is inspected, **Then** the planner, workers, retry, and checkpoint code are the HTTP ones — only the transport behind the `Transport` interface differs.

#### User Story 9.2 — FTPS encrypts the transfer (Priority: P1)

An FTPS URL downloads with explicit TLS: the control connection upgrades with `AUTH TLS`, the data channel is protected, and credentials are never sent in the clear.

**Independent Test**: Against the harness FTPS server: assert the `AUTH TLS` upgrade happens before login, data-channel protection is on, credentials never appear in cleartext on the wire, and the file completes with a matching hash.

**Acceptance Scenarios**:

1. **Given** an `ftps://` URL, **When** it connects, **Then** it uses explicit TLS (`AUTH TLS` before login, `PROT P` on the data channel) — implicit FTPS (port 990) is never attempted.
2. **Given** an FTPS server whose certificate is untrusted, **When** it connects, **Then** the connection fails with a clear TLS error — certificate errors are never silently accepted.
3. **Given** an FTPS download, **When** it runs, **Then** it uses passive mode only — active mode is never attempted (it does not survive NAT).

#### User Story 9.3 — FTP credentials are safe and the failure is clear (Priority: P2)

An FTP URL carries credentials. They are stored as a reference, never in plain text, never in a log. A wrong password fails with a clear authentication error, not a generic failure.

**Independent Test**: Enqueue an FTP download with credentials; assert no credential value appears in Room, in any log, or in any error string; attempt with a wrong password and assert a clear authentication error.

**Acceptance Scenarios**:

1. **Given** FTP credentials, **When** they are stored, **Then** only a `CredentialRef` is stored — the value lives in the Keystore-backed store (Phase 3.6), and the harness uses an in-memory test provider behind the same interface.
2. **Given** wrong FTP credentials, **When** login fails, **Then** the download fails with a clear authentication reason — it never retries a bad password in a loop.
3. **Given** any FTP error, **When** it is recorded, **Then** the recorded reason names the FTP failure (e.g. `FTP_AUTH_FAILED`, `FTP_REST_UNSUPPORTED`) — never a bare `IOException` message.

### 2.10 — Proxy support

#### User Story 10.1 — Downloads go through the configured proxy (Priority: P1)

A global HTTP proxy is configured. Downloads go through it — the proxy's log shows the requests, the files arrive intact, and the engine behaves as if the proxy were the network.

**Independent Test**: Against a local proxy in front of the harness: assert the download's requests appear in the proxy log, the file completes with a matching hash, and no request bypasses the proxy.

**Acceptance Scenarios**:

1. **Given** a global HTTP proxy, **When** a download runs, **Then** every HTTP request for it goes through the proxy and the file completes with a matching hash.
2. **Given** a global SOCKS proxy, **When** a download runs, **Then** the connection is established through the SOCKS proxy — the engine does not fall back to a direct connection.
3. **Given** a per-download proxy override, **When** that download runs, **Then** it uses its own proxy while other downloads use the global one.

#### User Story 10.2 — Proxy credentials stay secret and failures are clear (Priority: P2)

The proxy needs a username and password. They are stored as a reference, never logged, and a wrong password produces a clear proxy-authentication error instead of a mysterious failure.

**Independent Test**: Configure a proxy with credentials; assert no credential value appears in any log or stored row; connect with wrong credentials and assert a clear `PROXY_AUTH_FAILED` reason.

**Acceptance Scenarios**:

1. **Given** proxy credentials, **When** they are stored or used, **Then** only a `CredentialRef` is stored and no credential value ever appears in a log line.
2. **Given** wrong proxy credentials, **When** the proxy answers 407, **Then** the download fails with a clear proxy-authentication reason — it never retries the bad credentials.
3. **Given** an unreachable proxy, **When** a download runs, **Then** it fails with a clear proxy-unreachable reason — the engine never silently falls back to a direct connection.

#### User Story 10.3 — FTP goes through the proxy too (Priority: P3)

An FTP download with a proxy configured uses the proxy for its control and data connections — the same proxy rules as HTTP, through the transport that owns FTP.

**Independent Test**: Against the harness FTP server behind a local proxy: assert the FTP control connection goes through the proxy and the file completes with a matching hash.

**Acceptance Scenarios**:

1. **Given** an FTP download and a SOCKS proxy, **When** it runs, **Then** the FTP connections go through the proxy.
2. **Given** an FTP download and an HTTP-only proxy, **When** it runs, **Then** it fails with a clear reason (HTTP proxies do not carry FTP) — it never silently goes direct.

### 2.11 — Network policy

#### User Story 11.1 — Losing the network parks downloads, and return resumes them (Priority: P1)

The network drops mid-download. Downloads go to `WAITING_NETWORK` — no error, no failure, no lost bytes. The network returns and they resume from their durable offsets, with backoff.

**Independent Test**: On-device (open rows): Wi-Fi off mid-download → `WAITING_NETWORK` → Wi-Fi on → resume from offset, hash matches. Harness proves the state-machine contract with a fake connectivity source (enter/exit `WAITING_NETWORK`, resume delay honoured).

**Acceptance Scenarios**:

1. **Given** running downloads, **When** the network is lost, **Then** every affected download moves to `WAITING_NETWORK` with its durable offset intact — none fails, none is marked as an error.
2. **Given** downloads in `WAITING_NETWORK`, **When** the network returns, **Then** they resume from their durable offsets after the resume delay (2 s doubling, 60 s cap, ±25% jitter) — not all at once in a thundering herd.
3. **Given** a download in `WAITING_NETWORK`, **When** the user pauses it, **Then** it goes PAUSED — the user decision wins over the network wait.

#### User Story 11.2 — Wi-Fi-only means Wi-Fi only (Priority: P1)

A download is marked Wi-Fi-only (globally or per-download). On mobile data it waits. If the phone switches from Wi-Fi to mobile mid-download, the download stops at once and waits for Wi-Fi again — it never spends mobile data it was told not to spend.

**Independent Test**: On-device (open rows): Wi-Fi-only download, switch Wi-Fi → mobile mid-download → stops at once; switch back → resumes from offset. Harness proves the rule evaluation with a fake connectivity source (metered/unmetered transitions).

**Acceptance Scenarios**:

1. **Given** a Wi-Fi-only download and only mobile data available, **When** it is enqueued, **Then** it waits in `WAITING_NETWORK` (reason `WIFI_ONLY`) instead of starting on mobile data.
2. **Given** a running Wi-Fi-only download, **When** the network switches Wi-Fi → mobile, **Then** it stops within one progress tick and waits — no further bytes are fetched on mobile data.
3. **Given** a Wi-Fi-only download waiting, **When** Wi-Fi returns, **Then** it resumes from its durable offset without user action.

#### User Story 11.3 — A captive portal is recognised, not downloaded (Priority: P2)

The network is a captive portal (hotel/airport Wi-Fi). The engine recognises the portal's HTML answer for what it is instead of saving a login page as the file.

**Independent Test**: Against the harness (portal scenario returning HTML for a file URL): assert the download enters `WAITING_NETWORK` with reason `CAPTIVE_PORTAL` and the user is told to sign in — the HTML is never saved as the file.

**Acceptance Scenarios**:

1. **Given** a captive portal answering HTML where a file was expected, **When** the engine sees it, **Then** the download waits with reason `CAPTIVE_PORTAL` and the user is notified — the portal page is never written to the `.part` file.
2. **Given** a captive portal, **When** the user signs in and the portal clears, **Then** the download resumes from its durable offset.
3. **Given** a genuine HTML file download (a `.html` file the user asked for), **When** it downloads, **Then** it is not misread as a portal — the portal check applies only where a non-HTML file was expected.

#### User Story 11.4 — Metered rules are honoured per download (Priority: P3)

A download is marked "metered not allowed" (or the global metered rule is on). On a metered connection it waits; on an unmetered one it runs. The rule is stored per download and survives a restart.

**Independent Test**: Harness with a fake connectivity source: metered network + disallowed download → waits; unmetered network → runs; assert the stored flags survive a restart.

**Acceptance Scenarios**:

1. **Given** a download that disallows metered networks, **When** only a metered network is available, **Then** it waits in `WAITING_NETWORK` instead of starting.
2. **Given** the global metered rule on, **When** a download without its own rule runs, **Then** the global rule applies — per-download flags override the global rule only where set.
3. **Given** a network change, **When** it happens, **Then** the policy is re-evaluated for every running and waiting download — a change never leaves a download running on a network its rule forbids.

### 2.12 — Self-heal core

#### User Story 12.1 — A stalled worker is healed step by step, not just retried (Priority: P1)

A worker stalls. The heal ladder runs: recycle the connection, then reduce connections, then refresh the link, then try a mirror, then fail with a clear reason. Each step has a budget; the ladder never loops forever, and the download either recovers or fails honestly.

**Independent Test**: Against the harness (stall + FaultInjector hooks): assert the ladder steps run in order, each within its budget, the download recovers where recovery is possible, and a download that cannot recover fails with the recorded reason — never a silent loop.

**Acceptance Scenarios**:

1. **Given** a stalled worker, **When** the ladder runs, **Then** it recycles the connection first; if the stall persists it reduces connections; then it tries link refresh; then the mirror hook; then FAILED with the recorded reason.
2. **Given** a ladder run, **When** any step succeeds, **Then** the ladder stops — later steps do not run after a recovery.
3. **Given** a ladder run, **When** it is recorded, **Then** every step and its outcome appear in the HealLog — the heal is visible, not silent.

#### User Story 12.2 — Startup finds and fixes what is broken (Priority: P1)

The app starts. The Doctor checks the database, the state invariants, the `.part` files, and the MediaStore — and fixes what it finds: a corrupt database is rebuilt from the journal snapshot, a missing `.part` is re-fetched from its offset, an orphan pending entry is resolved, a stuck state is moved back to PAUSED/QUEUED.

**Independent Test**: Chaos set (each proven in the combined gate): corrupt DB → rebuilt from journal snapshot; `.part` deleted/truncated → re-verified and resumed; orphan `IS_PENDING` → resolved; RUNNING with no worker → moved back. In every case no data is lost and the final hash matches where the download completes.

**Acceptance Scenarios**:

1. **Given** a corrupt database at startup, **When** the Doctor runs, **Then** it rebuilds from the journal snapshot + `.part` scan + re-probe, tells the user what was rebuilt, and never enters a restart loop.
2. **Given** a `.part` file that is missing or the wrong size at startup, **When** the Doctor reconciles, **Then** only the affected part is re-downloaded — the healthy segments are kept.
3. **Given** a download stuck in RUNNING with no live worker, **When** the Doctor checks invariants, **Then** it is moved back to PAUSED/QUEUED — a stuck state never survives a restart.

#### User Story 12.3 — A crash loop drops into Safe Mode instead of dying (Priority: P2)

The app crashes three times in a row at startup. On the next start it opens in Safe Mode: only core modules run, optional modules are off, a banner says so, and the user can export diagnostics. Ten clean minutes (or a user action) returns it to normal.

**Independent Test**: Simulate three startup crashes; assert the fourth start opens in Safe Mode with only `safeModeEligible` modules running, the banner shows, and diagnostics export works; assert a clean 10-minute run (or user action) exits Safe Mode.

**Acceptance Scenarios**:

1. **Given** ≥3 crashes in the 10-minute sliding window, **When** the app starts again, **Then** it starts in Safe Mode with only core modules — it never crash-loops.
2. **Given** Safe Mode, **When** the user opens the app, **Then** a banner names Safe Mode and offers diagnostics export — the user is told, not left guessing.
3. **Given** Safe Mode, **When** the app runs cleanly for 10 minutes (or the user exits it), **Then** it returns to normal mode with optional modules restored.

#### User Story 12.4 — A full disk pauses cleanly and resumes when space returns (Priority: P2)

The disk fills mid-download. The download pauses with `OUT_OF_SPACE` and the user is told. Space is freed; the download resumes by itself from its durable offset — the user does not have to find and resume it by hand.

**Independent Test**: Against the harness + FaultInjector disk-full hook: fill the disk mid-download → `OUT_OF_SPACE` pause; free space → auto-resume from the durable offset with a matching final hash.

**Acceptance Scenarios**:

1. **Given** a disk-full pause, **When** space becomes available, **Then** the download auto-resumes from its durable offset — no manual resume is needed.
2. **Given** a disk-full pause, **When** the user checks, **Then** the reason shown is `OUT_OF_SPACE` — never a generic error.
3. **Given** a download that cannot resume because space is still short, **When** it is checked, **Then** it stays paused with the same reason — it never retries into the same wall.

#### User Story 12.5 — Healing is visible and its limits are honest (Priority: P3)

Every heal is written to the HealLog. The "Self-heal activity" screen shows what failed, what was tried, and what happened. Diagnostics export redacts secrets. And where healing cannot help — OS force-stop, Doze, bad storage, wrong credentials — the screen says so plainly instead of pretending.

**Independent Test**: Run the chaos set; assert every heal appears in the HealLog with module, action, and outcome; assert the diagnostics export contains no credential, token, or cookie value; assert the honest-limits note is present on the screen.

**Acceptance Scenarios**:

1. **Given** any heal, **When** it happens, **Then** the HealLog records the module, the failure, the action, and the outcome — nothing heals silently.
2. **Given** a diagnostics export, **When** it is inspected, **Then** it contains no secret (no credential, token, cookie, or query-token) — redaction is verified, not assumed.
3. **Given** the corrupt-DB surfacing 2.3 deliberately did not build, **When** a rebuild happens, **Then** the user is told on the Self-heal activity screen and by notification — this phase owns that surfacing.

### 2.13 — Low-end performance foundation

#### User Story 13.1 — The device tier decides the knobs (Priority: P1)

A LOW-tier phone (2 GB RAM) and a HIGH-tier phone run the same build. The LOW phone uses fewer connections, smaller pooled buffers, and a slower progress tick; the HIGH phone uses more. The tier is decided from real signals, and every knob reads the tier instead of a hardcoded number.

**Independent Test**: Unit + harness: assert the tier mapping from signals (low-RAM / memory class / RAM / cores) and assert each knob (connections, buffer size, progress tick, checkpoint interval) follows the tier table; assert no knob in the engine reads a hardcoded constant where a tier knob exists.

**Acceptance Scenarios**:

1. **Given** a LOW-tier profile, **When** the engine runs, **Then** it uses the LOW row of the tier table (4 connections/file default, 16 max; 32 KiB pooled buffers; 1 Hz progress tick; 3 s checkpoint interval).
2. **Given** a HIGH-tier profile, **When** the engine runs, **Then** it uses the HIGH row (8/32, 128 advanced; 128 KiB buffers; 2–4 Hz tick; 1–2 s checkpoint).
3. **Given** a tier change at runtime (memory pressure arrives), **When** it happens, **Then** the knobs that can change live (progress tick, new-download connection counts) follow the new tier — in-flight downloads are not torn down to re-tier.

#### User Story 13.2 — The hot path allocates nothing and the workers are bounded (Priority: P1)

A download runs. The read→write hot path allocates no per-chunk objects, buffers come from a pool, and the worker dispatcher is bounded — a burst of downloads cannot explode the thread count.

**Independent Test**: Allocation + thread-count measurement on a harness download: assert zero per-chunk allocation on the hot path (pooled buffers reused), the worker thread count stays within the tier bound, and the final hash matches.

**Acceptance Scenarios**:

1. **Given** a running download, **When** its hot path is measured, **Then** no per-chunk allocation occurs — buffers are pooled and reused.
2. **Given** many concurrent downloads, **When** they run, **Then** the worker thread count never exceeds the tier's bounded dispatcher limit — the current unbounded cached pool is replaced, not kept.
3. **Given** the pooled buffers, **When** memory pressure arrives, **Then** the pool shrinks (`onTrimMemory`) instead of holding memory the system needs.

#### User Story 13.3 — Pressure, heat, and battery saver degrade gracefully (Priority: P2)

Memory pressure arrives, the device heats up, or battery saver turns on. The app reacts: pools and caches shrink, connections drop, new starts stop — and the downloads already running keep their data and resume their pace when the pressure lifts.

**Independent Test**: Harness + fake signals: inject memory pressure → pools shrink; inject thermal ≥ moderate → connections reduce and new starts stop; enable battery saver → concurrency drops; assert no download loses bytes and the final hashes match.

**Acceptance Scenarios**:

1. **Given** memory pressure, **When** it is signalled, **Then** pools and caches shrink within one trim cycle and no download is killed for memory the app could have released.
2. **Given** thermal state ≥ moderate, **When** it is signalled, **Then** the engine reduces connections and refuses new starts until the device cools.
3. **Given** battery saver on, **When** it is signalled, **Then** concurrency drops (and the charging-only option, if set, is honoured) — the app never fights the system's power saving.

#### User Story 13.4 — Startup is fast, the install is small, and budgets are written down (Priority: P2)

The app cold-starts quickly, the install stays small, and the performance budgets are written in `perf-budgets.md` as targets — with the reference-device measurements left open until a phone measures them, not filled in with guesses.

**Independent Test**: Macrobenchmark harness (startup + 1 GB download + 4 parallel files on the reference profile): assert the harness runs and reports; assert `perf-budgets.md` exists with targets marked uncalibrated and the reference-device measurements listed as open rows.

**Acceptance Scenarios**:

1. **Given** the Macrobenchmark harness, **When** it runs, **Then** it reports cold-start time, jank, and memory for the reference scenarios — the harness exists and runs, even where the device numbers stay open.
2. **Given** `perf-budgets.md`, **When** it is read, **Then** every budget is marked as a target or a measured value — no target is presented as a measurement.
3. **Given** the Baseline + Startup Profiles, **When** the app is built, **Then** the profiles are packaged (Baseline Profile + Startup Profile setup complete) and the perf CI job is defined (file only — CI itself does not run until all phases are complete locally).

## Edge Cases

### 2.5

- What happens when the global cap is smaller than the per-download cap? The min rule applies: the global cap binds. The per-download cap is not an entitlement to exceed the global one.
- What happens when a cap is set while no download runs? The bucket rate is stored; the next download starts throttled from its first read. No restart is needed.
- What happens when the presence signal is unavailable (no provider registered, e.g. unit tests)? Presence defaults to present — caps apply. The safe default is "capped", never "unlimited".
- What happens when a throttled worker's segment is stolen (2.2)? The thief reads through the same per-download bucket; the bucket is per-download, not per-segment, so the split changes nothing about throttling.
- What happens when the user sets a cap of 0? 0 means unlimited, not "no bytes". A cap of 0 never blocks a download.
- What happens when the device is LOW-tier and the cap is high? The tier does not override the user's cap; the cap binds and the tier's connection defaults still apply.

### 2.6

- What happens when a host has no history row? The download starts at the tier default (LOW 4, MID/HIGH 8); the first evidence event creates the row.
- What happens when a host's learned limit is 1 and the download needs a probe? The probe is the one connection; the limit of 1 still allows it — a learned limit never blocks the probe.
- What happens when evidence arrives for a host mid-download while 2.4's per-run cap is already active? The 2.4 per-run cap governs the running download; the learned limit is written to the table for the *next* download. The running download is not re-planned mid-flight.
- What happens when the same host is reached via different URL spellings (case, trailing dot)? Host keys are lower-cased URL hosts, exactly as 2.4's `HostWaitRegistry` keys them — one host, one row.
- What happens when a download to a host fails for a non-limit reason (404, DNS)? No evidence, no table change. Only the 2.4 rule writes evidence.

### 2.7

- What happens when the expected hash is supplied but the file is shorter than declared? `SIZE_MISMATCH` fires (existing `PublishStream` rule) — a short file never passes as "verified".
- What happens when `totalBytes` is unknown (chunked/streamed)? The copy itself is the pass criterion; the computed SHA-256 is still persisted as `actualHash` for the record.
- What happens when the user cancels during `VERIFYING`? The cancel is honoured, the pending entry (if any) is deleted, and no publish happens.
- What happens when the same file is downloaded twice with the same expected hash? Both verify independently; there is no cross-download hash cache in this phase (the `hash_index` table is Phase 6.3).
- What happens when verification passes but the MediaStore write fails (no space, permission)? The download fails with the publish reason, not as "verified" — a file that is not published is not COMPLETED.

### 2.8

- What happens when the user taps Stop on a UIDT job's notification? The engine checkpoints and stops; the downloads rest where they were (RUNNING → PAUSED at durable offsets, per the T048 rule) and resume on the next user-visible start.
- What happens when an exact alarm fires while the app is already in the foreground? The alarm is a no-op — the engine is already running under rung 1; no second foreground service is started.
- What happens when WorkManager's 10 KB `Data` limit is hit? Download records are never put in `Data` — only download IDs travel; the rows are read from Room by the worker.
- What happens when the device is in Doze and a WorkManager chunk is deferred? The chunk runs when the platform allows it; the user is not told the download "failed" — a deferred chunk is not a failure.
- What happens on Android 16 when a job with FGS hits the runtime quota? The job stops at the quota; the engine checkpoints; the next chunk or tap resumes it. The quota is a platform fact, not an error.

### 2.9

- What happens when an FTP URL has no credentials and the server wants none? Anonymous login is attempted (`anonymous` / empty password) only when no credentials were supplied; an anonymous failure is a clear auth error, not a retry loop.
- What happens when the FTP server's `SIZE` disagrees with the downloaded bytes? The same validator-safe resume rules as HTTP apply: a mismatch fails verification (2.7) with a clear reason.
- What happens when the FTP control connection drops mid-transfer? The segment retries from its durable offset under the 2.4 retry rules — FTP failures go through the same taxonomy (timeout/reset → retryable; 530 auth → never-retry).
- What happens when an `ftp://` URL is given for a server that only speaks HTTP? The transport fails fast with a clear protocol error — the engine never re-interprets the URL as HTTP.

### 2.10

- What happens when the proxy settings change mid-download? In-flight connections keep their proxy; new connections use the new settings. A proxy change never tears down a running transfer.
- What happens when the proxy is configured but the URL is `localhost` / the harness? Loopback bypasses the proxy (standard `nonProxyHosts` behaviour for localhost); the harness proof runs against the local proxy explicitly, not by accident.
- What happens when a proxy credential expires mid-download? The next connection fails with `PROXY_AUTH_FAILED`; the download does not loop on the dead credential.
- What happens when both a global proxy and a per-download proxy are set? The per-download proxy wins for that download; the global proxy applies to everything else.

### 2.11

- What happens when the network flaps rapidly (up/down/up within seconds)? The resume delay (backoff) debounces the flap — downloads do not start/stop on every flap; a flap shorter than the delay costs no restart.
- What happens when the device has two networks (Wi-Fi + mobile) and Wi-Fi drops? The engine re-evaluates: if mobile is allowed for the download it continues on mobile (with a `NetworkCallback` re-evaluation); if Wi-Fi-only, it waits.
- What happens when a VPN is active? A VPN is a network, not a block — downloads continue over it. VPN-only mode (fail closed when the VPN drops) is a v1.1 feature, not this phase.
- What happens when the user disables "Wi-Fi-only" mid-wait? The waiting download becomes eligible at once and resumes on the next policy evaluation — the user does not have to re-enqueue it.
- What happens when a download is in `WAITING_NETWORK` and the app is killed? Recovery leaves it in `WAITING_NETWORK` (clamped to trusted offsets, like PAUSED); it resumes when the network returns, never auto-started by recovery alone.

### 2.12

- What happens when the Doctor finds a database it cannot rebuild (journal snapshot missing *and* `.part` scan inconclusive)? It fails safe: the affected downloads are marked FAILED with `DB_CORRUPT`, nothing is deleted, and the user is told — a failed rebuild never deletes user data to "fix" it.
- What happens when the Supervisor's breaker is OPEN for the engine module itself? The engine is core (`safeModeEligible = true`); an OPEN engine breaker means downloads stop with a clear notice, not a silent app. The app itself stays usable.
- What happens when a heal step throws? The step is recorded as failed in the HealLog and the ladder moves to the next step — a throwing heal step never crashes the ladder.
- What happens when disk-full auto-resume fires but the space freed is less than the remaining bytes? The download stays paused — auto-resume requires free space ≥ remaining bytes + a margin (adopted margin: 64 MiB or 10% of remaining, whichever is larger).
- What happens when Safe Mode is entered while downloads run? Running downloads are checkpointed and paused; Safe Mode never kills a transfer without checkpointing it first.

### 2.13

- What happens when the tier cannot be determined (no signals available)? The tier defaults to MID — the middle of the table, never LOW (which would under-use a good phone) and never HIGH (which would overwhelm a weak one).
- What happens when a pool allocation fails (out of memory while pooling)? The pool falls back to a plain allocation for that read and records the pressure — a pool miss never fails a download.
- What happens when the Macrobenchmark module cannot run (no device)? The harness exists and its scenarios are defined; the numbers stay open rows. A missing device never blocks the build.
- What happens when a budget is exceeded in the perf CI job? The job fails with the budget name and the measured value — a broken budget is a failed build, not a warning.

## Requirements *(mandatory)*

### Functional Requirements

#### 2.5 — Speed limiter

- **FR-501**: The limiter MUST use shared token buckets: one per-download bucket per running download plus one global bucket shared by all HTTP downloads. A download's effective rate is min(per-download cap, global cap); a cap of 0/null means unlimited for that bucket.
- **FR-502**: Throttling MUST happen by wrapping the response `Source` in a `ForwardingSource` at both read sites (ranged loop and single-stream loop). No OkHttp interceptor may throttle a body. The probe/re-probe requests MUST NOT be throttled, and the verify+publish pass (2.7, disk read) MUST NOT be throttled.
- **FR-503**: The token bucket MUST refill from a monotonic clock, keep a fractional (double-precision) token balance, and have capacity = max(rate, 32 KiB). Tokens MUST be acquired after the underlying read returns, for the actual bytes read (post-acquire) — never for the requested buffer size.
- **FR-504**: A throttle wait MUST park on the worker thread in slices of at most 100 ms, checking pause/cancel each slice. A wait MUST be woken by a rate change (the next acquire uses the new rate) and MUST NOT strand a worker past a user pause/cancel.
- **FR-505**: The bucket MUST serve waiting workers first-in-first-out. No worker may wait indefinitely while other workers keep acquiring; the per-download cap is the fairness control between downloads.
- **FR-506**: Caps MUST be stored and read live: the global cap in `EngineSettings` (DataStore `Flow`, changeable mid-download with effect from the next acquire, no restart), the per-download cap in the Room `downloads` row (`speedLimitBytesPerSec`, nullable; schema v2 → v3). A cap change MUST be reflected in the stored value before the next read.
- **FR-507**: A cap below 1 KiB/s MUST be clamped to 1 KiB/s. A cap of 0/null MUST mean unlimited. The floor and the unlimited value MUST be the same in the engine, the settings, and the row.
- **FR-508**: The hot path MUST NOT allocate per read: the wrapped source MUST NOT allocate a buffer, a lambda, or a collection per `read()` call; bucket state MUST be read through volatile/atomic fields, never a database read per read.
- **FR-509**: The limiter MUST NOT add a dependency. `TokenBucket` and `ThrottledSource` are pure Kotlin in `:core-network` (Okio `ForwardingSource`, already on the classpath via OkHttp 5.4.0 / Okio 3.17.0); the engine owns only the wiring and the settings observation.
- **FR-510**: A throttled worker MUST NOT trip the stall watchdog: the throttled source MUST update a shared `throttleWaitAtMs` (volatile, on the segment handle) on every wait slice, and the watchdog's liveness input MUST be max(`lastByteAtMs`, `throttleWaitAtMs`). The 1 KiB/s floor (FR-507) plus this heartbeat MUST make a false stall impossible by construction.
- **FR-511**: Throttling MUST survive re-splits and retries unchanged: buckets are per-download, not per-segment; a split or a retry MUST NEVER reset bucket state, and a retried segment's reads MUST be throttled identically to a first attempt's.
- **FR-512**: "Full speed when away" MUST bypass both buckets when enabled and presence is away. Presence is screen ON **and** app in the foreground, supplied by a `PresenceProvider` interface in `:core-runtime` with an `:app` implementation and a test fake; when no provider is registered presence defaults to present (caps apply). The toggle defaults OFF and is persisted in `EngineSettings`.
- **FR-513**: Torrent traffic MUST NOT touch the HTTP buckets. `:feature-torrent` MUST contain no reference to them. The global cap is an HTTP-only budget until the Phase 9 arbiter exists; that limitation MUST be stated wherever the global cap is described, never hidden.
- **FR-514**: Throttled segments MUST be excluded from 2.6's `avgThroughput` learning. The limiter MUST expose whether a download was throttled so the host-history write can skip it.
- **FR-515**: This micro-phase MUST NOT build: the data cap / `WAITING_LIMIT`, the Phase 9 arbiter, any UI screen (settings hooks only — Phase 3 UI writes them), or NIA learning from throttled samples (Phase 6.1 handoff).

#### 2.6 — Per-host learned limits

- **FR-601**: The engine MUST persist one `host_history` table (Room): `host` (lower-cased URL host, primary key), `learnedConnectionLimit`, `avgThroughput`, `lastOutcome`, `updatedAt`. Exactly one such table MUST exist; Phase 6.1 MUST reuse it and add no table of its own.
- **FR-602**: The learned limit MUST start at the tier default for a host with no row (LOW 4, MID/HIGH 8). A new download to a known host MUST start at the learned limit.
- **FR-603**: On host-limit evidence (spec 007 FR-004 only) the learned limit MUST decrease by 1 (floor 1) and the row MUST be written. No other event — heal reduction, stall, pause, non-limit failure — MUST change the learned limit.
- **FR-604**: On a completed download against a host, the learned limit MUST increase by 1 (ceiling = tier max, or 128 when the many-connections toggle is on). A failed download MUST NOT raise the limit.
- **FR-605**: `avgThroughput` MUST be recorded from unthrottled segments only (FR-514). Throttled segments MUST be skipped. The value is an exponentially-weighted moving average over completed downloads (adopted weight: newest sample 25%).
- **FR-606**: The learned limit MUST apply at the supervisor launch gate: a download to a host MUST NOT open more concurrent connections than the learned limit, and the 2.4 per-run in-memory cap MUST still govern the running download (the learned limit governs the *next* download; the running download is not re-planned mid-flight).
- **FR-607**: The table MUST survive restarts (Room, single source of truth) and MUST be readable by the Phase 6.1 adaptive policy without a second store. The 2.6 write path MUST NOT depend on 6.1 existing.
- **FR-608**: This micro-phase MUST NOT build: per-host speed learning (throughput is recorded, not acted on — acting on it is 6.1), host block-listing, or any UI for the table (readable only through diagnostics until Phase 3/6).

#### 2.7 — Checksum verification + publish

- **FR-701**: Verification MUST run in the `VERIFYING` state, in the existing single pass: stream `.part` → MediaStore while computing the hash (the `Publisher` owns this). Verification MUST NOT add a second full read of the file.
- **FR-702**: A hash mismatch MUST fail the download with reason `HASH_MISMATCH`, delete the pending MediaStore entry, and publish nothing. A size mismatch (no expected hash, bytes copied ≠ declared size) MUST fail with `SIZE_MISMATCH` under the same rules.
- **FR-703**: The engine MUST accept expected hashes in SHA-256 (default, 64 hex chars), SHA-1 (40 hex), and MD5 (32 hex) for comparison. A malformed expected hash (wrong length, non-hex) MUST be rejected at enqueue, never at verification time. The computed hash is always SHA-256 and is persisted as `actualHash` on success.
- **FR-704**: The computed `actualHash` MUST be persisted on the row on success, and `publishedUri` + `publishState = DONE` MUST be written in the same step as the COMPLETED transition — a completed download MUST NOT exist without its hash on the row.
- **FR-705**: A crash during `PUBLISHING` MUST be recoverable from the row alone: `publishState = PENDING_ENTRY` + `publishedUri` recorded before the copy starts (existing `Publisher` contract). The orphan-resolution run is 2.12's Doctor; 2.7 MUST define the row states it resolves (republish if the `.part` is intact, delete if not) and MUST NOT leave a second resolution path.
- **FR-706**: A user cancel during `VERIFYING` or `PUBLISHING` MUST be honoured at once: any pending entry is deleted and no publish happens.
- **FR-707**: A verification failure MUST NOT auto-retry the same bytes. The FAILED row is terminal (spec 003 FR-013); a manual retry is a fresh enqueue.
- **FR-708**: This micro-phase MUST NOT build: a cross-download hash cache (the `hash_index` table is Phase 6.3), zip/7z extraction (Phase 3.11), or a second verify pass.

#### 2.8 — Execution ladder

- **FR-801**: The ladder MUST have exactly three rungs: (1) user-visible → UIDT job (API 34+, one job for the whole engine, `setEstimatedNetworkBytes` after probe) or dataSync FGS (API 29–33); (2) background without user action → WorkManager/JobScheduler chunks (~10-minute pieces, checkpoint at every boundary) or a "tap to resume" notification; (3) optional precision → `SCHEDULE_EXACT_ALARM` (user-granted) firing an FGS start. Each rung MUST be implemented behind the existing `ExecutionHost` interface in `:core-engine`.
- **FR-802**: UIDT MUST be one job for the whole engine, never one per file. A per-file UIDT job MUST be impossible by construction (the scheduler submits a single job id for the engine).
- **FR-803**: On Android 15 the dataSync FGS 6h/24h budget MUST be honoured: `onTimeout` MUST checkpoint all state and stop cleanly. App-foreground MUST reset the budget timer as the platform defines it.
- **FR-804**: A UIDT Stop from Task Manager MUST kill the process at once with no `onStopJob` — and MUST still be safe, because crash safety (2.3) is the protection. No code may depend on `onStopJob` running for a UIDT job.
- **FR-805**: WorkManager `Data` MUST carry only download IDs, never download records (10 KB cap). Chunk workers MUST read rows from Room.
- **FR-806**: `SCHEDULE_EXACT_ALARM` is the only exact-alarm mechanism. `USE_EXACT_ALARM` MUST never be requested. Battery-optimization exemption MUST never be requested directly (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`); the user MUST be guided to the system settings screen with an in-app guide.
- **FR-807**: Boot MUST NOT auto-start downloads. On boot the app MUST re-schedule WorkManager and post a resume notification; downloads start only on a user tap, an exact-alarm rung, or a permitted background chunk.
- **FR-808**: Recovery MUST NOT auto-start downloads. A QUEUED row with a past `nextRetryAt` and a crashed RUNNING row (resting at PAUSED per T048) MUST stay as they are until a ladder rung starts them.
- **FR-809**: The scheduler's windows (Phase 3.5) MUST be described and implemented as windows, never as exact start times. The removed promises ("02:00:00 exact start", "auto-start on reboot", "overnight without the user on every phone") MUST NOT appear in code, UI copy, or docs as promises.
- **FR-810**: The T048 auto-start policy is settled here: crashed RUNNING downloads rest at PAUSED (option B, as built). Auto-start is allowed ONLY through a ladder rung the user entered — a user-visible start, an exact-alarm rung, or a permitted background chunk. No other auto-start path may exist.
- **FR-811**: The 2.0 spike results table MUST exist in the docs (template now; measurements when the spike runs on a phone). Where a ladder rule can only be settled by a device measurement, the ladder MUST take the conservative branch and the spec MUST say which measurement would change it. Device measurements stay OPEN; they are not guessed.
- **FR-812**: This micro-phase MUST NOT build: a background FGS start without an exemption, a boot auto-start, an exact-time scheduler promise, or any WorkManager chain that assumes a chunk longer than ~10 minutes.

#### 2.9 — FTP / FTPS

- **FR-901**: The engine MUST gain a `Transport` interface in `:core-engine` behind which HTTP and FTP both run. The planner, workers, retry, checkpoint, and recovery code MUST NOT branch on transport; only the transport implementation differs. HTTP stays the default transport.
- **FR-902**: FTP MUST use `REST`+`RETR` per segment connection (one connection per worker, like HTTP/1.1 workers), passive mode only, and MUST resume from durable offsets under the same rules as HTTP. Active mode MUST never be attempted.
- **FR-903**: A server without `REST` support MUST fall back to single-stream (no resume) with a recorded reason — it MUST NEVER pretend to resume where it cannot.
- **FR-904**: FTPS MUST use explicit TLS only: `AUTH TLS` before login, `PBSZ`/`PROT P` on the data channel. Implicit FTPS (port 990) MUST never be attempted. An untrusted certificate MUST fail with a clear TLS error, never silently accepted.
- **FR-905**: FTP/FTPS MUST use Apache Commons Net 3.12.x (Apache-2.0; version pinned from Maven Central at implement time) — `FTPClient` for FTP, `FTPSClient` for FTPS. The dependency MUST pass the license check (constitution II) before it is added; no other FTP library may be introduced without the same check.
- **FR-906**: FTP credentials MUST be supplied as an opaque `CredentialRef` (Keystore alias reference), resolved by the credential store interface. No credential value may be stored in Room, passed as a plain string through the engine, or appear in any log or error string. The Keystore+Tink store implementation is Phase 3.6; the harness uses an in-memory test provider behind the same interface.
- **FR-907**: FTP failures MUST map to the 2.4 taxonomy: timeout/reset → retryable; 530 authentication → never-retry with reason `FTP_AUTH_FAILED`; `REST` unsupported → the FR-903 fallback, not an error. A bad password MUST never be retried in a loop.
- **FR-908**: The harness MUST gain a minimal FTP server scenario (own test-only code, no shipped dependency): `USER`/`PASS`, `REST`/`RETR`, `PASV`, `SIZE`, `FEAT`, and FTPS via the harness's existing runtime TLS certificate generation. The scenario MUST cover resume, `REST`-unsupported fallback, and FTPS.
- **FR-909**: This micro-phase MUST NOT build: SFTP (a different protocol, not FTP), active-mode FTP, implicit FTPS, or a second transport abstraction.

#### 2.10 — Proxy support

- **FR-1001**: HTTP proxying MUST go through OkHttp (`proxy` + `proxyAuthenticator` on the download and probe clients). SOCKS proxying MUST go through a `SocketFactory` supplied to OkHttp. No request may bypass the configured proxy except loopback (`nonProxyHosts` for localhost).
- **FR-1002**: FTP proxying MUST go through the SOCKS `SocketFactory` on the Commons Net client (`setSocketFactory`). An HTTP-only proxy MUST NOT be used for FTP: an FTP download with an HTTP-only proxy MUST fail with a clear reason instead of going direct.
- **FR-1003**: Proxy configuration MUST be global (in `EngineSettings`) with an optional per-download override stored in the row (`proxyHost`, `proxyPort`, `proxyCredentialRef`, all nullable). The per-download override MUST win for that download; the global proxy MUST apply to everything else.
- **FR-1004**: Proxy credentials MUST be supplied as an opaque `CredentialRef` (same interface as FR-906). No credential value may be stored in Room or appear in any log. A 407 response MUST fail with reason `PROXY_AUTH_FAILED` and MUST NOT be retried.
- **FR-1005**: An unreachable proxy MUST fail with a clear proxy-unreachable reason. The engine MUST NEVER silently fall back to a direct connection when a proxy is configured.
- **FR-1006**: A proxy change MUST apply to new connections only. In-flight connections MUST keep their proxy; a change MUST NEVER tear down a running transfer.
- **FR-1007**: This micro-phase MUST NOT build: a transparent proxy, a VPN (separate feature), or proxy auto-discovery (PAC/WPAD).

#### 2.11 — Network policy

- **FR-1101**: The engine MUST observe connectivity through `ConnectivityManager.NetworkCallback` (registered once, in `:core-engine` behind an interface with a test fake). A network loss MUST move every affected running download to `WAITING_NETWORK` with its durable offset intact — none fails, none is marked as an error.
- **FR-1102**: A return of the network MUST auto-resume waiting downloads from their durable offsets after the resume delay (2 s doubling, 60 s cap, ±25% jitter — the 2.4 numbers, reused). Resumes MUST be staggered by that delay, never a thundering herd.
- **FR-1103**: The Wi-Fi-only rule MUST exist globally (in `EngineSettings`) and per-download (row `wifiOnly`, default false). Evaluation is row OR global: either flag set means Wi-Fi only. A Wi-Fi-only download MUST NOT start on mobile data, and a Wi-Fi → mobile switch mid-download MUST stop it within one progress tick. Its wait state is `WAITING_NETWORK` with reason `WIFI_ONLY`; it auto-resumes when Wi-Fi returns.
- **FR-1104**: The metered rule MUST exist globally and per-download (row `allowMetered`, nullable — NULL means inherit the global rule, 0 = disallow metered, 1 = allow metered). A download that disallows metered networks MUST wait on a metered network. Per-download flags MUST override the global rule only where set (non-NULL).
- **FR-1105**: Every network change MUST re-evaluate the policy for every running and waiting download. A change MUST NEVER leave a download running on a network its rule forbids.
- **FR-1106**: A captive portal MUST be recognised: an HTML answer where a non-HTML file was expected MUST move the download to `WAITING_NETWORK` with reason `CAPTIVE_PORTAL` and notify the user — the portal page MUST NEVER be written to the `.part` file. A genuine `.html` file download MUST NOT be misread as a portal.
- **FR-1107**: A user pause MUST win over a network wait: pausing a `WAITING_NETWORK` download MUST move it to PAUSED. Disabling a Wi-Fi-only rule mid-wait MUST make the download eligible at once, with no re-enqueue needed.
- **FR-1108**: Recovery MUST leave `WAITING_NETWORK` rows in `WAITING_NETWORK` (clamped to trusted offsets, like PAUSED). Recovery MUST NOT auto-start them.
- **FR-1109**: This micro-phase MUST NOT build: VPN-only mode (v1.1 feature), low-battery pause (v2), or the data cap / `WAITING_LIMIT`.

#### 2.12 — Self-heal core

- **FR-1201**: The engine MUST run a `Supervisor` in `:core-runtime` over the `ModuleDescriptor` registry: a module failure restarts that module alone (exponential backoff + jitter) with the other modules unaffected. A module failing ≥3 times in 10 minutes MUST trip its circuit breaker to OPEN (module stopped, dependants DEGRADED, user notified); after a 10-minute cooldown it MAY try once (HALF-OPEN); the user may retry at any time. An infinite restart loop MUST be impossible by construction.
- **FR-1202**: A stalled worker MUST be healed by the ladder, in order: (1) recycle the connection, (2) reduce connections for that host, (3) refresh the link via `LinkRefresher`, (4) try the mirror hook, (5) FAILED with the recorded reason. Each step MUST have a budget; a step that succeeds MUST stop the ladder; every step and outcome MUST be written to the HealLog.
- **FR-1203**: The mirror step MUST call a `MirrorProvider` interface with no implementor in this phase. Until one exists the step MUST be skipped with a HealLog entry — it MUST NOT be faked as a recovery.
- **FR-1204**: The startup `Doctor` MUST run without blocking the UI, time-budgeted: `PRAGMA quick_check` (existing `DatabaseHealthGate`) → state invariants → DB↔`.part`↔MediaStore reconcile → orphan `IS_PENDING` resolution → stuck-state repair. Large repairs MUST run in the background; the user MUST see only what matters to them.
- **FR-1205**: A corrupt database MUST be rebuilt from the journal snapshot (file-based, atomic temp+rename, app-private) + `.part` scan + re-probe. A rebuild that cannot be completed MUST fail safe: affected downloads go FAILED with `DB_CORRUPT`, nothing is deleted, and the user is told. A rebuild MUST NEVER enter a restart loop.
- **FR-1206**: The crash-loop guard MUST write a "starting" marker file at process start and delete it on clean startup; finding the marker means the previous start crashed. ≥3 crashes in the 10-minute sliding window MUST enter Safe Mode: only `safeModeEligible` modules run, optional modules stop, a banner shows, and diagnostics export is offered. 10 clean minutes (or a user action) MUST exit Safe Mode.
- **FR-1207**: Disk-full auto-resume MUST resume `OUT_OF_SPACE`-paused downloads when free space ≥ remaining bytes + margin (adopted margin: max(64 MiB, 10% of remaining)). The check MUST run on engine start and on an explicit `resumeIfSpaceAvailable()` call from app start. A download that still lacks space MUST stay paused with the same reason.
- **FR-1208**: Every heal MUST be written to the `heal_log` table (Room ring buffer: ts, module, event, action, outcome — redacted). The "Self-heal activity" screen MUST show the log and offer a diagnostics export (zip) with all secrets redacted (no credential, token, cookie, or query-token may appear). No cloud upload may be a default; crash reporting stays opt-in.
- **FR-1209**: This phase OWNS the corrupt-DB surfacing 2.3 deliberately did not build: a rebuild MUST be told to the user on the Self-heal activity screen and by notification. The Phase 3 downloads UI surfacing is a handoff, not built here.
- **FR-1210**: `FaultHooks` MUST be extended for chaos testing: worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw. The first chaos set MUST be: worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw, crash ×3 — each with no data loss, bounded recovery, and a matching final hash where the download completes. The chaos suite runs in the combined Phase 2 gate, not per micro-phase.
- **FR-1211**: A heal step that throws MUST be recorded as failed in the HealLog and the ladder MUST move to the next step — a throwing heal step MUST NEVER crash the ladder.
- **FR-1212**: This micro-phase MUST NOT build: healing for OS force-stop, Doze, bad storage hardware, or wrong credentials beyond a clear result + user action (the honest limits, §13.8); a second supervisor; or a cloud diagnostics upload.

#### 2.13 — Low-end performance foundation

- **FR-1301**: `DeviceProfile` MUST carry the tier knob table (architecture §14.1 as the starting point): connections/file LOW 4 (max 16) / MID-HIGH 8 (max 32, 128 advanced); copy buffer LOW 32 KiB / MID 64 KiB / HIGH 128 KiB (pooled); progress tick LOW 1 Hz / MID 2 Hz / HIGH 2–4 Hz; checkpoint LOW 3 s / MID 2 s / HIGH 1–2 s. Every knob MUST read the tier; no knob may read a hardcoded constant where a tier knob exists. 2.1's proven connection numbers MUST NOT change without measurement.
- **FR-1302**: The hot path MUST allocate nothing per chunk: read buffers MUST come from a byte-buffer pool (sized per tier), and the pool MUST be the only source of read buffers in the engine and the Publisher. A pool miss MUST fall back to a plain allocation for that read and record the pressure — it MUST NEVER fail a download.
- **FR-1303**: The worker dispatcher MUST be bounded per tier (replacing the current unbounded cached thread pool). The thread count MUST NEVER exceed the tier bound however many downloads run.
- **FR-1304**: The progress pipeline MUST be throttled per tier (the existing conflated `maybeEmit` interval becomes tier-driven). UI updates MUST NOT exceed the tier tick. The engine MUST NEVER block on a UI observer.
- **FR-1305**: Memory pressure (`onTrimMemory`) MUST shrink pools and caches within one trim cycle. Thermal state ≥ moderate MUST reduce connections and refuse new starts until the device cools. Battery saver MUST reduce concurrency (and honour a charging-only option where set). None of these reactions may lose downloaded bytes.
- **FR-1306**: Baseline Profile + Startup Profile MUST be set up and packaged (`baseline-prof.txt`, profile rules). The Macrobenchmark harness MUST exist as a `:macrobenchmark` module with startup + download scenarios (1 GB download, 4 parallel files) for the reference profile.
- **FR-1307**: `perf-budgets.md` MUST exist with the architecture §14.2 budgets as targets (cold start ≤ ~1.5 s, jank < ~5%, install size, idle memory) — each marked target or measured, never a target presented as a measurement. The reference-device measurements (≈2 GB RAM, A53-class) MUST be listed as open rows until a phone measures them.
- **FR-1308**: A perf CI job MUST be defined (workflow file only). It MUST fail the build when a budget is exceeded, naming the budget and the measured value. CI itself MUST NOT run until all phases are complete locally (owner rule).
- **FR-1309**: The tier MUST default to MID when signals are unavailable. Lazy module init MUST keep the browser/automation/extractor unloaded until needed; the Hilt graph MUST stay light; the Doctor MUST run in the background.
- **FR-1310**: This micro-phase MUST NOT build: a second profiler, a release build change beyond R8 full mode + AAB splits (already the plan), or any feature that needs a phone to be claimed as measured.

## Key Entities

- **Token bucket**: A rate limiter with a capacity (max(rate, 32 KiB)) and a refill rate (the cap). Workers acquire tokens after each read for the bytes actually read. One per-download bucket per running download; one global bucket for all HTTP downloads.
- **Effective rate**: min(per-download cap, global cap) — the rate a download actually gets. Unlimited when both caps are unlimited.
- **Presence**: Screen ON and the app in the foreground. The only signal "full speed when away" reads.
- **`host_history` row**: One row per host: learned connection limit, average throughput (unthrottled only), last outcome, updated time. The single table 2.6 writes and 6.1 reads.
- **Journal snapshot**: The file-based, atomically-written snapshot of active downloads used to rebuild a corrupt database. It is a rebuild source, not a source of truth — Room stays the truth while it is healthy.
- **HealLog**: The ring-buffer record of every heal (module, failure, action, outcome). The "Self-heal activity" screen reads it.
- **Safe Mode**: The state after ≥3 startup crashes in 10 minutes: only core modules run, optional modules stop, a banner shows, diagnostics export is offered.
- **Execution ladder**: The three rungs (user-visible UIDT/FGS → background chunks or tap-to-resume → exact-alarm) plus the promises each rung does and does not make.
- **Tier knob**: One row of the DeviceProfile tier table (connections, buffer, tick, checkpoint) for LOW/MID/HIGH. Every performance-sensitive number reads a knob.
- **Mirror hook**: The unimplemented step of the stall ladder — a `MirrorProvider` interface with no implementor in 2.12.

## Success Criteria *(mandatory)*

### Measurable Outcomes

Proven in the combined Phase 2 verification pass (one gate + one proof for 2.4–2.13), not per micro-phase. Each criterion names its micro-phase so failures attribute correctly.

- **SC-5.1**: Per-download cap measured within ±10% on a 64 MiB harness download; hash matches; unlimited path runs at full speed within noise of the baseline.
- **SC-5.2**: Global cap shared by two concurrent downloads: combined rate within ±10% of the cap, both complete, neither starves; min rule proven (per-download cap below the global cap binds).
- **SC-5.3**: Cap changed mid-download takes effect from the next read (post-change rate within ±10% of the new cap); no restart, no re-probe, no re-downloaded bytes; stored cap matches after the change.
- **SC-5.4**: Full-speed-when-away proven with a test-controlled presence source (present → capped, away → full speed, present again → capped); default OFF proven (away with the toggle off stays capped).
- **SC-5.5**: Minimum cap (1 KiB/s) download completes with zero stall events and a matching hash; pause/cancel during a throttle wait lands within ~100 ms + scheduling.
- **SC-5.6**: No bucket reference in `:feature-torrent` (inspection); persisted caps read back equal to enforced caps; throttled segments excluded from `avgThroughput` (2.6 row inspection).
- **SC-6.1**: Host refusing above 4 connections: engine settles at 4, completes with a matching hash, no error shown, `host_history` records limit 4; a new download to that host starts at 4.
- **SC-6.2**: Healthy host: limit rises +1 per completed download to the ceiling and stops; rows survive a restart.
- **SC-6.3**: Exactly one `host_history` table exists (schema inspection); no second table in 6.1's handoff.
- **SC-7.1**: Corrupted-byte scenario with a supplied SHA-256: download enters `VERIFYING`, fails with `HASH_MISMATCH`, pending entry deleted, nothing published.
- **SC-7.2**: MD5 and SHA-1 expected hashes accepted (correct passes, incorrect fails `HASH_MISMATCH`); malformed hashes rejected at enqueue.
- **SC-7.3**: Kill during `PUBLISHING`: orphan resolved exactly once on recovery; `actualHash` persisted on every completed download; verify+publish stays one read pass.
- **SC-8.1**: One UIDT job for the whole engine (API 34+), `setEstimatedNetworkBytes` after probe; dataSync FGS on API 29–33; `onTimeout` checkpoints and stops cleanly (harness + on-device rows).
- **SC-8.2**: Background chunk contract: work stops at the chunk boundary with a checkpoint; a later chunk resumes from it; a refused chunk produces a tap-to-resume notification, never silence.
- **SC-8.3**: Exact-alarm rung: alarm → FGS start only when granted; no `USE_EXACT_ALARM` request anywhere in the build (inspection); no direct battery-optimization request (inspection).
- **SC-8.4**: Reboot: queue and offsets survive, nothing auto-starts, resume notification posted; recovery never auto-starts a download (harness + on-device rows).
- **SC-9.1**: Harness FTP server: multi-connection FTP download + hash match; resume from durable offset after a drop; `REST`-unsupported server falls back to single-stream.
- **SC-9.2**: Harness FTPS server: `AUTH TLS` before login, `PROT P` on, passive mode only, credentials never in cleartext; untrusted certificate fails with a clear TLS error.
- **SC-9.3**: No credential value in Room, in any log, or in any error string (inspection + grep); wrong credentials fail with a clear auth reason and are never retried in a loop.
- **SC-10.1**: Local proxy in front of the harness: every HTTP request for the download appears in the proxy log; file completes with a matching hash; loopback bypasses the proxy.
- **SC-10.2**: SOCKS proxy proven the same way; wrong proxy credentials fail `PROXY_AUTH_FAILED` with no retry; unreachable proxy fails with a clear reason and never falls back to direct.
- **SC-10.3**: FTP through the SOCKS proxy completes with a matching hash; FTP with an HTTP-only proxy fails with a clear reason.
- **SC-11.1**: Network loss → `WAITING_NETWORK` for every affected download, offsets intact; network return → resume from offsets after the staggered backoff delay; no thundering herd (request-log timing).
- **SC-11.2**: Wi-Fi-only: no start on mobile data; Wi-Fi → mobile switch stops the download within one progress tick; Wi-Fi return auto-resumes from the offset.
- **SC-11.3**: Captive-portal scenario: HTML answer → `WAITING_NETWORK` with `CAPTIVE_PORTAL`, user notified, HTML never written to the `.part` file; a genuine `.html` download is not misread.
- **SC-11.4**: Metered rules: disallowed download waits on metered, runs on unmetered; flags survive a restart; every network change re-evaluates every download.
- **SC-12.1**: Stall ladder: steps run in order within budget, recovery where possible, honest FAILED otherwise; every step in the HealLog; chaos set (worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw, crash ×3) with no data loss, bounded recovery, matching final hashes.
- **SC-12.2**: Corrupt DB rebuilt from journal snapshot + `.part` scan + re-probe; user told; no restart loop; unrecoverable rebuild fails safe (`DB_CORRUPT`, nothing deleted).
- **SC-12.3**: Crash ×3 → Safe Mode on the next start (core modules only, banner, diagnostics export); 10 clean minutes or user action exits Safe Mode.
- **SC-12.4**: Disk-full pause → `OUT_OF_SPACE` → space freed → auto-resume from the durable offset with a matching hash.
- **SC-12.5**: Diagnostics export contains no secret (redaction verified by grep); honest-limits note present on the Self-heal activity screen.
- **SC-13.1**: Tier table proven by unit tests (mapping + every knob follows the tier); no hardcoded knob where a tier knob exists (inspection).
- **SC-13.2**: Hot path allocates nothing per chunk (measurement); worker thread count stays within the tier bound under many concurrent downloads.
- **SC-13.3**: Fake-signal tests: memory pressure shrinks pools; thermal ≥ moderate reduces connections and stops new starts; battery saver drops concurrency; no bytes lost in any reaction.
- **SC-13.4**: Macrobenchmark harness runs and reports; `perf-budgets.md` exists with targets marked uncalibrated and reference-device measurements listed as open rows; Baseline + Startup Profiles packaged; perf CI job defined (file only).

## Assumptions

- The 2.4 numbers are carried forward unchanged (backoff 2 s → 60 s ±25% jitter, 5 attempts per episode, `Retry-After` cap 300 s, stall threshold 20 s, queue-level re-try 30 s / 3 re-tries) — 2.11's resume delay and 2.12's ladder budgets reuse them; no micro-phase invents new timing numbers without measured evidence.
- The harness (Phase 0.4) can serve: a fast file server for rate measurement, a host that refuses connections above a limit, a corrupted-byte scenario, an FTP/FTPS server (new, own test-only code), a local proxy in front of it, and a captive-portal scenario. If a hook does not exist yet, the plan team adds the hook — it is part of the combined verification, not a reason to weaken a criterion.
- Zero new shipped dependencies except Apache Commons Net 3.12.x for 2.9 (Apache-2.0, license-checked at implement time) and `androidx.work:work-runtime-ktx` for 2.8's background chunks (Apache-2.0; WorkManager is **not** on the classpath today — verified by grep, 2026-11-27 — so 2.8 adds it after the same license check and records it). Everything else is pure Kotlin on the existing classpath (OkHttp/Okio, Room, DataStore, Coroutines).
- No user-facing downloads/Settings screen is added in this spec. The 2.12 diagnostics screen is the only new screen; everything else surfaces through settings hooks, notifications, and the existing event/health channel.
- On-device rows stay open where no phone is available (owner rule: the owner tests on his device after the full plan is built); harness verification is the gate for the combined pass. This includes UIDT/FGS behaviour, reboot recovery, Wi-Fi switching, captive portals, the 2.0 spike measurements, and the 2.13 reference-device calibration.
- The combined verification gate (one gate + one proof for 2.4–2.13) is a later deliverable, not part of this spec's tasks. This spec's tasks end at compile checks; the gate's commands are listed in `quickstart.md` for that pass.
