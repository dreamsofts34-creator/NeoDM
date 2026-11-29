# Quickstart: Phase 2.4 — Retry + Backoff + Link Expiry

**Feature**: `007-phase-2-4-retry-backoff-link-expiry` | **Date**: 2026-11-27
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`
**Data model**: `data-model.md` | **Contract**: `contracts/retry-backoff-link-expiry.md`

How to prove the feature works end-to-end. No implementation code
here — that belongs in `tasks.md` and the implementation phase.

## Prerequisites

- The sandbox recipe (proven 2026-11-26): every JVM needs
  `-Djava.net.preferIPv4Stack=true` (carried by
  `JAVA_TOOL_OPTIONS`); refresh the truststore before every build
  (`~/workspace/project-neo/sandbox/refresh-truststore.sh`); stop the
  host Gradle daemon first (`./gradlew --stop`) if the daemon lock
  blocks.
- Builds/tests run with
  `~/workspace/project-neo/sandbox/run-build.sh [task...]`
  (syncs a fresh project copy, runs `./gradlew <task> --no-daemon
  --console=plain` inside the sandbox; status in
  `~/workspace/project-neo/sandbox/STATUS.md`).
- **Never push to GitHub and never run CI** — owner rule: all phases
  (0–9) complete locally first.

## 1. Unit tests (fast, no harness)

```sh
./sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest
```

Expected: all green, including the new suites — evidence
classification (all five outcomes + tie-break), `HostWaitRegistry`
(record/max/gate), `DownloadStateMachine` (`REFRESHING_LINK`
transitions), `Recovery` (`REFRESHING_LINK` clamp + re-entry),
Room migration 1→2 (a v1 database opens as v2 with
`queueRetryCount = 0` on every pre-existing row).

## 2. Harness scenarios (the proof)

Run the `:core-engine` harness tests
(`EngineHarnessTest` / a new `RetryHarnessTest`) against the
sandbox harness server. Delays are recorded by `EngineTestKit`,
never waited — timing assertions read `kit.delays` and the harness
`RequestLog`, not wall time.

| Scenario (harness) | What to assert |
|---|---|
| `rate-limited-429` (default `Retry-After: 5`) | Segment retries after ≥5 s, healthy workers continue, hash matches. |
| `rate-limited-429` with `--retry-after 600` | Wait capped at 300 s (assert from recorded delays). |
| `unavailable-503` | Same shape as 429. |
| `dropped-connection` / `reset-connection` | Retryable failure retries from the durable offset; zero bytes re-requested beyond the 2.3 checkpoint bound; hash matches. |
| Stall (injectable threshold, 2 s in tests) | Stalled worker's connection dropped, segment re-queued from durable offset, stall counts as one retry attempt, healthy workers keep running. |
| Never-retry 404 (FR-015, T056) | No retry episode is started; the download fails only after its siblings finish their in-flight attempts (`awaitAll` — no fail-fast), with the recorded reason. |
| Pause during backoff (FR-019, T057) | Pause cancels in-flight backoff, download goes PAUSED, interrupted episode's `retryCount` discarded; resume starts a fresh episode. |
| Re-split during backoff (FR-018, T058) | Backoff segment is never a steal candidate; split thief inherits victim's attempt count; split never resets a retry budget. |
| Single-stream (STREAM) retry (FR-016, T059) | Single-stream failure retries from durable offset after re-probe under the same FR-001 backoff; expired single-stream link follows the same `REFRESHING_LINK` flow. |
| `connection-limit` (limit 2, 4-segment download) | No failure, no retry attempt consumed, `HostLimitEvidence` emitted, download completes with matching hash, never more than 2 concurrent connections after the signal. |
| `forbidden-first-request` *(new hook)* | Download enters `REFRESHING_LINK`, not a retry loop. |
| `forbidden-all-connections` *(new hook)* | Same refresh path, not a host-limit event. |
| `signed-url-expiry` (short `--signed-url-ttl`) + test-double refresher returning a matching fresh URL | Enters `REFRESHING_LINK`, `LinkExpired` event carries referrer/file/size/ETag, resumes from durable offset, zero bytes re-downloaded, hash matches. |
| Same, while one download waits in `REFRESHING_LINK` (FR-012, T035) | Another queued download starts — the waiting download holds no queue run slot. |
| Same, refresher returning a mismatching URL | Restarts from zero, no splicing, hash matches the new file. |
| Same, refresher returning null / no implementor | FAILED with clear `LINK_EXPIRED`, no retry loop. |
| `queueRetryCount` restart survival (FR-011/FR-014, T042 — harness test) | Kill and restart the engine against the same Room database: the persisted `queueRetryCount` survives, so a crash cannot reset the 3-re-try bound. |
| Server failing every request with 503 for a window, then recovering | Episode exhausts → re-queued at end with `nextRetryAt` ≥30 s out, a fresh download enqueued during the wait starts immediately, re-try (fresh episode) completes, hash matches. Cap-based "other queued downloads run first" is a Phase 3.4 row and is NOT asserted here. |
| Server never recovering | FAILED after exactly 3 queue-level re-tries (FAILED on the 4th episode exhaustion), never cycles beyond. |
| 429 + `Retry-After: 10` to one worker while siblings run | No request to that host before 10 s elapse (prove from the request log, all downloads to that host), retry after the interval, hash matches. |
| SC-006 cross-cutting check (every scenario in this table) | No data loss, no tight retry loop (every retry preceded by its delay, visible in the request log), no status shown that the engine did not report, final hash matches wherever the download completes. |

## 3. Negative check (SC-008)

```sh
grep -rn "WebView" core-engine/src/main core-data/src/main app/src/main --include='*.kt' || echo "no WebView"
grep -rn "linkRefresher?." core-engine/src/main --include='*.kt'
```

Expected: no `WebView` anywhere; exactly one refresh call site
(the supervisor-level refresh flow in `EngineImpl`). Record the
grep output in `proof.md`.

## 4. Assemble

```sh
./sandbox/run-build.sh assembleDebug
```

Expected: green. Delta testing only — run the suites named above,
not unchanged suites.

## 5. Open on-device rows (not provable here)

- Notification tap → referrer page in the in-app browser.
- Literal expired-link flow on a real device.
- `POST_NOTIFICATIONS` denied behaviour.

These stay open for Phase 4.4 / the owner's device test after the
full plan is built. Do not mark them passed from harness evidence.
