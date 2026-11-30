# Compile gate 7.10 — Chunk 10 (module + docs) — Stage-1 GREEN

Date: 2026-11-29 ~13:00 UTC (18:00 PKT). Lane 7C continuation. Tasks T091–T096.
Spec 011 at gate start: 89/100 (T076–T090 ticked on the Stage-1 runs below).

## What changed

- T091 `app/.../ModuleSetTest.kt`: `"mcp" to "com.dreamsofts.neodm.mcp.McpModule"`
  in `placeholderClasses` + `"com.dreamsofts.neodm.mcp"` in
  `expectedPackages` (11 modules now).
- T092 `specs/001-project-scaffolding/spec.md`: FR-002 "ten" →
  "eleven" modules, `:mcp` appended to the list. FR-017's text
  stands (it is a rule, not a list) — this chunk IS its
  application (README + ModuleSetTest updated with the new module).
  Note (follow-up, out of T092's stated scope): FR-003 still says
  `:automation` = "tool layer / remote / MCP only" — MCP now lives
  in `:mcp`, so that line is stale by one word and needs a
  one-line fix in a later polish pass.
- T093 stale placeholder comments: `AutomationModule.kt` ("WorkManager
  scheduler arrives in Phase 7") — Phase 7 built MCP instead; no
  scheduler exists in `:automation`, so the comment now says so and
  points at the NIA design. `BrowserFeature.kt` ("arrives in Phase 4")
  — Phase 4 is done (spec 009); the comment now says the screen is
  implemented and the object is only the module marker. (The plan's
  T093 quote said "Phase 5" for the browser comment; the file
  actually said "Phase 4" — fixed what's actually there.)
- T094 `docs/architecture.md`: §1 tree gains `:mcp` (LAN HTTPS +
  relay, pairing, permissions, audit); §1.8 is now tool-layer-only
  with a new §1.8b for `:mcp`; §9.2 gains a built-status block
  (SDK 0.16.0, 11 tools, LAN token enforced, relay + OAuth bridge,
  FR-738 still open); §9.3 records the owner decision dropping the
  in-app AI assistant / local LLM (2026-11-26). `docs/plan.md`:
  §7.1–7.3 each gain a built-status line (7.2 notes the server
  landed in `:mcp`, not `:automation`).
- T095 `README.md`: `:mcp` row added to the module map
  (`com.dreamsofts.neodm.mcp`; depends on `:automation`,
  `:core-data`, `:core-engine`, `:core-runtime`,
  `:feature-browser` — from `mcp/build.gradle.kts`).

## T096 gate — GREEN (first attempt, no OOM)

`logs/stage1-chunk10-attempt1.log`: **BUILD SUCCESSFUL in 3m 3s**
(198 tasks: 48 executed, 67 from cache, 83 up-to-date),
`:app:compileDebugUnitTestKotlin` executed, 0 errors. Heap:
daemon 1024m / Kotlin daemon 512m
(`sandbox/run-build-lane7c-stage1.sh`); host memory available
1762 MB at launch. The reduced heap held for the `:app` test
compile — no deferral needed.

**Tasks T091–T096 TICKED on this Stage-1 green.** Still unproven
(final pass): full-app `assembleDebug` (D8 dexing) + all test
execution (incl. `ModuleSetTest` + `ArchitectureTest` live legs)
in the combined Phase 6–7 gate.
