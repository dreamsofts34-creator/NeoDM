# NeoDM Beta — Proper Fix Plan (owner order 2026-11-30 15:34–15:35 PKT)

Owner orders (Roman Urdu, verbatim):
- "Aur ab beta build hogi" — the next build is **Beta**, not alpha.3.
- "Engine side b improvements hongi, core engine ma bugs dhondho aur
  un ko b fix krna" — find bugs in the core engine and fix them.
- "Settings tab ma visual bugs b hain wo sb b fix hone chahiye, jo
  setting fake hai usko real kro aur agr koi setting screen missing
  hai to wo b add kro" — fix all Settings visual bugs, make every
  fake setting real, add any missing settings screen.
- "Research krke sb missing features poore kro browser k b" — complete
  all missing browser features (research first).
- "Fetch engine aur download engine ko improvements kro" — improve the
  fetch engine and the download engine.
- "NIA ma bugs ko b fix kro" — fix the NIA bugs.
- "Proper fix plan bnao aur team ko kaam pr lga do, koi mistake ni
  honi chahiye" — make this plan and put the team to work; no mistakes.

**Release target: 1.0.0-beta.1** (versionCode assigned by the
build-logic from the version name; the `releaseBuild` counter
increments from 2). DEV-SIGNED (owner key still pending, OQ-3).
APK only (owner order 12:08 PKT — AAB deferred). Size budget for the
GeckoView browser is 100 MB (owner 14:33 PKT).

**Standing rules for every lane:** research first, never guess; no
fake data, no mock mode, no dead buttons; professional English only
in the app; Android-only; fix ALL errors in one batch (no
one-by-one rounds), keep proven fixes in the tree, one agent through
to green + proof; delta testing only (test what changed); local
compile green + relevant tests before reporting; final report AS the
response when done. **No lane uses SSH or the VPS** (parent-only,
policy-blocked) and **no lane pushes to GitHub** (owner deferred
GitHub). The parent does the VPS release build and the APK handover.

**Source records:** device bugs in
`specs/012-phase-8-9/logs/alpha2-device-bugs.md` (Bugs 1–4); browser
spec in `specs/013-proper-browser/spec.md`; NIA v2 research in
`~/workspace/research_notes/nia-beyond-idm-deep-research-20261126-0618/report.md`.

---

## Lane BROWSER — running (coordinator 3635a588, since 14:33 PKT)

Scope: Bug 3 Phase A (real omnibox, every button wired, tab
switcher, page toolbar) + Phase A5 (full Chrome: real QR scanner,
real shortcut editor, Bookmarks screen, History screen, tab groups,
find in page, Chrome look in NeoDM tokens) + Phase B (GeckoView
engine swap, 100 MB budget) + Bug 4 (launcher icon + splash screen).
Spec: `specs/013-proper-browser/spec.md`. Status: building.

## Lane SETTINGS — new (this plan)

**Goal:** every setting on the Settings tab is real; no visual bugs;
no missing settings screen.

**Researched fake settings (verified in code — all local-only UI
state with no backend):**
- `dualEnabled` (`NeoState.kt:260`, default true) — no engine dual
  implementation exists. (Also Bug 2 Phase A: the Dual toggle must
  follow the real network — only ON when Wi-Fi AND mobile are both
  available.)
- `warnBeforeData` (`NeoState.kt:269`, default true) — no key exists.
- `stopOnRoaming` (`NeoState.kt:270`, default true) — no key exists.
- `askBeforeRemove` (`NeoState.kt:276`, default true) — no backend
  setting exists.
- Daily mobile data cap — no key exists (Dual screen shows "Not set").

**Work:**
1. Audit the whole Settings tab (`SettingsScreen.kt` — sections
   DOWNLOADS, BROWSER, APPEARANCE — plus every sub-screen it links
   to) and list every visual bug (clipping, overlap, empty space,
   wrong contrast, cut-off text) with a screenshot-style description
   and the file/line. Fix them all in one batch.
2. Make every fake setting real: add the missing backend for each
   (DataStore key in `EngineSettings` + real enforcement in the
   engine where it has an effect — e.g. warn-before-data must
   actually warn before a mobile download starts, stop-on-roaming
   must actually stop on roaming, ask-before-remove must actually
   ask, the daily cap must actually cap). If a setting cannot be
   made real (no engine hook exists), REMOVE it from the UI rather
   than leaving it fake — never leave a dead toggle.
3. Add any missing settings screen the audit finds (e.g. a dedicated
   NIA screen if the NIA controls have nowhere to live, a
   Storage/Data screen, an About screen — decide from the audit and
   record the decision).
4. Wire the Dual toggle to the real network (Bug 2 Phase A rule) if
   it is not already done by the time this lane runs — coordinate
   with the parent, do not duplicate Bug 2 work.
5. Verify: local compile green + the settings tests; a dead-setting
   audit (every visible toggle/row has a wired backend or is gone).

**Owns:** `app/.../com/neodm/ui/screens/SettingsScreen.kt`,
`app/.../neo/NeoSettingsSync.kt`, the settings fields of
`app/.../com/neodm/ui/model/NeoState.kt` (lines ~260–276 and any
settings field it adds), and the new keys in
`core-data/.../EngineSettings.kt`. **No other lane touches
`EngineSettings.kt` or the settings fields of `NeoState.kt`.**

## Lane ENGINE — new (this plan)

**Goal:** core engine bugs found and fixed; fetch + download engines
improved; the 1 GiB checkpoint work closed.

**Known bugs to fix (from the gate records — do not re-diagnose from
scratch):**
- **Portal-transfer resume stall** (top defect before Alpha/Beta) —
  known intermittent; did NOT reproduce in the Phase 6–7 gate
  (ResumeHarness 10/10). Next diagnostic step (recorded in the spec
  010 proof): probe forcing the gate-fix shape in a FULL suite + an
  in-worker capture of resumeJobs/workers/databaseHealthy at clear
  time. Do not guess a fix.
- **SpeedLimiter re-split** (SC-5.1 PARTIAL) + **presence flip**
  (SC-5.4 FAIL) — known, carried.
- **Direct link pasted in Add never starts** (Bug 5, owner 2026-11-30
  15:44 PKT, `specs/012-phase-8-9/logs/alpha2-device-bugs.md`): the
  start path's only failure signal is a toast when `add` throws; if
  the enqueue returns but the download never runs (probe failure,
  stuck QUEUED / PROBING / WAITING_NETWORK, scheduler never picks it
  up) the UI shows nothing and gives no reason. Reproduce it, fix
  every shape found, and add proper error handling — the row must
  show the REAL reason a download is not running, and a failed start
  must leave a visible FAILED row with the reason, never a silent
  nothing. This is the whole download engine's bug hunt, not just
  the Add path.
- **sc007 checkpoint baseline** (owner-accepted) — the Phase 8
  target; close T018/T020 with the 1 GiB measurement (see below).

**Work:**
1. Bug hunt: run the `:core-engine` + `:core-network` + `:core-data`
   + `:harness` suites locally, collect the FULL failure list first,
   group by root cause, and fix the whole batch at once (the
   verification-gate skill:
   `~/workspace/custom-skills/verification_gate_fix_rounds/SKILL.md`).
   Also review the engine code for latent bugs the suites do not
   cover (fetch/probe path, resume path, publish path).
2. Fetch engine improvements: probe robustness + fetch path (the
   "fetch engine" the owner named) — faster, fewer retries on
   transient failures, correct handling of range-ignored / redirect
   / expired-link cases.
3. Download engine improvements: the checkpoint A/B candidates
   (batched Room commit, coalesced fsync, no-op skip) — **do NOT
   flip any `CheckpointTuning` flag until the 1 GiB measurement
   exists** (all three candidates are UNMEASURED as of 2026-11-30
   12:56 PKT). The 1 GiB warm-up run (1800 s timeout, instrumented
   `awaitStatus`) is PARENT-RUN on the VPS (quiet window) — this
   lane prepares everything locally so the parent only has to launch
   it, and consumes the result when it lands.
4. Verify: local compile green + the engine suites green (or the
   exact remaining failures listed with root causes); the 1 GiB
   verdict recorded in `specs/012-phase-8-9/logs/checkpoint-verdict.md`.

**Owns:** `core-engine/`, `core-network/`, `core-data/` (except
`EngineSettings.kt` — Settings lane owns that), `:harness` (test
only). **Must NOT touch `EngineSettings.kt` or `NeoState.kt`.**

## Lane NIA — new (this plan)

**Goal:** NIA bugs found and fixed. NIA = Neo Intelligence
Algorithm (deterministic + on-device learning, no LLM/cloud;
Settings toggle default OFF; OFF = safe fixed defaults).

**Work:**
1. Bug hunt first: locate the NIA implementation (the `:automation`
   module holds the gate + commands; the adaptive controller's home
   must be found by reading the module + the spec 011 Lane 6
   record), run the `:automation` suite, and review the NIA toggle
   wiring (`EngineSettings.niaEnabled`), the adaptive controller,
   and the health check. List every bug with the file/line and the
   observed behaviour before fixing.
2. Fix the whole batch at once. Respect the NIA rules (from
   `docs/reference/automation-design.md` + the NIA v2 research
   report): adaptive not fixed numbers, measurable, user control
   (destructive / mobile-data actions need explicit opt-in),
   low-end first, BBR is a scheduler signal only, never pacing.
   "World's first most intelligent" stays out of user-facing copy
   (ambition, not a verified fact). Do NOT build the NIA v2
   deferred items (kernel MPTCP, Multipath QUIC, hoster plugins +
   captcha) — they are DO NOT BUILD.
3. Verify: local compile green + the `:automation` suite green (or
   the exact remaining failures listed); NIA ON vs OFF behaviour
   verified by test (ON adapts, OFF uses safe fixed defaults).

**Owns:** `automation/` (the `:automation` module) and the NIA
settings UI wiring in `app/.../neo/` only where it touches NIA
(the NIA toggle). **Must NOT touch `EngineSettings.kt` keys
beyond reading `niaEnabled`, and must NOT touch the MCP/AI
(`AiSync`) code.**

---

## Integration (parent)

When all lanes report green: parent runs the VPS release build
(`:app:assembleRelease --no-configuration-cache`), verifies the APK
(apksigner v2, arm64-v8a + armeabi-v7a, size, version
1.0.0-beta.1), and hands it to the owner with the honest gaps list.
No GitHub push (owner deferred). The 1 GiB VPS run and the device
gate stay owner/parent-handled as before.

## Lane status

| Lane | Status | Since |
|---|---|---|
| BROWSER | running (coordinator 3635a588) | 14:33 PKT |
| SETTINGS | to be spawned (this plan) | — |
| ENGINE | to be spawned (this plan) | — |
| NIA | to be spawned (this plan) | — |
