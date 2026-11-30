# Checklist — Phase 3: App Shell, Downloads UI, Queues, Scheduler

Verification checklist for the spec itself (mirrors the spec 008 checklist pattern). Each item is checked against the artifacts in this directory; unchecked items are spec defects to repair before implementation starts.

## Spec completeness

- [ ] CHK001 — Every user story in spec.md has at least one FR and at least one SC (38 stories, 111 FRs, 38 SCs)
- [ ] CHK002 — Every FR maps to at least one implementation task in tasks.md (coverage table in tasks.md §FR → task coverage)
- [ ] CHK003 — Every SC maps to at least one test task in tasks.md (coverage table in tasks.md §SC → test-task coverage)
- [ ] CHK004 — Every test task names the test file and the SC it proves; no test task is a bare "add tests" without a named file
- [ ] CHK005 — Every new table/column/key in data-model.md has a migration path (one v3→v4 migration) and a migration test (T009)

## Contradictions & supersessions

- [ ] CHK006 — `WAITING_LIMIT` wakes in 3.5 (T044) and supersedes spec 008's "dormant" statement — the supersession is stated in spec.md §3.5, data-model.md, and tasks.md T044
- [ ] CHK007 — The probe-trap supersession from chunk 7 (HTML probe answer parks as `CAPTIVE_PORTAL`, genuine HTML keeps `HTML_TRAP`) is preserved — no 3.1 task reintroduces a probe-fail-fast for HTML
- [ ] CHK008 — `DownloadCommands` is built in Phase 3 (T006), not Phase 7 — the decision (3.8-1) is recorded in spec.md, research.md, plan.md, and contracts §8, with no contradictory Phase 7 reference
- [ ] CHK009 — Sequential mode is a planner mode in `:core-engine` (T079), not a UI-only flag — recorded in spec.md, research.md, plan.md, and contracts §11.5
- [ ] CHK010 — No FR promises "02:00:00 exact start", "auto-start on reboot", or "overnight without the user" — the removed promises are stated in spec.md §3.5 and contracts §5.5
- [ ] CHK011 — The `heal_log` premise is not repeated: no Phase 3 task creates a `heal_log` table (it exists since schema v1) — verified by grep over tasks.md

## Handoffs (inbound from spec 008)

- [ ] CHK012 — Corrupt-DB rebuild surfacing (2.12 handoff): Settings → Diagnostics shows the rebuild state (FR-3.9-06, T068a, test T067a, contracts §9.5) — the handoff is consumed, not dropped
- [ ] CHK013 — Scheduler windows on the ladder (2.8 handoff): 3.5 runs windows only through `WorkChunkHost`/`ExactAlarmHost`, never by calling the engine — contracts §5.3 states it
- [ ] CHK014 — Settings UI for the new hooks (2.5/2.10/2.11 handoff): speed cap (T048), proxy + `proxy_type` kind selector (T048), Wi-Fi-only + metered (T048) all have Settings tasks
- [ ] CHK015 — The `proxy_type` kind selector from chunk 6 is Settings-only; per-download proxy inherits the global kind — recorded in spec.md §3.6, data-model.md, and tasks.md T048

## Handoffs (outbound to later phases)

- [ ] CHK016 — Phase 4 browser: intake ramps + `LinkRefresher` host are recorded as a handoff (tasks.md T110 / logs/handoffs.md), not built in Phase 3
- [ ] CHK017 — Phase 5 extractor: no stream resolution is built in 3.11 preview — recorded as a handoff, not a Phase 3 feature
- [ ] CHK018 — Phase 6: NIA reads `nia_enabled`; 6.3 builds `hash_index` (3.10 duplicates stay name+size); 6.1 reads `host_history` only — recorded as handoffs
- [ ] CHK019 — Phase 7: exposes `DownloadCommands` over MCP/remote without rebuilding it — recorded as a handoff
- [ ] CHK020 — Phase 9: torrent joins the same list/queues/scheduler — the arbiter handoff from spec 008 still stands — recorded as a handoff

## Testability & gates

- [ ] CHK021 — Every test task is compile-check-only during the build; the combined gate is the only execution point (quickstart.md §1–§3)
- [ ] CHK022 — UI tests run under Robolectric in `src/test`; no `androidTest` (instrumented) test is added — recorded in tasks.md header and quickstart.md §1
- [ ] CHK023 — Every harness-dependent test names its env (`NEODM_HARNESS_BASE_URL`, `NEODM_HARNESS_FILE_SIZE=67108864`) or the fake it uses — quickstart.md §3.2 states the gate env
- [ ] CHK024 — On-device rows are listed, not claimed: overnight windows, TalkBack, QS tile + widget, 1 GiB benchmark, reference-device calibration — tasks.md T109 + quickstart.md §4
- [ ] CHK025 — Negative greps exist in quickstart.md §3.3 for: UI→engine/Room imports, background clipboard reads, battery-optimization request, hardcoded left/right, credential values in rows/logs

## Design & copy law

- [ ] CHK026 — Design tokens are the law: no task reskins a screen; the add sheet, hero panel, bottom nav, and segment bars cite `design-tokens.md`
- [ ] CHK027 — Library-first UI: Composables UI first, Coil 3 for images, WindowSizeClass for adaptive, Composive verify-first — research Decision 3.0-2 names them; no task invents a component a library provides
- [ ] CHK028 — Professional English only in the app: no task adds Urdu/Hindi/other-language copy; i18n is infrastructure only (FR-3.13-02/03)
- [ ] CHK029 — Settings copy rule: minimal professional English, no extra labels — T049 reviews every Settings screen; the copy rule is recorded in spec.md §3.6 and contracts §6.1
- [ ] CHK030 — Hallmark + UI/UX Pro Max gates apply at delivery: no invented components, no mock data in the real product, zero visible defects — plan.md §7 names the gates
