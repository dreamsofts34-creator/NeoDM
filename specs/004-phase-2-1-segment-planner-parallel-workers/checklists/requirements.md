# Specification Quality Checklist: Phase 2.1 — Segment Planner + Parallel Workers

**Purpose**: Validate specification completeness and quality before proceeding to planning
**Created**: 2026-11-26
**Feature**: [spec.md](../spec.md)

## Content Quality

- [x] No implementation details (languages, frameworks, APIs) — spec states WHAT (pure-Kotlin planner, N workers, HTTP/1.1-only client, Room segment table) as behavior and constraints from plan/architecture; no code structure, class names beyond the Phase 1 `EngineImpl`/`segments` names it builds on, no API signatures
- [x] Focused on user value and business needs — user stories are the downloader's speed, correctness (hash match), and crash safety, not internals for their own sake
- [x] Written for non-technical stakeholders — stories and edge cases are in plain language; the HTTP/2 multiplexing trap is explained in one sentence
- [x] All mandatory sections completed — User Scenarios & Testing, Requirements (FR-001–FR-033), Key Entities, Success Criteria, Assumptions, Clarifications

## Requirement Completeness

- [x] No [NEEDS CLARIFICATION] markers remain — both markers (FR-008 minimum file size, FR-009 minimum segment size) resolved by `/speckit-clarify` on 2026-11-26 (2 MiB / 1 MiB), plus remainder rule, checkpoint flush, and Dispatcher/pool numbers
- [x] Requirements are testable and unambiguous — every FR names an observable outcome (segment-table invariant, server-log connection count, tier caps, backoff numbers inherited from Phase 1)
- [x] Success criteria are measurable — SC-001–SC-008 each name a pass condition (hash match, server-log TCP count, zero re-downloaded bytes, measured speedup)
- [x] Success criteria are technology-agnostic (no implementation details) — SCs are phrased as outcomes (hash matches, connections proven from server logs, faster than baseline); the HTTP/1.1 constraint lives in FRs, not SCs
- [x] All acceptance scenarios are defined — 6 user stories, each with Given/When/Then scenarios and an independent test
- [x] Edge cases are identified — 12 edge cases, including no-range/unknown-length fallback, uneven division, early-finishing worker, host connection-limit limitation (deferred to 2.6)
- [x] Scope is clearly bounded — FR-028–FR-033 exclude 2.2 re-splitting, 2.5 limiter, 2.6 host learning, 2.9/2.10 FTP/proxy, 2.11 network policy, 2.8 ladder, 2.12 self-heal, NIA adaptive intelligence, user-facing UI, and new dependencies
- [x] Dependencies and assumptions identified — depends on Phase 1 (spec 003, incl. the register-before-launch race fix) and the harness (spec 002, incl. HTTP/2-only server logs); Assumptions section records sources (plan §2.1, architecture §2.2/§14.1, review G-01/G-02) and the local-only / on-device-open rules

## Feature Readiness

- [x] All functional requirements have clear acceptance criteria — FRs map to user-story scenarios and SC-001–SC-008
- [x] User scenarios cover primary flows — parallel download, real-TCP proof, segment invariant, pause/resume/crash recovery, connection-count caps, stall/failure handling
- [x] Feature meets measurable outcomes defined in Success Criteria — SC-002/SC-003 are the plan's own 2.1 done/verification criteria, quoted verbatim in substance
- [x] No implementation details leak into specification — no file paths for new code, no method signatures, no test-framework choices; the only named artifacts are existing ones (Room `segments`, DataStore, debug trigger)

## Notes

- The 2 [NEEDS CLARIFICATION] markers (FR-008, FR-009) were resolved by `/speckit-clarify` on 2026-11-26 (2 MiB / 1 MiB), along with the remainder rule, checkpoint flush, and Dispatcher/pool numbers; no markers remain.
- FR-024 deliberately records a known limitation: a host that rejects extra connections fails per the never-retry taxonomy in 2.1; host-limit learning is Phase 2.6. The harness scenario for that host is a documented limitation, not a 2.1 pass criterion.
- Validation: 1 iteration; no spec rewrite needed — the only failing item is the intentional clarification markers.
