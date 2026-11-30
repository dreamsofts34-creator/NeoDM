# Phase 6–7 — Checklist

## Scope boundaries (D6-1, D7-1, D7-3, D7-4)
- [ ] CHK001: Phase 6 is 6.1–6.4 + toggle only; no NIA v2 sprint item is specced as Phase 6 work.
- [ ] CHK002: No local LLM / in-app assistant is specced anywhere in this spec.
- [ ] CHK003: Doctor / self-heal (2.12) is consumed, never re-specced.
- [ ] CHK004: No separate REST remote API / remote web UI is specced.
- [ ] CHK005: No scheduler tools beyond start_queue/stop_queue exist.
- [ ] CHK006: Browser tools are exactly the 4 named tools; no page-text read, no forms, no clicking.

## Cross-phase interactions
- [ ] CHK007: 6.1 reads `host_history` and writes nothing to it (no new writers of `learnedConnectionLimit`).
- [ ] CHK008: 6.1 never exceeds the learned limit as a ceiling; the 2.4 evidence rule wins any disagreement.
- [ ] CHK009: 6.2 is gated on Phase 3.1 + 3.2; suggestions are withheld until they exist.
- [ ] CHK010: 6.4 never probes single-use/signed URLs unless the user opts in for that download.
- [ ] CHK011: 7.1 `DownloadCommands` is the only tool layer; UI writes and MCP tools both go through it.
- [ ] CHK012: One MCP server, two transports — one pairing scheme, one tool registry, one permission check, one audit log.
- [ ] CHK013: The relay never overrides the phone's permission check.
- [ ] CHK014: The Phase 9 arbiter owns the single global bucket — no second limiter is created here.
- [ ] CHK015: Paired devices are dropped (not restored) on a corrupt-DB rebuild; the rebuild notice says so.

## Workflow (owner decision 2026-11-27)
- [ ] CHK016: No test suite runs during the build; only compile checks per micro-phase.
- [ ] CHK017: Test names attribute failures to their phase.
- [ ] CHK018: One combined verification gate + one proof after the full build.
- [ ] CHK019: Delta-only verification; unchanged suites are not re-run.
- [ ] CHK020: No GitHub push / CI until all phases 0–9 complete locally.

## Honesty rules
- [ ] CHK021: "World's first most intelligent" appears nowhere in user-facing copy or strings.
- [ ] CHK022: Health verdicts are HEALTHY / DEAD / UNKNOWN / NOT_CHECKED — never a false DEAD.
- [ ] CHK023: Suggestions are suggestions — nothing auto-applied, user edit always wins.
- [ ] CHK024: The audit log records refusals as well as successes.
- [ ] CHK025: On-device rows are listed OPEN, never claimed as passed.

## Constitution
- [ ] CHK026: Engine never depends on `:mcp` (FR-046) — enforced by ArchitectureTest.
- [ ] CHK027: No credential/token value in Room, logs, or error strings (only `CredentialRef`).
- [ ] CHK028: MCP default OFF + auto-off; permissions all default OFF; no Settings access via MCP.
- [ ] CHK029: BBR is a scheduler signal only — no pacing implementation.
- [ ] CHK030: Boot/recovery never auto-starts the MCP server and never auto-enables NIA.

## Notes
- An unchecked item at gate time blocks the proof, not the build.
- The gate greps for CHK021 (superlative claim), CHK026 (engine→mcp dependency), and CHK027 (token in logs) — see quickstart.md §4.
