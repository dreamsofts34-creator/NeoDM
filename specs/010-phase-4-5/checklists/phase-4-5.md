# Checklist: Phases 4–5 Combined — Browser Module + Extractor Module

**Purpose**: Track the combined spec's cross-cutting requirements through implementation
**Created**: 2026-11-27
**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) | **Tasks**: [tasks.md](tasks.md)

## Scope boundaries (one combined spec, eighteen micro-phases)

- [ ] CHK001: No separate spec per micro-phase exists — `specs/010-phase-4-5/` is the only spec dir for Phases 4–5
- [ ] CHK002: Phase 3 is not built here; the browser/extractor build against the engine seams where Phase 3's contracts are unavailable (OQ-1), with UI wiring recorded as a follow-up
- [ ] CHK003: No YouTube/NewPipe/yt-dlp/DRM circumvention exists anywhere in the build
- [ ] CHK004: No second refresh path, second credential store, second host-history table, second supervisor, second limiter, or second ladder exists
- [ ] CHK005: No silent background WebView refresh exists anywhere in the build
- [ ] CHK006: No pseudo-incognito exists — incognito is multi-profile or disabled

## Cross-micro-phase interactions

- [ ] CHK007: `LinkRefresher` is defined once (2.4) and implemented twice (browser 4.4, extractor 5.5) — no third implementor, no redefinition
- [ ] CHK008: Playlist downloads ride the 2.5 limiter and the 2.8 ladder like any download (FR-523) — no second limiter/ladder
- [ ] CHK009: The sniffer's limits are stated in the panel (FR-417) — the extractor is the reliable path, never the sniffer pretending to be complete
- [ ] CHK010: `browser.db` is opened only by the `:browser` process; the engine never opens it (FR-464)
- [ ] CHK011: Cookies ride as `CredentialRef` only — no cookie value in Room, logs, or IPC extras (FR-410)
- [ ] CHK012: Remux failure keeps the original container with a reason — never an empty or corrupt file (FR-530)
- [ ] CHK013: The 4.11 release gate flips `browser_enabled` only on a full pass (FR-481–FR-482)
- [ ] CHK014: Site extractors ship in the APK; no downloaded executable code adds a site (FR-544)
- [ ] CHK015: WebView behaviour is proven on-device (Phase 8.2), never claimed from JVM tests (Decision 4-8)

## Spec discrepancies resolved here (not re-opened)

- [ ] CHK016: automation-design.md's stale "Phase 4–5: scheduler/queue" line is recorded (Decision 4-0, OQ-5); plan.md governs
- [ ] CHK017: The four swapped phase labels are corrected (FR-408, T007)
- [ ] CHK018: The v3 → v4 migration carries `playlist_segments` + `site_rules` + the one `liveRecording` column (data-model §1) — no other `downloads` column change
- [ ] CHK019: Filter-list + reader licences verified before shipping (FR-429/FR-466); fallbacks are own list / own extraction
- [ ] CHK020: First sites for 5.6 are demand-chosen at implement time, each behind its own site gate (OQ-2, FR-541)

## Handoffs out of this spec

- [ ] CHK021: H-1 Phase 7 MCP browser tools drive `BrowserEngine` (recorded T152)
- [ ] CHK022: H-2 Phase 6.2 smart filename reads the extractor's title/metadata (recorded T152)
- [ ] CHK023: H-3 Phase 3 Settings UI writes the §1.5 browser keys + the `browser_enabled` flag rule (recorded T152)
- [ ] CHK024: H-4 Phase 8.2 owns the on-device release gate (4.11) + web-compat table (recorded T152)
- [ ] CHK025: One engine refresh slot — the `CompositeLinkRefresher` (FR-483) is the single bound `LinkRefresher`, routing by `sourceType`; neither implementor binds to the engine directly
