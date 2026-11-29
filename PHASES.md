# NeoDM — Phases (working tracker)

The plan is final: `docs/plan.md` Rev 3 (2026-11-25), 10 phases (0–9) with
micro-phases, each with deliverables + done/verification. This file is the
working tracker — one line per phase, status only. Detail lives in `plan.md`;
do not duplicate it here.

Release train: **Alpha** (after Phase 2 + 3) → **v1.0** → **v1.1** → **v1.2**
→ **v2** (torrent, Phase 9).

| Phase | What | Size | Status | Pipeline launch |
|---|---|---|---|---|
| 0 | Foundation, harness, Play clock | M | **DONE (local)** — 0.3 scaffold + 0.4 harness code written; **fully green locally 2026-11-26** (`:harness:test` 52/52, lint 0 errors, unit 25/25, verified from JUnit XML); GitHub push + CI only after ALL phases complete locally (owner rule); 0.5 Play clock deferred by owner | `project-neo-speckit-pipeline` per micro-phase |
| 1 | Engine vertical slice + health skeleton (1.6) | L | **DONE (local)** — T058 gate green 2026-11-26: **192 tests, 0 failures**, lint 0 errors; proof at `specs/003-phase-1-engine-vertical-slice/proof.md`; on-device rows (SC-001/SC-002, 1 GiB benchmark) **OPEN** — owner tests on his device after the full plan | `project-neo-speckit-pipeline` (implement timed out twice; closed out by direct verification) |
| 2 | Full engine + background ladder + FTP/proxy/network + self-heal core + low-end foundation | XL | **2.1 DONE (local)** — segment planner + parallel workers, 2026-11-26: **63/63 tasks, 228 tests, 0 failures** (engine 106, data 15, network 32, harness 56, app 19), all 6 assembles green, lint 0 errors / 14 warnings; proof at `specs/004-phase-2-1-segment-planner-parallel-workers/proof.md`; real 128-connection download proven (peak 128 worker threads, hash match); on-device rows (SC-006 reboot, true OS process-kill, LOW-tier cap, 1 GiB benchmark) **OPEN** — owner tests on his device after the full plan. **2.2 DONE (local)** — dynamic re-splitting / work stealing, 2026-11-26: **47/47 tasks, 237 tests, 0 failures** (engine 132, data 20, harness 66, app 19), lint 0 errors / 15 warnings; proof at `specs/005-phase-2-2-dynamic-resplitting/proof.md`; SC-001 measured 2672 ms baseline vs 1723 ms stealing, ratio 0.645 ≤ 0.70; on-device rows (true kill -9 mid-split, LOW-tier cap with stealing, 1 GiB benchmark) **OPEN** — owner tests on his device after the full plan. **2.3 DONE (local)** — crash-safe state + recovery, 2026-11-27: **49/49 tasks, 305 tests, 303 passed, 1 failed, 1 skipped** (engine 166, data 36, runtime 18, app 19, harness 66), all assembles green, lint 0 errors / 15 warnings; proof at `specs/006-phase-2-3-crash-safe-recovery/proof.md`; SC-002 bound measured (re-requested max 3,608,064 ≤ 4,325,376 per segment), SC-008 no-fsync variant fails as required, `quick_check` 1 ms vs 2 s bound; T044 real fix (publish truncated to `totalBytes` — longer `.part` no longer SIZE_MISMATCH); the 1 failure is sc007 checkpoint cost, measured FULL ~13–25% over the 5% bar (2 passes / 8 fails across 10 live runs) — **owner decision, recorded in the proof: measured ~13–25% accepted as the current baseline, phases not blocked on it, 5% bar stays as the Phase 8 hardening target, no checkpoint redesign in Phase 2**; T048 DECIDED 2026-11-27 (option B PAUSED as built — 49/49 tasks, proof §9); on-device rows (literal kill -9 / force-stop, adb reboot + true power-cycle, LOW-tier bound, 1 GiB benchmark) **OPEN** — owner tests on his device after the full plan. **2.4 DONE 2026-11-27** — 59/59 tasks, proof at `specs/007-phase-2-4-retry-backoff-link-expiry/proof.md` (RetryHarnessTest 26/26; 7 resume-area failures settled as an invalid earlier run, not a regression; SC-008 deviation: two refresh call sites via the same injected contract). **2.5–2.13 BUILD DONE 2026-11-27** — 113/113 tasks, all compile gates green (chunks 1–11: setup, 2.5 speed limiter, 2.6 host limits, 2.7 checksum, 2.9 FTP/FTPS, 2.10 proxy, 2.11 network policy, 2.8 execution ladder, 2.12 self-heal, 2.13 low-end, gate readiness); final verification gate CLOSED 2026-11-27: **576 tests, 572 passed, 3 failed, 1 skipped** (proof at `specs/008-phase-2-5-to-2-13-combined/proof.md`; per-SC 18 PASS / 2 PARTIAL / 1 FAIL / 14 NOT RUN) — 3 failures: sc007 (owner-accepted baseline) + 2 SpeedLimiter (re-split 0-bps tick, presence-flip timeout); 14 SCs NOT RUN (Ftp/Proxy/NetworkPolicy/Chaos/ErrorHarness suites never executed in the final gate) — follow-up verification DONE 2026-11-27: **60/65** (FTP 7/7, Proxy 9/9, Error 8/8, Chaos 18/18, NetworkPolicy 8/11, SpeedLimiter 10/12; 7 production fixes; SC tally now 29 PASS / 5 PARTIAL / 1 FAIL / 0 NOT RUN); 5 failures remain — 1 real defect (portal-transfer resume stall, must fix before Alpha), 1 presence-flip KNOWN-OPEN, 3 test-assertion details; **portal diag DONE 2026-11-29 06:11 PKT: stall NOT reproduced (6 probe iterations + 2 full-run legs, portal leg PASSED 2.418 s), mechanism unproven, Lane 6 edit ruled out (66 added lines, 0 removed, resume/park path untouched) — carried as a known intermittent before Alpha;** Phase 3/4 lanes GO 2026-11-27 23:56 PKT (workflow change, owner 2026-11-27 — see "How a phase runs" below) | `project-neo-speckit-pipeline` per micro-phase for 2.1–2.3 (the pattern that worked: analyze gate repaired directly + per-story implement chunks); combined build for 2.4–2.13 |
| 3 | App shell, queues, scheduler, history, post-processing, quick surfaces, power features | XL | **GATE CLOSED 2026-11-28 (not green)** — 112/112 tasks; combined final pass 935 tests: 927 pass, 8 fail, 1 skip; :feature-downloads 84/84 green, :app 93/93 green, lint 0 errors / 174 warnings, assembleDebug green (APK 92.7 MB); real production bug fixed (formatBytes labelled every size one unit too high, 5 files); follow-up 2026-11-28 ~18:08 PKT: forbidden-all-connections flake FIXED (GateProbe, RetryHarnessTest 26/26), sc007 passed by variance — **:core-engine now stands at 2 failures, both known SpeedLimiter items (SC-5.1 PARTIAL, SC-5.4 FAIL)**; proof at `specs/009-phase-3-ui/proof.md` (§9); all 38 Phase 3 SCs sandbox-proven | — |
| 4 | Advanced in-app browser (tabs, web-platform, data, page tools, grabber, sniffer, ad-block) | XL | **GATE CLOSED 2026-11-28 (not green, same combined gate as Phase 3)** — :feature-browser 117/117 green in the final pass; all 15 Phase 4 SCs sandbox-proven; the 4 open items are :core-engine Phase 2 areas, not Phase 4 code; pointer at `specs/010-phase-4-5/logs/combined-gate-pointer.md` | — |
| 5 | Extractor (HLS/DASH, mux, site extractors) | L | **GATE CLOSED 2026-11-29 (not green)** — 93/152 tasks; final pass 1021 tests: 1014 pass, 6 fail, 1 skip; 4 real production bugs fixed in the gate. **FOLLOW-UP DONE 01:23 PKT** — SC-5.5 FIXED. **PROBE DONE 03:35 PKT** — 30 s stall NOT reproduced (real pause leg PASSED 3.463 s); harness `Thread.sleep` proven cause. **HARNESS FIX DONE 04:18 PKT** — enc3 delay now non-blocking (`delayBeforeResponseMs`); full :core-engine 361 tests / 5 fail: pause leg PASSED 3.194 s, short-expiry PASSED, AES PASSED, eight-connections PASSED; SC-5.3 PARTIAL only on playback on-device now. **Portal-transfer resume stall REPRODUCED with fresh evidence** (7 transfer requests, ~48 MiB, then silence — NetworkPolicy portal test, 180 s timeout) — **portal diagnostic DONE 06:11 PKT: stall did NOT reproduce (6 probe iterations + 2 full-run legs, portal leg PASSED 2.418 s), mechanism unproven, Lane 6 edit ruled out — carried as known intermittent before Alpha.** Full :core-engine in the diag's 2b run: 383 tests / 10 fail (6 Lane 6, PlaylistRefresh + RetryHarness timeouts need a confirming re-run, 2 SpeedLimiter known). NiaToggleTest self-trigger (test scans itself) — Lane 6 to fix. Proof at `specs/010-phase-4-5/proof.md` (portal-diag section appended) | — |
| 6 | Smart features (adaptive, rename, duplicates, health-check) | M | **IMPLEMENT DONE (Lane 6, Chunks 0–4, T001–T045)** — Chunk 3 DONE 06:33 PKT (6.2+6.3 + portal-2b 6 test fixes verified); **Chunk 4 DONE 08:09 PKT (T034–T045)** — 6.1 AdaptiveController + 6.4 health check compile GREEN (6.1 gate attempt 5, BUILD SUCCESSFUL 5m 2s, 439 tasks; 6.4 FD tests attempt 2, BUILD SUCCESSFUL 1m 11s). Spec 011 total **74/100**. Lane 6 finished. | — |
| 7 | Tool layer, remote, MCP | L | **CHUNK 6 DONE 06:17 PKT (Lane 7A, T053–T061)** — 7.3 server + 7.2 LAN compile GREEN attempt 9 (BUILD SUCCESSFUL 2m 25s, 424 tasks); `:mcp` module live (MCP SDK 0.16.0 + Ktor CIO 3.6.0, 7 tools, Streamable HTTP /mcp, LAN-only HTTPS + mDNS, DNS-rebinding ON). **CHUNK 7 DONE 07:59 PKT (Lane 7B, T062–T075)** — 7.5 pairing + 7.7 permissions + 7.8 audit compile GREEN attempt 3 (BUILD SUCCESSFUL 5m 55s; attempts 1–2 D8 OOM at `:app:mergeExtDexDebug`, fixed by daemon heap 1280m → 2048m in lane script only); ZXing 3.5.4 (Apache-2.0). **Chunks 8–9 CODE-COMPLETE 09:12 PKT (Lane 7C, T076–T096, 0 ticked)** — relay GREEN (`npm test` 16/16: 5 relay + 11 OAuth; `wrangler dev` smoke 9/9; typecheck OK; OAuth bridge written: DCR+CIMD, PKCE S256, refresh rotation, tier user-declared default read-only fail-closed). **Android full gates T082/T086/T090/T096 BLOCKED on host memory** (available 0.5–2 GB for 8+ h vs ≥3.5 GB; cell/VM restart ~17:32 did NOT free it — pressure host-wide, zero Java/Gradle processes in cell). **Split-gate decision (owner-delegated, 2026-11-29 17:35): wait NO, fresh cell NO — Stage-1 module-scoped compile gates now** (`:mcp` + `:feature-browser` + `:harness` only, reduced heap 1024m/512m; compile success at lower heap is still a true compile proof; D8 skipped in Stage-1 only; `:app` Kotlin untouched by 7C, 7B's green APK already proved it). Full `assembleDebug` + combined Phase 6–7 gate stay mandatory as the final pass before anything ships. Continuation spawned 17:35 (Stage-1 gates + LAN token fix + Chunk 10). Spec 011 total **74/100**. **LAN auth gap (owner-delegated decision 2026-11-29):** LAN endpoint validates NO per-device token yet (`McpServer.kt` KDoc — known gap; relay checks token per call) — **pairing token will be enforced on LAN too, same key as relay**; in the continuation. FR-771 divergence: `AuditEntry` carries no args; logger stores `argsRedacted="{}"` + `redactArgs` helper — 3-line registry wiring is a 7A follow-up at the combined gate. | — |
| 8 | Hardening, chaos+perf gates, Play release | L | QUEUED (runs at every release) | — |
| 9 | Torrent | XL | QUEUED (v2) | — |

## How a phase runs

1. The phase's micro-phases (e.g. 0.3, 0.4) run one at a time through the
   saved workflow `project-neo-speckit-pipeline` with args
   `{ "feature": "<micro-phase description from plan.md>", "featureSlug": "<slug>" }`.
2. Each run produces `specs/<nnn>-<slug>/` (spec, plan, tasks, checklist)
   and the implemented code + test evidence.
3. A micro-phase is done only when its plan.md verification is met — gate
   1.5 (vertical-slice proof) blocks Phase 2.
4. Status in the table above moves QUEUED → IN PROGRESS → DONE (with the
   verification evidence linked).

> **Workflow change (owner decision 2026-11-27) — Full-phase build, then one
> test pass:** the per-micro-phase pipeline above no longer applies to the
> rest of Phase 2. 2.4–2.13 are built together under one combined spec +
> plan, implemented in per-user-story chunks with compile checks only — no
> per-micro-phase test gate or proof. **No testing after micro-phases —
> testing only once, after the full phase build. Owner decision
> 2026-11-27.** Testing happens once, after the full phase: one
> verification gate + one proof report for 2.4–2.13. 2.1–2.3
> stay done/proven and are not rebuilt.

## Current state (2026-11-26 ~23:52 PKT)

- Docs saved: `docs/` (plan, architecture, features, review).
- UI preview saved: `ui-preview/NeoDM_UI_Preview/index.html`; tokens
  extracted to `design-tokens.md`.
- Constitution written: `.specify/memory/constitution.md`.
- Toolchain: **installed + verified, builds run locally via the sandbox**
  (JDK 17 Temurin, Android SDK platform-36, Gradle 8.14.3;
  `sandbox/run-build.sh` — the old "Gradle cannot run on this VM" blocker
  is obsolete: `-Djava.net.preferIPv4Stack=true` beats the Java loopback
  guard; truststore refreshed per build). Status: `sandbox/STATUS.md`.
- Phase 0: **DONE locally** (see table). Phase 1: **DONE locally** (see
  table + proof.md). Phase 2.1: **DONE locally** (see table + proof.md) —
  63/63 tasks, 228 tests green, real 128-connection download proven.
  Phase 2.2: **DONE locally** (see table + proof.md) — 47/47 tasks,
  237 tests green, SC-001 ratio 0.645 (2672 ms vs 1723 ms).
  Phase 2.3: **DONE locally** (see table + proof.md) — 48/49 tasks
  (T048 open: owner question), 305 tests, 303 passed, 1 failed (sc007
  checkpoint cost — owner decision), 1 skipped (T024a, 128 MiB harness).
  Next: Phase 2.4 (retry + backoff + link expiry) via the pipeline,
  same per-story implement pattern as 2.1/2.2/2.3.
- **Local-first (owner rule): no GitHub push, no CI, until ALL phases
  (0–9) complete locally.** Repo `dreamsofts34-creator/NeoDM` exists
  (private) from Phase 0 work; nothing from Phase 1/2.1/2.2 has been pushed.
- Open item (docs say only 1 needed): Play account type — owner said
  2026-11-26 "baad ma dekh len ge" (decide later, do not block building on
  it). Default in docs is **personal** (12 testers × 14 days closed test).
  Revisit before Phase 0.5.
- Monetization: after v1.0 is stable. App is free until then, no ads in the
  download path.
