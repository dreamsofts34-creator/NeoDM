# Cross-phase handoffs (SC-7.11, T100)

**Date**: 2026-11-29 (combined Phase 6–7 gate) · Nothing invented — every item below is named in spec 011 (tasks.md / contracts) or in the NIA v2 research report it cites.

## 1. Phase 9 — rate arbiter (from 6.1/7.x)

- The **single global bucket** stays: Phase 9 (`specs/012-phase-8-9`, US-9.4, T066 there) builds `RateArbiter.kt` (`core-runtime`), and the HTTP `SpeedLimiter`'s global bucket hands over to it (or is replaced by it).
- **`:mcp` never acquires from `SpeedLimiter` directly** — MCP tools go through the registry/permission gate and the engine's existing limiter; no MCP-side rate path is built in Phase 7.
- Torrent rate = global budget − measured HTTP actual, recomputed once per second, floored at the guaranteed share; the full-speed-when-away bypass works through the arbiter for both transports.
- Depends on the settings key `torrent_min_guaranteed_bps` (Phase 9 T075 — implement that key first; the module graph already allows it: `:core-network` depends on `:core-runtime`).

## 2. Phase 8 — `specialUse` foreground-service follow-up

- The MCP server runs as a foreground service; its `specialUse` declaration needs the **Play declaration + demo video** before Alpha (Phase 8.4). Owner decision still open: Play account type ("baad ma dekh len ge") and signing-key custody (Phase 8.4). Neither blocks building.

## 3. Phase 3.6 — credential store (consumed by 7.5)

- **Done, no blocker.** Spec 011 T066 is ticked: token storage is wired to `CredentialStore` in `mcp/.../PairingManager.kt` (Keystore+Tink store from 3.6; tokens never in DataStore). Phase 7.5 consumes it as built; nothing slips to Phase 8.

## 4. NIA v2 research — deferred items and their homes

Source: `~/workspace/research_notes/nia-beyond-idm-deep-research-20261126-0618/report.md` (research DONE 2026-11-26). Deferred, do not build without a fresh decision:

| Deferred item | Home / note |
|---|---|
| Kernel MPTCP | Research report §—; DO NOT BUILD (needs kernel support no Android phone guarantees). |
| Multipath QUIC (RFC 10069) | Research report; DO NOT BUILD (spec immature, no stable stack). |
| Hoster plugins + captcha solving | Research report; DO NOT BUILD. |
| BBR as pacing | BBR is a **scheduler signal only**, never pacing (Principle, `docs/automation-design.md`). |
| "World's first most intelligent" | Ambition, NOT a verified fact — never in user-facing copy until benchmarked vs IDM/ADM. |
| Every NIA technique | A/B-measured in NeoDM before claiming; GPL ideas only, never embed; permissive ABDM/Motrix/libtorrent/Cronet. |

## 5. ChatGPT OAuth bridge — after v1.2 (Muse-only first)

- The bridge is **written** (`relay/src/oauth.ts`: discovery, DCR+CIMD, authorize form, PKCE S256, refresh rotation, revoke; 11 OAuth tests green in the relay suite) but **not deployed and not the v1.2 cut**: Muse link+key is the v1.2 path; ChatGPT ships after v1.2, when the relay has a hostname (FR-738) and the owner decides the relay ownership.
- Two known catches (owner briefed 2026-11-26): (1) ChatGPT plan — Plus/Pro read/fetch only, full write on Business/Enterprise/Edu; (2) auth needs the OAuth bridge (this code). Tier is user-declared at authorize time, default read-only fail-closed.

## 6. Items this gate leaves for Phase 8–9 lanes

- **Proxy data-transfer legs ×5** (`ProxyHarnessTest`): fail in this VM for an environmental reason (sandbox TCP egress policy intercepts proxied transfers — see `proof.md` §4). Re-run on the VPS or CI; do not "fix" product code for them without fresh evidence.
- **Portal-transfer resume stall**: known intermittent, top defect before Alpha; next diagnostic step (recorded in spec 010 proof): probe forcing the gate-fix shape in a full suite + in-worker capture of resumeJobs/workers/databaseHealthy at clear time. Do not guess a fix.
- **Serialization 1.9.0 → 1.11.0** (forced by MCP SDK 0.16.0): journal compatibility is proven by this gate (all journal/DB suites green, incl. MigrationTest) — no follow-up.
- **Relay hostname/ownership (FR-738)**: owner decision needed before any deploy; `wrangler dev` unblocks development.
- **Specs/001 T054 + 30 checklist items**: still unchecked; close at polish.
- **FR-003 one-line fix** (`:automation` vs `:mcp` wording) + **T002 tick gap**: polish-pass items, explicitly out of this gate's scope.
