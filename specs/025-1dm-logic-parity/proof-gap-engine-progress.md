# Proof — P0 engine fix: progress events stall the download itself

Spec 025 gap-fix lane, 2026-12-03 (05:22 PKT). Tree `~/workspace/project-neo`.
No push to GitHub, no CI run, no SSH/VPS (per task scope).

## Root cause (verified in code before fixing)

The engine's single event bus was a plain SUSPEND-overflow flow:

```kotlin
// EngineImpl.kt:1101 (pre-fix)
private val events = MutableSharedFlow<Pair<Long, DownloadEvent>>(extraBufferCapacity = 256)
```

Every Progress emit in the engine funnels through one choke point,
`EngineImpl.emit(id, event)` (pre-fix `:7231–7241`, `events.emit(id to event)` at `:7241`):

- **Segment path** — `DownloadProgress.maybeEmit` (`EngineImpl.kt:1043–1062`, emit at `:1057`),
  called per read chunk from the segment worker loop (`:4547`), **while holding
  `DownloadProgress.mutex`** (`tryLock()` at `:1049`, emit inside the lock).
- **Single-stream path** — emit at `:6286`, inside the read loop, no mutex.
- **Playlist path** — `PlaylistDownloader.PlaylistProgress.addBytes`
  (`PlaylistDownloader.kt:805–825`) → `host.emit(...)` → `EngineImpl.emit`
  (`EngineImpl.kt:2921–2922`).

With a **live, slow** consumer the 256-event buffer fills and the next `emit`
suspends indefinitely: the segment worker's segment never advances and every
other worker's `maybeEmit` fails `tryLock()` (live rate + 8-segment bar freeze,
download can never complete); the single-stream transfer stalls outright.
The UI aggregate % still moves via Room checkpoints, masking the stall.
`fullSpeedWhenAway` is innocent (not touched): the limiter's bypass path was
already verified and the away window is only when the stall is noticed.

### Measured correction to the audit's mechanism

The audit said the stall happens with **no** consumer (detail screen closed).
Standalone probes on kotlinx-coroutines **1.11.0** (the project's version,
`gradle/libs.versions.toml:20`) prove that half wrong:

- **Probe A — no collector, 300 emits into a 256-event SUSPEND bus: all 300
  complete.** A replay=0 `SharedFlow` drops unconsumed values; `emit` never
  suspends with zero collectors.
- **Probe C — slow collector (500 ms/event), same 300 emits: `emit` SUSPENDS
  (8 s timeout).** The stall is real, but it needs a live slow collector.
- **Probe D — `DROP_OLDEST` + `tryEmit`, slow collector: all 300 complete
  instantly.** The fix mechanism works at the flow level.

In production the collectors are the detail screen (`MainActivity.kt:1153`,
`engine.observe(detailId)`, while open) and the two notifiers
(`LinkExpiredNotifier.kt:69`, `CaptivePortalNotifier.kt:71`,
`engine.observe(summary.id)`). A stalled/overloaded one of those is what parks
the worker. The fix removes the stall for every consumer speed, including none.
Probe sources were run standalone from `/tmp/flowprobe` (not committed);
the JUnit probe file was deleted after use.

## Fix (all three paths, one choke point)

`core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` only:

1. **Flow definition** (`:1123–1126`): `onBufferOverflow = BufferOverflow.DROP_OLDEST`
   — `emit` never suspends; the stalest event is dropped instead.
   Import: `kotlinx.coroutines.channels.BufferOverflow` (`:73`).
2. **`emit()`** (`:7255–7282`): `Progress` events use `events.tryEmit(...)`
   (`:7274`) — provably non-suspending even if the flow config ever changes.
   The worker-handle fields (`lastBytesPerSecond`, `lastPerPartPercents`) are
   already updated before the emit (`:7238–7241` in the new numbering), so a
   dropped event loses nothing the UI cannot re-derive. Non-Progress events
   keep the suspending `emit` (`:7281`) — under `DROP_OLDEST` it never
   suspends either, but still delivers to an active collector first when the
   buffer has room. Progress is lossy by nature; state events are rare and the
   detail screen re-syncs from Room on subscribe.

No other engine area touched: no `HeaderProfiles`, `EnqueueRequest`,
`sourceType`, no limiter change, none of the crash-lane-owned files.

## Regression tests (new, `EngineHarnessTest.kt`)

Five new tests (helpers `overflowKit` + `runWithSlowConsumer` +
`assertProgressMonotonic`, `:916–1160`). Design note: the emit rate is bounded
by the READ rate (at most one emit per chunk), so a throttled download does NOT
overflow — one slow worker reads ~8 chunks/s and emits ~50 events total (a
2 ms-tick throttled run passed even pre-fix, measured 2026-12-03). The tests
force overflow deterministically with a FAST download, 0 ms progress tick and
LOW-tier 32 KiB read buffers, so every chunk read emits: 64 MiB / 32 KiB =
2048 emits (8x the bus) segmented, 16 MiB / 32 KiB = 512 single-stream.
Re-splitting is off (a parked victim cannot be rescued by a thief) and the
stall watchdog is set to 300 s, past every timeout (it cannot mask the stall).

| Test | Pre-fix | Post-fix |
|---|---|---|
| `segmented download completes with a slow progress consumer - the engine never blocks on delivery` (64 MiB range-ok, 500 ms/event collector) | **FAIL** — `TimeoutCancellationException` at 120 s | PASS (3.1 s) |
| `single-stream download completes with a slow progress consumer - the engine never blocks on delivery` (16 MiB no-range, 500 ms/event collector) | **FAIL** — `TimeoutCancellationException` at 60 s | PASS (0.5 s) |
| `segmented download completes with no progress consumer - overflowing the event bus never stalls workers` | PASS (passes pre- and post-fix — nothing blocks with no collector; kept as a guard) | PASS (1.2 s) |
| `single-stream download completes with no progress consumer - overflowing the event bus never stalls the read loop` | PASS (same guard) | PASS (0.5 s) |
| `progress still reaches a consumer while the event bus overflows` (fast collector: non-empty, monotonic, final emission = whole file) | PASS | PASS (1.4 s) |

The slow-consumer tests are the discriminating ones: pre-fix the worker
advances one 32 KiB chunk per 500 ms collector tick, so its ~14 MiB segment
remainder needs ~220 s (segment) / ~8 MiB in ~128 s (single-stream) and
`withTimeout` fires. No test was weakened, deleted, or skipped.

## Per-run test counts (JUnit XML parsed with ElementTree, never regex)

All runs: `:core-engine:testDebugUnitTest`, shared daemon
`-Dorg.gradle.jvmargs="-Xmx2048m" -Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`, XML freshness verified
by mtime after each run.

| Run | Log | Result |
|---|---|---|
| run1 — first attempt, 1 new test (old throttled design) | `/tmp/gap-progress-run1.log` | **Infra fail, no tests ran**: Gradle journal-lock timeout (another lane's daemon held `~/.gradle/caches/journal-1`; owner PID 1757) |
| run2 — retry, same test | `/tmp/gap-progress-run2.log` | **Compile fail**: `BufferOverflow` imported from `kotlinx.coroutines.flow` (it lives in `kotlinx.coroutines.channels`); fixed import |
| run3 — 1 test, throttled design, WITH fix | `/tmp/gap-progress-run3.log` | BUILD SUCCESSFUL — XML: **1 test, 0 failures, 0 errors, 0 skipped, 5.675 s** |
| pre-fix check 1 — same test, fix reverted | `/tmp/gap-progress-prefixed.log` | BUILD SUCCESSFUL — XML: **1 test, 0 failures, 6.546 s** — the throttled design did NOT reproduce the stall (too few emits: slow reads ≈ 8/s). Design reworked, not the fix. |
| negctl3 — 3 tests (new overflow design), fix reverted | `/tmp/gap-progress-negctl3.log` | BUILD SUCCESSFUL — XML: **3 tests, 0 failures, 10.02 s** — all pass pre-fix, proving the no-consumer case never stalls (led to Probe A/C/D above) |
| negctl4 — 2 slow-consumer tests, fix reverted | `/tmp/gap-progress-negctl4.log` | **Infra fail, no tests ran**: journal-lock timeout again (owner PID 5055) |
| negctl5 — 2 slow-consumer tests, fix reverted | `/tmp/gap-progress-negctl5.log` | BUILD FAILED (test failures, as designed) — XML: **2 tests, 2 failures, 0 errors, 0 skipped, 181.342 s** — segment `TimeoutCancellationException` at 121.131 s, single-stream at 60.206 s |
| **final — all 5 new tests, fix applied** | `/tmp/gap-progress-final.log` | **BUILD SUCCESSFUL in 1m 7s — XML (mtime 2026-12-03 00:22:43 UTC): 5 tests, 0 failures, 0 errors, 0 skipped, 6.716 s** |

Notes on the runs: two attempts failed on the shared-Gradle journal lock while
5 gap lanes built concurrently; each was retried after the owning daemon exited
(per the shared-daemon rule: same 2048 m heap + same tmpdir, wait + retry).
One runtime restart wiped `/tmp` (including the first fix backup); the fix was
re-applied by hand and re-verified by grep + the final green run. No test in
any other class was run (delta testing: only what changed/new).

## Files changed

- `core-engine/src/main/java/com/dreamsofts/neodm/engine/EngineImpl.kt` —
  flow definition + `emit()` (+ 1 import). No other production file touched.
- `core-engine/src/test/java/com/dreamsofts/neodm/engine/EngineHarnessTest.kt` —
  5 new tests + 3 private helpers. No existing test touched.
- `specs/025-1dm-logic-parity/1dm-parity.md` — new §26 row (progress events
  never stall a worker), marked `done — 2026-12-03`; §26 count 17 → 18,
  total 538 → 539.
- This proof file: `specs/025-1dm-logic-parity/proof-gap-engine-progress.md`.

## Open / follow-up for the parent

- The audit's "detail screen closed → stall in 1–4 min" story is inaccurate as
  stated (Probe A): with zero collectors nothing stalls. The real trigger is a
  live slow collector (detail screen open but overloaded, or a notifier
  collecting the row). If the coordinator's audit text says "no consumer",
  that sentence should be corrected to "slow consumer" — the fix covers both
  either way.
- The 2 ms-tick throttled regression design was tried, measured, and discarded
  (too few emits); the final 0 ms-tick + LOW-tier design is what the tests use.
- Not verified here (out of scope): phone behaviour, CI, playlist-path
  end-to-end (it shares the fixed `emit()` choke point; covered by unit
  reasoning + the shared-path fix, not by a dedicated playlist test).
