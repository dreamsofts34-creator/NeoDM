# Combined Phase 3+4 gate — pointer note (spec 010)

Date: 2026-11-28. The combined Phase 3+4 verification gate's proof
lives in spec 009 (Phase 3 owns the gate):

- **Proof:** `specs/009-phase-3-ui/proof.md`
- **Round records:** `specs/009-phase-3-ui/logs/gate-fd-round12-report.md`
  (fd + :app + final full pass) and
  `specs/009-phase-3-ui/logs/gate-round13-core-engine-report.md`
  (:core-engine diagnosis + 2 attempts).
- **Test inventory:** `specs/009-phase-3-ui/logs/test-inventory.md`
- **On-device rows:** `specs/009-phase-3-ui/logs/open-on-device-rows.md`
  (includes the Phase 4 rows: WebView behaviour, real-page extraction,
  4.11 release gate — Phase 8.2)
- **Handoffs:** `specs/009-phase-3-ui/logs/handoffs.md` (H-1 covers
  the Phase 4 browser handoff: the composite LinkRefresher is bound
  with both slots null — browser slot waits on `BrowserBridge` T031,
  extractor slot on Phase 5 T133)

## Phase 4 result in one line

All 15 Phase 4 SCs (SC-4.1–SC-4.15) sandbox-proven:
`:feature-browser` 117/117 green in the final full pass (935 tests:
927 pass, 8 fail — all 8 in `:core-engine`, all Phase 2 areas).
Lint + assemble green (`:app:lintDebug assembleDebug`, BUILD
SUCCESSFUL 8m 5s; 0 lint errors after a 2-line manifest fix).
Gate verdict overall: NOT GREEN — 4 open `:core-engine` items
(sc007 owner-accepted, forbidden-all-connections event flake with a
specified follow-up fix, SpeedLimiter re-split + presence-flip
known). No spec 010 tasks were ticked in this round (37/152 stands).
