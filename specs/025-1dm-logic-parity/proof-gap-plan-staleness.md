# Proof — plan staleness fixes F-1–F-5 (Spec 025)

Date: 2026-12-03 ~08:45 PKT. Docs-only lane. Tree at main head `5dcac84d`,
version 1.0.0-beta.6 build 8. Only `plan.md` edited (text only); no
checklist row status changed, no production or test code touched, no
push, no CI, no SSH/VPS. G-15 dead-code remnants untouched (out of scope,
recorded non-gate cleanup).

Source: `proof-final-reaudit-settings-misc.md` (F-1–F-5, all class (d)
P2). Every finding was re-verified in `plan.md`, `1dm-parity.md`, and
the cited code before editing — **all five findings were correct as
stated; none was wrong.**

## Verification summary (before editing)

| Item | Verified |
|---|---|
| F-1 | Checklist §17 row 7 (`1dm-parity.md:500`) is `n/a — duplicates §1 step 2 (already done … A7 split it into its own `autofillEnabled` pref)`; plan Batch K1 Delivers still listed "system autofill wiring (`setSystemAutofillEnabled`)" as a deliverable. ✓ |
| F-2 | Find-in-page row `done` (`1dm-parity.md:530`): `NeoState.rerunFindIfOpen()` at `NeoState.kt:1722`, called on tab switch (`FulgurisBrowserHost.kt:1198`) and on page finish (`:1253`) — both call sites confirmed in the tree. `OmniboxBar.kt` exists (`app/.../screens/OmniboxBar.kt`) and search suggestions ship (spec 023 B-05, per re-audit). Plan Batch K3 still listed both as builds. ✓ |
| F-3 | `WEBRTC_GUARD_SCRIPT` at `DocumentStartScripts.kt:1256`, added to every combined script at `:1337` — confirmed in the tree. Plan Batch I exit criteria still read "Batch I owns the injection, Batch D did not deliver it". ✓ |
| F-4 | Checklist §20 row 4 (`1dm-parity.md:543`) is `partial`: `httpsEverywhere` half built (field `BrowserChrome.kt:146`, pipeline consult `WebPageClient.kt:357-359` — confirmed in the tree); `removeIdentifyingHeader` per-site not built. Plan Batch K4 listed both flags as to-build with no note. ✓ |
| F-5 | `grep` of `plan.md` for `A7` / `A14` / `autofillEnabled` / `savePasswords` / `global JS` returned zero hits before editing (confirmed). The knowledge lives only in checklist §1 rows: step 2 (`1dm-parity.md:60`, A7 split) and step 12 (`:70`, `savePasswordsEnabled`) and step 13 (`:71`, A14 reload nuance unimplementable without a global JS pref). ✓ |

## Changes (all in `specs/025-1dm-logic-parity/plan.md`)

### F-1 — Batch K1 re-scoped (also covers the F-5 K1 sentence)

Section: Batch K1 Delivers, save/update-prompt bullet.

- Old: "Save/update prompt (per-site `passwordSaveUpdatePromptEnabled`) + master per-site `passwordManagerEnabled` toggle; system autofill wiring (`setSystemAutofillEnabled`)."
- New: same prompt + toggle sentence, then: "System autofill wiring (`setSystemAutofillEnabled`) is NOT a K1 deliverable — it duplicates §1 step 2, already done (re-audit G-12; checklist §17 row 7 is n/a). K1 builds only the password-manager pref explicitly, distinct from §1 step 2's own `autofillEnabled` pref (re-audit A7 split: `autofillEnabled` is separate from step 12's `savePasswordsEnabled`)."
- Effect: G-12 now fully closed (checklist struck + plan re-scoped). A K1 lane can no longer rebuild §1's wiring, and the A7 pref split is now stated in the plan.

### F-2 — Batch K3 find-in-page + search view → verify-and-tick

Section: Batch K3 Delivers, text-viewer / URL-mapping bullet.

- Old: "… find-in-page verification (`WebViewTextFindListener` semantics); search view (`ESearchView` equivalent — OUR omnibox search UI); …"
- New: "… find-in-page — ALREADY DONE in Beta.6 (re-audit G-8) — K3 only verifies the existing implementation (`NeoState.rerunFindIfOpen()`, `NeoState.kt:1722`, called on tab switch and on page finish, `FulgurisBrowserHost.kt:1198`/`:1253`) and ticks the row, no new code; search view — verify-and-tick only: `OmniboxBar` + search suggestions already ship (spec 023 B-05), K3 builds no second search view; …"
- Effect: G-8 now fully closed (checklist ticked + plan updated). No change to batch counts: both rows were already counted in K3's 18; the rows stay ticked/verified rather than built.

### F-3 — Batch I exit criteria corrected

Section: Batch I exit criteria.

- Old: "… WebRTC leak guard injection verified (flag → injected `RTCPeerConnection` guard — gap audit L-5/A3: Batch I owns the injection, Batch D did not deliver it); …"
- New: "… WebRTC leak guard injection — ALREADY BUILT (F-SCRIPTS: `WEBRTC_GUARD_SCRIPT`, `DocumentStartScripts.kt:1256`, added to every combined script at `:1337`) — Batch I owns only the player page-side script; the guard inside it is verified against the existing injection, not re-built; …"
- Note: Batch I Delivers' "page-side script (OUR OWN JS: WebRTC leak guard + PDF `<object>` guard + accept-language caching)" bullet was left unchanged — it names the player script itself, which Batch I still owns; only the exit criterion wrongly claimed the injection.
- Effect: a Batch I lane can no longer close without the player script while re-verifying an injection that already ships.

### F-4 — Batch K4 httpsEverywhere half annotated

Section: Batch K4 Delivers, per-site-flags bullet.

- Old: "`removeIdentifyingHeader` + `httpsEverywhere` per-site flags."
- New: "Per-site `removeIdentifyingHeader` flag only — the `httpsEverywhere` half already ships (per-site field + pipeline consult, `WebPageClient.kt:357-359`; checklist §20 row 4 is partial, re-audit G-5); K4 builds only per-site `removeIdentifyingHeader`."
- Effect: G-5 now fully closed (checklist partial + plan annotated). K4 scope unchanged in count (7 rows); only the to-build half is named.

### F-5 — A7/A14 compositions now stated in the plan

Batch J — new bullet added to Delivers (before the tri-state migration
bullet):

- New: "Open question (checklist §1 step 13, re-audit A14): 1DM's global JS pref wins over the per-site setting on reload — unimplementable without a global JS pref, which NeoDM does not have (per-site `javaScriptEnabled` only). Batch J must decide: add a global JS pref (`cb_javascript`, default true) so the reload nuance can be implemented, or record per-site-only behaviour as an accepted divergence — record the decision before building, do not pick one silently."
- Batch K1 — the F-1 edit above carries the K1 sentence: K1 builds only the password-manager pref explicitly, distinct from §1 step 2's `autofillEnabled` (A7 split from step 12's `savePasswordsEnabled`).
- Effect: `plan.md` now has hits for `A7`, `A14`, `autofillEnabled`, `savePasswords`, and `global JS` (previously zero). **No decision was invented**: the global-JS-pref question is left open for Batch J with both options stated; the K1 pref wording follows the checklist row's own instruction ("re-scope … to the password-manager pref explicitly").

## Not settled / open

- **F-5 Batch J decision itself (genuinely open):** whether Batch J adds a global JS pref or records per-site-only behaviour as an accepted divergence. Deliberately not decided in this lane — it is Batch J's call (or the owner's), and the plan now records it as an open question with both options. Evidence gap: none in the docs — the checklist §1 step 13 row states the nuance is unimplementable without the pref; no owner decision on record either way.
- **Batch counts unchanged:** no row ownership or batch count changes — F-1–F-4 re-scope wording only, F-5 adds decision text. Batch map (550) and staging (Beta.6 390 / Beta.7 126) unaffected; not re-recounted here (out of scope, unchanged by these edits).

## Scope compliance

- Edited file: `specs/025-1dm-logic-parity/plan.md` only.
- Not touched: `1dm-parity.md` (no row status changed), any production
  or test code, G-15 remnants (`DownloadStatus.MCP`, `BrowserEngine.kt`
  KDoc, ui-v2 strings, Firebase TODO).
- No push, no CI, no SSH/VPS.
