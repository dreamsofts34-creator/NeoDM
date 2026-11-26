# NeoDM — Phases (working tracker)

The plan is final: `docs/plan.md` Rev 3 (2026-11-25), 10 phases (0–9) with
micro-phases, each with deliverables + done/verification. This file is the
working tracker — one line per phase, status only. Detail lives in `plan.md`;
do not duplicate it here.

Release train: **Alpha** (after Phase 2 + 3) → **v1.0** → **v1.1** → **v1.2**
→ **v2** (torrent, Phase 9).

| Phase | What | Size | Status | Pipeline launch |
|---|---|---|---|---|
| 0 | Foundation, harness, Play clock | M | **IN PROGRESS** (0.3 scaffold + 0.4 harness code written; CI verification pending on GitHub; 0.5 Play clock deferred by owner) | `project-neo-speckit-pipeline` per micro-phase |
| 1 | Engine vertical slice + health skeleton (1.6) | L | QUEUED | — |
| 2 | Full engine + background ladder + FTP/proxy/network + self-heal core + low-end foundation | XL | QUEUED | — |
| 3 | App shell, queues, scheduler, history, post-processing, quick surfaces, power features | XL | QUEUED | — |
| 4 | Advanced in-app browser (tabs, web-platform, data, page tools, grabber, sniffer, ad-block) | XL | QUEUED | — |
| 5 | Extractor (HLS/DASH, mux, site extractors) | L | QUEUED | — |
| 6 | Smart features (adaptive, rename, duplicates, health-check) | M | QUEUED | — |
| 7 | Tool layer, remote, MCP | L | QUEUED | — |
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

## Current state (2026-11-26)

- Docs saved: `docs/` (plan, architecture, features, review).
- UI preview saved: `ui-preview/NeoDM_UI_Preview/index.html`; tokens
  extracted to `design-tokens.md`.
- Constitution written: `.specify/memory/constitution.md`.
- Toolchain: **installed + verified** (JDK 17 Temurin, Android SDK platform-36,
  Gradle 8.14.3) — but Gradle cannot run on this VM (Java loopback/proxy
  blockers, verified); builds run on GitHub Actions CI instead.
- Phase 0.3 (scaffolding): **code written 2026-11-26** — 76 files, 10 modules,
  theme shell, 25 unit tests, CI workflow. Gate (re-analyze round 2) PASSED.
  **Not yet build-verified** — needs GitHub repo + CI run (owner connecting
  GitHub now; repo name to confirm, suggested NeoDM).
- Open item (docs say only 1 needed): Play account type — owner said
  2026-11-26 "baad ma dekh len ge" (decide later, do not block building on
  it). Default in docs is **personal** (12 testers × 14 days closed test).
  Revisit before Phase 0.5.
- Monetization: after v1.0 is stable. App is free until then, no ads in the
  download path.
