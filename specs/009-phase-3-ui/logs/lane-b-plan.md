# Lane B — Phase A implementation plan (3.3 + 3.4)

**Lane**: B — stories 3.3 (Details, notifications, progress) + 3.4 (Queue system)
**Tasks**: T025–T039 (15 tasks, 6 chunks in dependency order)
**Status**: Phase A prep complete — READ-ONLY. No production or test code written.
The tree is untouched for the Phase 2 gate's final re-run.

## 0. Scope (exactly — nothing else)

| Story | Tasks | Tests | Implementation |
|---|---|---|---|
| 3.3.1 Detail screen | T025 | `DownloadDetailTest.kt` | T026 `DownloadDetailScreen.kt`, T027 `SegmentMap.kt` |
| 3.3.2 Notifications | T028 | `DownloadNotificationsTest.kt` | T029 `DownloadNotifications.kt`, T030 banner in `DownloadsListScreen.kt` |
| 3.3.3 Permission + throttling | T031 | `DownloadNotificationsTest.kt` (append) | T032 list-screen append + tick wiring |
| 3.4.1 Main/Sync queues | T033 | `QueueHarnessTest.kt` | T034 `QueuePromotion.kt` + `EngineImpl.kt` wiring, T035 `QueueScreen.kt` |
| 3.4.2 Custom queues + order | T036 | `QueueTest.kt` | T037 `QueueScreen.kt` (append) + `QueueRepository.kt` (append) |
| 3.4.3 Failed-item retry | T038 | `QueueHarnessTest.kt` (append) | T039 `EngineImpl.kt` (queue-level retry path) |

Out of scope (other lanes): lane A owns Setup + Foundational (T001–T011) + 3.1 + 3.2
(T012–T024); lane C owns 3.5 onwards (T040+). I touch no other story's files.

## 1. Verified base facts (read from the tree 2026-11-27, Phase A)

These are the facts the chunks build on — no guessing, each with its anchor:

1. **Lane A foundations do NOT exist yet.** `feature-downloads/` holds only the
   `DownloadsFeature.kt` placeholder; there is no `DownloadCommands` anywhere;
   Room is still schema v3 (no `MIGRATION_3_4`, no `queues`/`categories` tables,
   no `QueueRepository.kt`). Phase B for this lane starts only after lane A's
   T004–T011 compile green (see §2).
2. **Detail data already flows.** `DownloadEvent.Progress` carries `segmentCount`
   + `segmentRanges` (`DownloadEngine.kt:111-112`); `EngineImpl` updates them
   from the supervisor's Room segments (`EngineImpl.kt:837-844`) and emits them
   in `Progress` (`:864`). `DownloadSummary` has `id, fileName, status,
   downloadedBytes, totalBytes` (`DownloadEngine.kt:144-150`) — **no speed
   field**: the detail screen reads live speed from `engine.observe(id)`
   (`Progress` carries `bps`), and the row from the repository. ETA is computed
   only when `totalBytes != null && bps > 0`; unknown length shows bytes only
   (FR-3.3-01).
3. **Notification channel already exists, LOW.** `neodm_downloads` is created in
   `DownloadService.kt:96-101` with `IMPORTANCE_LOW`; FGS uses notification id 1
   (`:114`), UIDT uses id 2 (`UidtProgressNotifier.kt:52`). T029 creates **no new
   channel** (contracts §3.2) and must never use ids 1 or 2.
4. **The tier tick knob already exists.** `DeviceProfile.progressTickIntervalMs`
   is LOW 1000 / MID 500 / HIGH 250 ms (`DeviceProfile.kt`). T032 **consumes**
   it; it does not add a knob. Warning: the 3000/2000/1000 ms values in the
   same file are the **checkpoint** intervals — never use them as the UI tick.
5. **No queue dispatcher exists.** `EngineImpl.ready()` starts due QUEUED retry
   rows (`nextRetryAt <= now`, `:1127-1128`) and `startWorker` launches if no
   handle exists (`:1680-1695`); nothing today enforces a per-queue file cap.
   `DownloadDao` has **no queue query** (`getByStatus` orders by `createdAt ASC`
   only, no `priority`, no `queueId` filter). `DownloadEntity` already has
   `priority` (default 0), `queueId`, `categoryId` (`DownloadEntity.kt:79-83`).
6. **The 2.4 queue-retry mechanism already exists.** `EngineImpl.kt:4224-4255`:
   episode exhaustion with `queueRetryCount < 3` re-queues QUEUED +
   `nextRetryAt = now + 30 s` + `queueRetryCount + 1`; at 3 it rests FAILED
   with the reason. T039 is wiring + verification, not a new mechanism (§5).
7. **`parallelFiles` is a knob with no enforcement.** `DeviceProfile.parallelFiles`
   is LOW 2 / MID 3 / HIGH 4, asserted only by `DeviceProfileTest` — nothing
   enforces it as a file cap today. See the cap decision in §4.
8. **Harness-test patterns to follow.** `EngineTestKit` (`core-engine/.../EngineTestKit.kt`)
   with `InMemoryRepository`, `FakeHarness` / real harness via env vars;
   `RetryHarnessTest` / `HostLimitsHarnessTest` are the models for
   `QueueHarnessTest`. `RecoveryTest` is the model for the restart leg (below).

## 2. Dependencies on lane A (Phase B entry conditions)

Phase B chunks start only when the named foundation compiles green. I write
against the **spec contracts** for that base, not against code that does not
exist yet:

| Chunk | Needs from lane A | Why |
|---|---|---|
| 1 (3.3.1) | T004 typed nav (detail(id) route), T006 `DownloadCommands` | Detail navigation + detail actions (pause/resume/cancel) go through commands |
| 2 (3.3.2) | T006 `DownloadCommands` | Notification Pause/Cancel actions act through commands (contracts §3.3) |
| 3 (3.3.3) | T020 `DownloadsListScreen.kt` exists, MainActivity launcher (T005/T066 area) | T032 appends to the list screen; the permission launcher lives in the single activity |
| 4 (3.4.1) | T007 migration v4 (`queues` table + Main/Sync seeds), T009 `QueueRepository.kt`, T006 (Start/Stop), T004 (queues route) | Promotion reads the queue row + seeds; screen Start/Stop go through commands |
| 5 (3.4.2) | T009 `QueueRepository.kt`, T035 `QueueScreen.kt` | T037 appends CRUD/reorder/delete to both |
| 6 (3.4.3) | T034 (promotion wiring) | The retry path must trigger promotion so the next item starts at once |

If a foundation is late, the dependent chunk waits — it does not build on a
guess of the foundation's API. The contracts (§3, §4, §8.2) are the interface
until the code lands.

## 3. Chunk plan (dependency order — tests first, then implementation)

### Chunk 1 — 3.3.1 Detail screen (T025 → T026, T027)

- **T025** — NEW `feature-downloads/src/test/.../downloads/DownloadDetailTest.kt`
  (Robolectric UI, Decision 3.0-3): fake engine emitting `Progress` with 8
  `segmentRanges` → 8 live segments shown; unknown `totalBytes` → bytes only,
  no percentage anywhere on screen; PAUSED row → PAUSED + durable offset.
  Fake `DownloadCommands` for the action buttons.
- **T026** — NEW `feature-downloads/.../ui/DownloadDetailScreen.kt` + ViewModel:
  observes `engine.observe(id)` (live speed, `segmentRanges`) + repository row
  (status, durable offset, host derived from URL, `expectedHash`, `actualHash`
  once verified). Statuses verbatim from the engine (contracts §3.1, FR-3.3-03).
  Tokens: card 28dp, mono numbers, `pri` for active segments, `ok` for Done.
  All copy in `strings.xml`, professional English only.
- **T027** — NEW `feature-downloads/.../ui/SegmentMap.kt`: 8-segment bars +
  per-segment ranges, drawn **only while the detail screen is visible** —
  never instantiated by list rows (FR-3.3-02). Reuse the debug screen's
  8-segment bar rendering pattern (`DebugDownloadScreen.kt`, selected-download
  readout), adapted to tokens — do not invent a new bar.
- **Compile check**: `:feature-downloads:compileDebugKotlin :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugKotlin`.

### Chunk 2 — 3.3.2 Notifications (T028 → T029, T030)

- **T028** — NEW `app/src/test/.../notifications/DownloadNotificationsTest.kt`
  (Robolectric + `ShadowNotificationManager`, fake `DownloadCommands`):
  3 running downloads → 1 combined + 3 per-download on `neodm_downloads`;
  Pause/Cancel act through commands with ack ≤ 100 ms (fake-command timestamp
  assertion); tap deep-links to detail(id).
- **T029** — NEW `app/src/main/.../notifications/DownloadNotifications.kt`:
  combined + per-download notifications on the **existing** channel
  (contracts §3.2). Notification-id allocation (fixed — never 1 or 2):
  combined = **100**; per-download = **10_000 + stable per-download slot**
  from an in-memory `Map<Long, Int>` owned by the notifier (ids are process
  state, never persisted; a restart re-allocates — the shade is rebuilt from
  `observeAll()` anyway). Actions go through `DownloadCommands` via a
  `BroadcastReceiver` (manifest entry) that calls the command and updates the
  notification at once (≤ 100 ms ack, contracts §3.3). Tap → deep link to
  detail(id) via the T004 route. Cancel in T029 cancels **only its own ids**
  — never id 1 (FGS) or 2 (UIDT). `VISIBILITY_PRIVATE` default is lane C's
  3.13.3 work; T029 does not set lock-screen visibility.
- **T030** — APPEND to `DownloadsListScreen.kt` (lane A T020 — runs **after**
  T020): one light "notifications off" banner + settings link, shown only
  when `POST_NOTIFICATIONS` is denied (FR-3.3-08). Settings link fires
  `ACTION_APPLICATION_DETAILS_SETTINGS`. No extra copy.
- **Compile check**: `:app:compileDebugKotlin :app:compileDebugUnitTestKotlin :feature-downloads:compileDebugKotlin`.

### Chunk 3 — 3.3.3 Permission + throttling (T031 → T032)

- **T031** — APPEND to `DownloadNotificationsTest.kt`: permission asked once
  in context at first download (fake permission state); deny → download still
  completes + banner shows; progress emissions obey the tier tick
  (LOW ≤ 1 Hz / MID ≤ 2 Hz / HIGH ≤ 4 Hz) under a fake clock.
- **T032** — APPEND to `DownloadsListScreen.kt` + tick wiring:
  (a) in-context `POST_NOTIFICATIONS` request at first download only — the
  `ActivityResultLauncher` lives in `MainActivity` (single activity;
  coordinate with lane A — do not register a second launcher elsewhere);
  denial never stops a download (FR-3.3-07/08);
  (b) tier-ticked progress pipeline: the list ViewModel collects
  `observeAll()` and applies `.sample(progressTickIntervalMs)` from the
  current `DeviceProfile` (knob already exists — §1.4), conflated `StateFlow`.
  The UI never reads the DB per frame and never blocks the engine
  (contracts §3.5).
- **Compile check**: `:app:compileDebugKotlin :app:compileDebugUnitTestKotlin :feature-downloads:compileDebugKotlin`.

### Chunk 4 — 3.4.1 Main/Sync queues (T033 → T034, T035)

- **T033** — NEW `core-engine/src/test/.../engine/QueueHarnessTest.kt`
  (follows `RetryHarnessTest` / `HostLimitsHarnessTest`): Main drops finished
  items, Sync keeps them; 10 items at concurrency 4 never exceed 4 RUNNING
  (sampled); kill leg = **engine restart over the same Room DB** (the
  `RecoveryTest` pattern) — `InMemoryRepository` does not survive a restart,
  so the kill leg must NOT use the kit's in-memory repository. Real-harness
  legs need `NEODM_HARNESS_BASE_URL` + 64 MiB file (quickstart §3.2).
- **T034** — NEW `core-engine/.../engine/QueuePromotion.kt` + wiring in
  `EngineImpl.kt` + NEW DAO query in `core-data/.../data/DownloadDao.kt` +
  repository passthrough:
  - `QueuePromotion.nextToStart(queuedOrdered, runningCount, effectiveCap): List<Long>`
    — pure function, unit-testable without the engine.
  - DAO: `SELECT * FROM downloads WHERE status = 'QUEUED' AND queueId = :queueId
    ORDER BY priority DESC, createdAt ASC` (the FR-3.4-03 query; does not exist
    today — §1.5) + a `countRunningByQueue(queueId)` query.
  - Promotion decision (which ids) is computed in **one Room transaction**
    (read queue row + running count + ordered QUEUED list); `startWorker` calls
    happen after (idempotent via `putIfAbsent`). Contracts §4.2: counting
    RUNNING rows after the fact is not enforcement.
  - **Effective cap decision (recorded, confirm at implement time against
    contracts §4.2 + SC-3.4.1): `min(queue.maxConcurrent, deviceProfile.parallelFiles)`.**
    Both caps exist and the tier knob is documented as a queue cap; the min is
    the consistent reading. Consequence: the SC-3.4.1 "exactly 4 run" leg runs
    on a **HIGH-tier kit profile** (`parallelFiles` 4) or a kit profile with
    `parallelFiles >= 4` — on MID (3) the tier cap binds below the queue
    default and the UI shows the effective cap, not 4.
  - **Promotion triggers** (explicit calls, never a hot collector on
    `observeAll()` — it fires per progress emit): item completes / fails /
    is cancelled; a row is enqueued / resumed; a queue's cap changes;
    `ready()` at engine start. Each trigger calls `promoteAllQueues()` (or
    the affected queue only).
- **T035** — NEW `feature-downloads/.../ui/QueueScreen.kt` + ViewModel: Main /
  Sync rows, concurrency display (effective cap shown when the tier binds),
  per-queue Start/Stop via `DownloadCommands.startQueue/stopQueue` (T006).
  Reads queues via `QueueRepository` (T009) + per-queue counts (DAO count
  query from T034, not a full-table load).
- **Compile check**: `:core-engine:compileDebugKotlin :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugKotlin :feature-downloads:compileDebugKotlin :feature-downloads:compileDebugUnitTestKotlin`.

### Chunk 5 — 3.4.2 Custom queues + order (T036 → T037)

- **T036** — NEW `feature-downloads/src/test/.../downloads/QueueTest.kt`
  (real Room in-memory DB + `QueueRepository`): custom queue create/rename/
  delete; list order respected at promotion (via T034's query); deleting a
  queue moves its items to Main without deleting downloads or files (SC-3.4.2).
- **T037** — APPEND to `QueueScreen.kt` + APPEND to `QueueRepository.kt`
  (T009 — runs **after** T009): create / rename / delete + drag-reorder +
  safe delete (items → Main in **one transaction**, contracts §4.3,
  repository-enforced — a delete that orphans a row is a violation).
  Reorder writes `priority` values derived from list position in one
  transaction.
  - **Shared-column flag (coordinate with lane C before either lands):**
    `downloads.priority` is also written by 3.14.1 per-download priority
    (lane C, T095). Proposed scheme — High = +100, Normal = 0, Low = −100;
    drag reorder re-normalizes the queue's priorities in one transaction
    preserving relative order. If lane C disagrees, the scheme is settled
    between the two lanes before T037 or T095 lands — neither lane invents
    its own scheme silently.
- **Compile check**: `:feature-downloads:compileDebugKotlin :feature-downloads:compileDebugUnitTestKotlin :core-data:compileDebugKotlin`.

### Chunk 6 — 3.4.3 Failed-item retry (T038 → T039)

- **T038** — APPEND to `QueueHarnessTest.kt`: a 404 item first in a 3-item
  queue lets the other two run first; the failed item retries after ≥ 30 s;
  after 3 retries it rests FAILED (SC-3.4.3). Real-harness legs per
  quickstart §3.2.
- **T039** — `EngineImpl.kt` queue-level retry path. The 2.4 mechanism already
  exists (`:4224-4255` — re-queue QUEUED + `nextRetryAt = now + 30 s` +
  `queueRetryCount + 1`; FAILED after 3). This task is:
  1. Verify the 2.4 path fires in the queue context (the re-queued row is a
     queue member; the next item starts at once via the T034 promotion
     trigger — the failure path must call promotion).
  2. Promotion (T034) skips rows with a future `nextRetryAt` (the
     `ready()` rule at `:1127-1128` must be replicated in the new promotion
     code — a future-`nextRetryAt` row is never promotable).
  3. **"Queue end" reading (recorded):** the 30 s `nextRetryAt` + the due-only
     promotion rule implements "re-queued at the queue end" for the SC: the
     other items start at once, the failed item cannot promote for 30 s.
     No new sort key and no `priority` clobbering — a strict-last rule under
     a saturated queue is **not in the SC** and is not built. If the combined
     gate wants strict-last under saturation, that is a spec gap to raise,
     not a silent schema change (a sort key would have to go into lane A's
     v4 migration before it lands).
- **Compile check**: `:core-engine:compileDebugKotlin :core-engine:compileDebugUnitTestKotlin`.

### Lane-end

- `assembleDebug` once after chunk 6 (full command per quickstart §2).
- Check off T025–T039 in `tasks.md` only after their chunk's compile is green.
- No test suite is executed in this lane (owner workflow: compile checks only;
  tests run once in the combined Phase 3 gate).

## 4. Shared-file coordination (for the parent — sequencing across lanes)

| File | Who touches it | Order |
|---|---|---|
| `EngineImpl.kt` | Lane B T034, T039; lane C T044 (3.5.2 data cap) | **Mine first** (3.4 before 3.5, per dependency order); lane C appends after my chunks compile |
| `DownloadsListScreen.kt` | Lane A creates (T020); lane B appends (T030, T032); lane C appends (T061 bulk actions) | T020 → T030/T032 → T061 |
| `QueueRepository.kt` | Lane A creates (T009); lane B appends (T037) | T009 → T037 |
| `MainActivity.kt` | Lane A (T005 nav, T066 first-run gate); lane B T032 (permission launcher) | Launcher registration coordinated with lane A — one launcher, owned by MainActivity |
| `DownloadDao.kt` / `DownloadRepository.kt` | Lane B adds the queue query (T034) | No lane-A conflict (migration only); note the addition for the gate inventory |
| `DeviceProfile.kt` | Lane B T032 consumes the tick knob only | No production change expected — if the knob is missing at implement time, that is a base defect to report, not a silent addition |

## 5. Compile commands (quickstart §2 — per chunk, sandbox recipe)

```bash
~/workspace/project-neo/sandbox/refresh-truststore.sh
~/workspace/project-neo/sandbox/run-build.sh <chunk modules>:compileDebugKotlin <chunk modules>:compileDebugUnitTestKotlin
# lane end:
~/workspace/project-neo/sandbox/run-build.sh :feature-downloads:compileDebugKotlin :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :automation:compileDebugKotlin :automation:compileDebugUnitTestKotlin :core-engine:compileDebugKotlin :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin assembleDebug
```

Read `~/AGENTS.md` for the `run-build.sh` quoting trap before the first run.
Logs per chunk in `specs/009-phase-3-ui/logs/compile-3-b-<n>.md`, never `/tmp`.
No schema JSON is regenerated in this lane (T034 adds a DAO query only, no
entity change) — if the T039 sort-key question ever reopens, it is a T007
migration decision, flagged in §3 chunk 6, not done here.

## 6. Gaps / risks for the combined gate (not hidden)

- **SC-3.4.1 "exactly 4 run" is tier-sensitive** (§3 chunk 4): the leg must run
  on HIGH tier (or a kit profile with `parallelFiles >= 4`); on MID the tier
  cap (3) binds. If the gate runs it on MID, it fails for the wrong reason.
- **T039 strict-last under saturation is out of scope** (§3 chunk 6): the SC
  only proves the 3-item case; a saturated-queue strict-last rule would need
  a sort key in the v4 migration.
- **T037/T095 shared `priority` column** (§3 chunk 5): the value scheme must
  be agreed with lane C before either lands.
- **On-device rows (open, never claimed from the sandbox):** notification
  shade behaviour + Pause/Cancel latency on a real device (3.3.2); tier-tick
  jank measurement on the reference device (3.3.3, SC-3.3.3 5% budget);
  literal kill -9 mid-queue (the test simulates it as engine restart over the
  same Room DB — the literal kill stays an on-device row, owner tests it).
- **T030/T032/T061 all append to `DownloadsListScreen.kt`** — the file is a
  merge point; each append is a separate chunk, never concurrent edits.

## 7. Phase A statement

No production or test file was written or edited in Phase A. The only write
is this plan file. The tree is clean for the Phase 2 gate's final re-run.
Waiting for GO.
