# Cross-phase handoffs — Phase 2.5–2.13 → Phase 3+ (spec 008, T113)

Date: 2026-11-27. Consolidates the per-chunk handoff notes in
`specs/008-phase-2-5-to-2-13-combined/logs/` into one record. No new
handoff is invented here — each entry cites the artifact that defines it.
Nothing in this file is built in Phase 2; each item is owned by the
phase named.

## 1. Phase 9 arbiter — global speed cap for torrent (2.5 → Phase 9)

**Source:** `logs/phase9-arbiter-handoff.md` (T029), spec FR-515,
contracts §1.10.

- The 2.5 global bucket lives in `SpeedLimiter` (`:core-network`) and is
  acquired only from the engine's two HTTP read sites
  (`EngineImpl.streamIntoSegment`, `EngineImpl.downloadAttempt`, via
  `ThrottledSource`). Torrent traffic (Phase 9, libtorrent) does not pass
  through it and is not capped by it — the global cap is **HTTP-only
  until the arbiter exists**. Verified: zero bucket references in
  `:feature-torrent` (still the Phase 0 empty placeholder).
- Phase 9 must build **one token-bucket arbiter shared by HTTP and
  torrent**, so one global cap governs both transports:
  - The arbiter owns the global bucket. The HTTP `SpeedLimiter`'s global
    bucket hands over to it (or is replaced by it) — there must never be
    two global buckets ("no second limiter", contracts §1.10).
  - Per-download buckets stay HTTP-side; torrent per-download caps, if
    any, are the arbiter's concern, not `SpeedLimiter`'s.
  - Torrent must never acquire from `SpeedLimiter` directly; it acquires
    from the arbiter, which is the only global gate.
  - The full-speed-when-away bypass (`SpeedLimiter.isBypassed`) must keep
    working through the arbiter — presence + toggle still gate the global
    cap, for both transports.
- Related seam (already in place for 2.6): `EngineImpl.WorkerHandle.wasThrottled`
  (`@Volatile`, set in `onWaitSlice`) tells 2.6's completion path whether
  a download was throttled, so throttled segments are excluded from
  `avgThroughput` (FR-514).

## 2. Phase 6.1 host-history reuse — the one host-learning store (2.6 → Phase 6.1)

**Source:** `logs/phase6-1-host-history-handoff.md` (T037), spec FR-601/
FR-607, contracts §2.6, research Decisions 2.6-1/2.6-2, data-model §1.2.

- The table is `host_history` (Room schema v3): `host` (TEXT PK,
  lower-cased), `learnedConnectionLimit` (starts at the tier default; −1
  on 2.4 evidence, floor 1; +1 per completed download, ceiling = tier max
  or 128 with many-connections on), `avgThroughput` (REAL, EWMA newest
  25%, unthrottled completions only), `lastOutcome`
  (`SUCCESS`/`LIMITED`/`FAILED`), `updatedAt`. Access: `HostHistoryDao`
  (`get`/`upsert`/`delete`); logic in `core-engine/.../engine/HostHistory.kt`.
- Phase 6.1 reads it and adds **no table of its own** (SC-6.3). The live
  marginal-gain controller reads `learnedConnectionLimit` (already
  clamped by `startingLimit`/`knownLimit`) and `avgThroughput` for its
  decisions; `lastOutcome`/`updatedAt` are staleness/health signals.
- Rules 6.1 must not break:
  1. No new writers of `learnedConnectionLimit` — it moves only by the
     2.4 evidence rule and by completed downloads. A different cap for a
     run goes through the engine's per-run cap, never by editing the row.
  2. A slow host is not a limited host — throughput alone never lowers
     the limit; only 2.4 evidence does.
  3. Host keys are lower-cased (`Locale.ROOT`) everywhere; never write an
     empty-host row.
  4. Throttled samples are excluded from `avgThroughput` by construction;
     6.1 reads the EWMA as-is and must not re-derive throughput from
     throttled segments.

## 3. Phase 3.6 credential store — Keystore+Tink backing (2.9/2.10 → Phase 3.6)

**Source:** research Decision 2.9-3/2.10-1, spec FR-906/FR-296, contracts
§5.6, data-model §2.8, tasks T009, plan §IX.

- FTP and proxy credentials ride as an opaque `CredentialRef` (a Keystore
  alias reference). 2.9/2.10 define the `CredentialStore` interface
  (`resolve` never logs the value) and prove it with an **in-memory test
  provider**; the harness uses that provider behind the same interface.
- The production store — Keystore + Tink — is a **Phase 3.6 deliverable**
  and plugs into the same interface. Building a second secrets store in
  Phase 2 would have created two stores to reconcile later, so the
  interface boundary is the deliverable; the store itself is not built
  here.
- Invariant 3.6 inherits: no credential value may ever be stored in Room,
  passed as a plain string through the engine, or appear in any log or
  error string (proven in the combined gate by SC-9.3 / SC-10.2 greps).

## 4. Phase 3 downloads-UI surfacing — corrupt-DB rebuilds (2.12 → Phase 3)

**Source:** spec FR-1209, contracts §8.9, spec.md:447, data-model §5.

- 2.12 **owns** the corrupt-DB surfacing that 2.3 deliberately did not
  build: when the Doctor rebuilds a corrupt DB from the journal snapshot
  + `.part` scan + re-probe, the user is told **on the Self-heal activity
  screen and by notification** (SC-12.2). That surfacing is built in
  2.12.
- The **Phase 3 downloads-UI surfacing is a handoff, not built here**:
  the downloads screen (Phase 3) must also surface a rebuild — e.g. the
  affected download's row/state must reflect that its data was rebuilt,
  rather than silently looking like an ordinary download. The exact
  presentation is Phase 3's decision; the fact that a rebuild happened
  and which rows it touched is available from the Doctor's HealLog
  entries (`DB_CORRUPT` → `DB_REBUILD`, outcome `RECOVERED`/`FAILED`).
- Fail-safe rule 3 inherits: an unrecoverable rebuild fails safe
  (`DB_CORRUPT`, nothing deleted, no restart loop).

## 5. Phase 3.5 scheduler windows on the ladder (2.8 → Phase 3.5)

**Source:** research Decision 2.8-1, spec FR-809, spec.md:228, plan §2.8,
contracts §4.8–§4.9, `logs/spike-2-0-results-table.md` (T080).

- The scheduler (Phase 3.5) works **inside** the never-auto-start rule:
  a window is a **permission to run a chunk, not a promise to start at an
  exact minute**. A window arriving while the app is not visible runs the
  engine in background chunks (WorkManager/JobScheduler, ~10-minute pieces
  with checkpoints) — or, where the platform forbids it, does not run and
  tells the user why instead of silently doing nothing.
- The ladder rungs 3.5 builds on (exactly 3, behind `ExecutionHost`):
  (1) user-visible → one UIDT job (API 34+) or one dataSync FGS (API
  29–33) for the whole engine; (2) background → WorkManager/JobScheduler
  chunks or tap-to-resume notification; (3) optional precision →
  `SCHEDULE_EXACT_ALARM` (never `USE_EXACT_ALARM`) firing an FGS start.
- Removed promises 3.5 must never re-add without a device measurement:
  "02:00:00 exact start", "auto-start on reboot", "overnight without the
  user on every phone". Boot and recovery never auto-start a download
  (T048 settled: crashed RUNNING rests at PAUSED).
- The 2.0 spike's six measurements (UIDT screen-off 30+ min, FGS
  timeout/`onTimeout`, WorkManager at 02:00 in Doze, exact-alarm → FGS,
  post-reboot, OEM battery killers) are all OPEN and belong to the
  device pass — see `logs/open-on-device-rows.md`. A measurement refines
  a conservative branch; it cannot resurrect a removed promise.

## 6. Phase 3 Settings UI for the new hooks (2.5/2.10/2.11 → Phase 3)

**Source:** spec.md:22, spec.md:752, spec FR-515, data-model §1.5 (T015
keys), plan §IV.

- 2.5–2.13 add **settings hooks only** — DataStore keys, row columns,
  and engine APIs. The user-facing Settings/downloads UI that writes
  those hooks is **Phase 3**. No Phase 3 screen is built here (the only
  new screen in this spec is the 2.12 "Self-heal activity" screen).
- Hooks Phase 3 Settings UI must surface (all in `EngineSettings`,
  data-model §1.5; only the UI writes through the setters — the engine
  reads the Flows and reacts):
  - **2.5:** `global_speed_limit_bps` (`Long?`, null = unlimited; < 1024
    clamps to 1024, 0 stored as null) and `full_speed_when_away`
    (default `false`). Per-download cap is the row's
    `speedLimitBytesPerSec` (nullable), written via
    `DownloadEngine.setDownloadSpeedLimit` (1 KiB/s floor).
  - **2.10:** `proxy_host` / `proxy_port` / `proxy_credential_ref`
    (all nullable; credential is a reference, never a value). Row
    overrides `proxyHost`/`proxyPort`/`proxyCredentialRef` (per-download
    wins; loopback bypasses the proxy).
  - **2.11:** `wifi_only_global` (default `false`) and
    `allow_metered_global` (default `true`); row overrides `wifiOnly`
    (NOT NULL, default 0 — row OR global) and `allowMetered` (nullable —
    NULL = inherit the global rule; this nullability is what makes the
    per-download override reachable, research Decision 2.11-3).
- Phase 3 also owns the Settings copy rule for these screens (owner:
  minimal professional English, no extra labels/explanations) and the
  AI-access section is **not** part of this handoff (MCP permissions are
  Phase 7).
