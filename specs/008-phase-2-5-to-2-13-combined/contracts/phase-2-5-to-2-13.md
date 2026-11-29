# Contract: Phase 2.5–2.13 Combined — Full Engine

**Feature**: `008-phase-2-5-to-2-13-combined` | **Spec**: `spec.md` | **Plan**: `plan.md`

Normative rules for the implement team. Where this contract and the spec disagree, the spec wins and the disagreement is a defect to report, not a choice to make silently.

## §1. Speed limiter (2.5)

1.1. Buckets: one per-download bucket per running download + one global bucket for all HTTP downloads. Effective rate = min(per-download cap, global cap). 0/null = unlimited for that bucket.
1.2. Wrapping point: the response `Source` is wrapped in a `ForwardingSource` at exactly two places — the ranged read loop and the single-stream read loop. No other read path is throttled; the probe is never wrapped; the verify+publish pass is never wrapped.
1.3. Acquire model: post-acquire — read from the delegate first, then wait for tokens for the bytes actually returned. Never acquire for the requested buffer size.
1.4. Bucket math: capacity = max(rate, 32 KiB); refill from `System.nanoTime`; fractional token balance (`Double`); a rate change keeps existing tokens and recomputes capacity from the new rate.
1.5. Wait discipline: park in slices of at most 100 ms; check pause/cancel every slice; update `throttleWaitAtMs` every slice; wake on a rate change (the next acquire uses the new rate).
1.6. Fairness: waiting workers are served first-in-first-out; each acquire is for at most one read chunk (≤8 KiB). No worker waits indefinitely while others acquire.
1.7. Watchdog: the liveness input is max(`lastByteAtMs`, `throttleWaitAtMs`) at all three watchdog call sites. A throttled worker never trips the watchdog for throttling.
1.8. Caps: global cap in `EngineSettings` (Flow, live); per-download cap in the row (`speedLimitBytesPerSec`, nullable). A cap below 1 KiB/s clamps to 1 KiB/s. A stored cap always equals the enforced cap.
1.9. Presence: screen ON **and** app foreground = present (default when no provider is registered). Full-speed-when-away bypasses both buckets only when enabled (default OFF) and presence is away.
1.10. Forbidden: no bucket reference in `:feature-torrent`; no interceptor throttling; no per-read allocation; no per-read database/settings read; no second limiter.

## §2. Per-host learned limits (2.6)

2.1. Exactly one `host_history` table: `host` (lower-cased URL host, PK), `learnedConnectionLimit`, `avgThroughput`, `lastOutcome`, `updatedAt`.
2.2. Evidence only: the learned limit changes only on (a) a 2.4 `HostLimitEvidence` event (−1, floor 1) or (b) a completed download (+1, ceiling = tier max or 128 with many-connections on). Nothing else writes the limit.
2.3. Starting count: a host with no row starts at the tier default (LOW 4, MID/HIGH 8). A known host starts at its learned limit.
2.4. Throughput: `avgThroughput` is an EWMA (newest sample 25%) over unthrottled segments only. Throttled segments are skipped, never recorded.
2.5. Scope: the learned limit governs the *next* download's launch gate. The running download is governed by the 2.4 per-run cap and is never re-planned mid-flight.
2.6. Sharing: Phase 6.1 reads this table and adds no table of its own. The 2.6 write path does not depend on 6.1 existing.
2.7. Forbidden: no learning from stalls, pauses, heals, or non-limit failures; no host block-listing; no UI for the table in this phase.

## §3. Checksum verification + publish (2.7)

3.1. One pass: verification streams `.part` → MediaStore while computing the hash. No second full read.
3.2. Hashes: computed hash is always SHA-256. Expected hashes are accepted in SHA-256 (64 hex), SHA-1 (40 hex), MD5 (32 hex). Malformed expected hashes are rejected at enqueue.
3.3. Failure: mismatch → FAILED with `HASH_MISMATCH` (or `SIZE_MISMATCH` for a short file with no expected hash); the pending MediaStore entry is deleted; nothing is published.
3.4. Success: `actualHash` (SHA-256), `publishedUri`, and `publishState = DONE` are written with the COMPLETED transition. A completed download without its hash on the row is a defect.
3.5. Crash: `publishState = PENDING_ENTRY` + `publishedUri` are recorded before the copy starts. The Doctor resolves the orphan exactly once (republish if the `.part` is intact, delete if not).
3.6. Cancel during `VERIFYING`/`PUBLISHING` is honoured at once; any pending entry is deleted. A verification failure never auto-retries the same bytes (FAILED is terminal).
3.7. Forbidden: no cross-download hash cache; no second verify pass; no zip/7z extraction.

## §4. Execution ladder (2.8)

4.1. Three rungs, no more: (1) user-visible → one UIDT job (API 34+) or one dataSync FGS (API 29–33) for the whole engine; (2) background → WorkManager/JobScheduler chunks (~10 min, checkpoint at every boundary) or a tap-to-resume notification; (3) optional precision → `SCHEDULE_EXACT_ALARM` (user-granted) firing an FGS start. All behind `ExecutionHost`.
4.2. UIDT is one job for the whole engine. A per-file UIDT job is impossible by construction.
4.3. DataSync budget: Android 15, 6h/24h. `onTimeout` checkpoints all state and stops cleanly. A UIDT Stop from Task Manager kills the process with no `onStopJob` — crash safety, not the callback, is the protection.
4.4. WorkManager `Data` carries only download IDs, never records. Chunk workers read rows from Room.
4.5. Alarms: `SCHEDULE_EXACT_ALARM` only. `USE_EXACT_ALARM` is never requested. Battery-optimization exemption is never requested directly; the user is guided to the system settings screen.
4.6. Boot and recovery never auto-start a download. Boot re-schedules WorkManager and posts a resume notification. Recovery leaves QUEUED/PAUSED rows as they are.
4.7. Auto-start (T048): crashed RUNNING downloads rest at PAUSED. Auto-start happens only through a rung the user entered. No other auto-start path may exist.
4.8. Promises: scheduled windows are windows, never exact start times. The removed promises ("02:00:00 exact start", "auto-start on reboot", "overnight without the user on every phone") appear nowhere as promises.
4.9. Spike: the 2.0 results table exists (template now, measurements when the spike runs). Where a rule needs a device measurement, the ladder takes the conservative branch and says which measurement would change it.
4.10. Forbidden: a background FGS start without an exemption; a boot auto-start; an exact-time scheduler promise; a WorkManager chain assuming a chunk longer than ~10 minutes.

## §5. FTP / FTPS (2.9)

5.1. One `Transport` interface in `:core-engine`. The planner, workers, retry, checkpoint, and recovery never branch on transport. HTTP is the default.
5.2. FTP: `REST`+`RETR` per segment connection, passive mode only, resume from durable offsets under the HTTP rules. Active mode is never attempted.
5.3. No `REST` → single-stream fallback with a recorded reason. Never pretend to resume where the server cannot.
5.4. FTPS: explicit TLS only (`AUTH TLS` before login, `PBSZ`/`PROT P`). Implicit FTPS (port 990) is never attempted. An untrusted certificate fails with a clear TLS error, never silently accepted.
5.5. Library: Apache Commons Net 3.12.x (Apache-2.0, license-checked at implement time, version pinned from Maven Central). `FTPClient` / `FTPSClient`. No other FTP library without the same check.
5.6. Credentials: opaque `CredentialRef` only. No credential value in Room, in a log, or in an error string. The Keystore+Tink store is Phase 3.6; the harness uses an in-memory test provider behind the same interface.
5.7. Failures map to the 2.4 taxonomy: timeout/reset → retryable; 530 auth → never-retry `FTP_AUTH_FAILED`; `REST` unsupported → the §5.3 fallback. A bad password is never retried in a loop.
5.8. Forbidden: SFTP; active-mode FTP; implicit FTPS; a second transport abstraction.

## §6. Proxy support (2.10)

6.1. HTTP proxy via OkHttp `proxy` + `proxyAuthenticator`. SOCKS via a `SocketFactory` supplied to OkHttp. Loopback bypasses the proxy (`nonProxyHosts`).
6.2. FTP proxy via the SOCKS `SocketFactory` on the Commons Net client. An HTTP-only proxy never carries FTP: that combination fails with a clear reason instead of going direct.
6.3. Configuration: global in `EngineSettings`, optional per-download override in the row (`proxyHost`, `proxyPort`, `proxyCredentialRef`). Per-download wins for that download.
6.4. Credentials: opaque `CredentialRef` only (same interface as §5.6). A 407 fails with `PROXY_AUTH_FAILED` and is never retried. No credential value in any log.
6.5. Unreachable proxy fails with a clear proxy-unreachable reason. The engine never silently falls back to direct when a proxy is configured.
6.6. A proxy change applies to new connections only. In-flight connections keep their proxy.
6.7. Forbidden: transparent proxy; VPN; proxy auto-discovery (PAC/WPAD).

## §7. Network policy (2.11)

7.1. Observation: one `ConnectivityManager.NetworkCallback` registration, behind an interface with a test fake. Every network change re-evaluates the policy for every running and waiting download.
7.2. Loss: every affected running download moves to `WAITING_NETWORK` with its durable offset intact. None fails; none is marked as an error.
7.3. Return: auto-resume from durable offsets after the resume delay (2 s doubling, 60 s cap, ±25% jitter — the 2.4 numbers, reused), staggered, never a thundering herd.
7.4. Rules: Wi-Fi-only (global + per-download `wifiOnly`, default false; evaluation is row OR global) and metered (global + per-download `allowMetered`, nullable — NULL inherits the global rule, 0 disallows, 1 allows). A disallowed network parks the download in `WAITING_NETWORK` with a reason (`WIFI_ONLY`, `METERED_NOT_ALLOWED`). A Wi-Fi → mobile switch stops a Wi-Fi-only download within one progress tick.
7.5. Captive portal: an HTML answer where a non-HTML file was expected moves the download to `WAITING_NETWORK` with reason `CAPTIVE_PORTAL` and notifies the user. The portal page is never written to the `.part` file. A genuine `.html` download is exempt.
7.6. User wins: pausing a `WAITING_NETWORK` download moves it to PAUSED. Disabling a Wi-Fi-only rule mid-wait makes the download eligible at once, with no re-enqueue.
7.7. Recovery leaves `WAITING_NETWORK` rows in `WAITING_NETWORK` (clamped to trusted offsets). Recovery never auto-starts them.
7.8. Forbidden: VPN-only mode (v1.1); low-battery pause (v2); the data cap / `WAITING_LIMIT`.

## §8. Self-heal core (2.12)

8.1. Supervisor: a module failure restarts that module alone (exponential backoff + jitter). ≥3 failures of one module in 10 minutes → breaker OPEN (module stopped, dependants DEGRADED, user notified). After a 10-minute cooldown → HALF-OPEN, one try. User retry allowed at any time. No infinite restart loop by construction.
8.2. Stall ladder, in order: (1) recycle the connection, (2) reduce connections for that host, (3) refresh the link via `LinkRefresher`, (4) mirror hook, (5) FAILED with the recorded reason. One attempt per step per stall episode; a step that succeeds stops the ladder; every step and outcome goes to the HealLog.
8.3. Mirror: the step calls a `MirrorProvider` with no implementor in this phase. Until one exists the step is skipped with a HealLog entry. It is never faked as a recovery.
8.4. Doctor: runs at startup without blocking the UI, time-budgeted — `quick_check` → state invariants → DB↔`.part`↔MediaStore reconcile → orphan `IS_PENDING` resolution → stuck-state repair. Large repairs run in the background.
8.5. Rebuild: a corrupt database is rebuilt from the journal snapshot (atomic file) + `.part` scan + re-probe. A rebuild that cannot be completed fails safe: affected downloads go FAILED with `DB_CORRUPT`, nothing is deleted, the user is told. No restart loop.
8.6. Safe Mode: a "starting" marker file is written at process start and deleted on clean startup. ≥3 crashes in the 10-minute sliding window → Safe Mode (only `safeModeEligible` modules run, banner shows, diagnostics export offered). 10 clean minutes or a user action exits it.
8.7. Disk-full: auto-resume fires when free space ≥ remaining bytes + max(64 MiB, 10% of remaining). Checked on engine start and on `resumeIfSpaceAvailable()` from app start. A download that still lacks space stays paused with `OUT_OF_SPACE`.
8.8. Visibility: every heal is written to the `heal_log` table (ring buffer, 500 rows, redacted at write time). The Self-heal activity screen shows the log and offers a redacted diagnostics export (zip). No cloud upload by default; crash reporting stays opt-in.
8.9. Surfacing: this phase owns the corrupt-DB surfacing 2.3 did not build — a rebuild is told on the screen and by notification. The Phase 3 downloads-UI surfacing is a handoff, not built here.
8.10. Chaos: `FaultHooks` gains worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw. The first chaos set (worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, module `start()` throw, crash ×3) proves no data loss, bounded recovery, and matching final hashes. It runs in the combined gate.
8.11. A heal step that throws is recorded as failed and the ladder moves on. A throwing heal never crashes the ladder.
8.12. Forbidden: healing for OS force-stop, Doze, bad storage hardware, or wrong credentials beyond a clear result + user action; a second supervisor; a cloud diagnostics upload.

## §9. Low-end performance foundation (2.13)

9.1. Tier knobs: `DeviceProfile` carries the tier table (connections LOW 4/16, MID/HIGH 8/32, 128 advanced; buffers 32/64/128 KiB pooled; progress tick 1 Hz / 2 Hz / 2–4 Hz; checkpoint 3 s / 2 s / 1–2 s). Every performance-sensitive number reads a knob. 2.1's proven connection numbers do not change without measurement.
9.2. Hot path: read buffers come from the pool only (engine + Publisher). A pool miss falls back to a plain allocation for that read and records the pressure. No per-chunk allocation on the hot path.
9.3. Dispatchers: the worker dispatcher is bounded per tier (the unbounded cached pool is replaced, not tuned). The thread count never exceeds the tier bound.
9.4. Progress: the conflated emit interval is tier-driven. The engine never blocks on a UI observer.
9.5. Reactions: memory pressure (`onTrimMemory`) shrinks pools/caches within one trim cycle; thermal ≥ moderate reduces connections and refuses new starts; battery saver reduces concurrency. None loses downloaded bytes.
9.6. Profiles: Baseline Profile + Startup Profile are set up and packaged. The `:macrobenchmark` module holds the startup + download scenarios (1 GB download, 4 parallel files) for the reference profile.
9.7. Budgets: `perf-budgets.md` records the architecture §14.2 budgets as targets, each marked target or measured. Reference-device measurements (≈2 GB RAM, A53-class) are open rows until a phone measures them. A target is never presented as a measurement.
9.8. CI: the perf CI job is defined as a file only. It fails the build when a budget is exceeded, naming the budget and the measured value. CI does not run until all phases are complete locally.
9.9. Tier default: MID when signals are unavailable. Lazy module init keeps the browser/automation/extractor unloaded until needed; the Doctor runs in the background.
9.10. Forbidden: a second profiler; a release-build change beyond R8 full mode + AAB splits; any feature claimed as measured without a phone.
