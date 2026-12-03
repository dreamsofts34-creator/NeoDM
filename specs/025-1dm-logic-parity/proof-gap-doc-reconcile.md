# Doc reconciliation — Spec 025 (1DM logic parity), 2026-12-03

Doc-only lane (no production code, no test code, no push, no CI, no SSH/VPS).
Tree `~/workspace/project-neo`, main head `5dcac84d`, version 1.0.0-beta.6 build 8.
Scope: `1dm-parity.md` (checklist) + `plan.md` (batch map) only, plus this proof.
Clean-room rule stands; nothing here copies 1DM — only status words and counts changed.

## 1. Direct recount (Task 1) — the true total is 550, not 542 / 543 / 547 / 548

Method: a script counted every `| `-prefixed data line inside each `## §N`
span, excluding the table header row (`| Feature |`, `| Constraint |`,
`| # |`, `| Section |`), the `|---|` separator, and the `| **Total**` row.
The end coverage-count table sits inside §28's span in the file, so it was
excluded from the §28 count (its 30 rows are the table itself, not §28 items).
Every section was then also listed line-by-line and eyeballed (row first-cells
printed) for §3/§4/§9/§12/§13/§14/§27/§28 — no wrapped continuation rows exist;
each data row is exactly one `| `-prefixed line.

| Section | Counted | Section | Counted | Section | Counted |
|---|---|---|---|---|---|
| §0 | 9 | §10 | 6 | §20 | 7 |
| §1 | 38 | §11 | 13 | §21 | 16 |
| §2 | 23 | §12 | 15 | §22 | 11 |
| §3 | 29 | §13 | 13 | §23 | 8 |
| §4 | 37 | §14 | 11 | §24 | 12 |
| §5 | 25 | §15 | 12 | §25 | 7 |
| §6 | 14 | §16 | 22 | §26 | 18 |
| §7 | 57 | §17 | 9 | §27 | 9 |
| §8 | 10 | §18 | 9 | §28 | 8 |
| §9 | 40 | §19 | 13 | §29 | 49 |

How the total is reached: §0–§9 = 282; §10–§19 = 123; §20–§29 = 145.
**282 + 123 + 145 = 550.** Cross-checks, all verified by script after the edits:
- Checklist header total: 550. Checklist end-table: 30 rows summing to 550, Total row 550.
- `plan.md` batch-map table: 20 data rows summing to 550, Total row 550.
- `plan.md` coverage-audit table: 30 rows summing to 550, Total row 550.
- Staging cross-check: Beta.6 390 + Beta.7 126 + M 8 + §0 9 + §27 9 + §28 8 = 550.

### The 542 → 550 walk (every step evidenced in the proofs on disk)

| Step | Delta | Running total |
|---|---|---|
| 489 FEATURE_MAP items + 49 UX-audit additions (§29) | — | 538 |
| Audit-added rows: §26 D1 (progress stall), §14 D2/D3 (SSL bypass spend + `sslErrorUrls` cleanup) | +3 | 541 |
| Audit-added row: §14 revocability ("Ignore SSL errors" site-info row, F-APP-CHROME — never counted in any total bump) | +1 | 542 |
| Audit-added row: §4 Gap 16 ("Pending SW Prepared: take-for-URL", F-HANDOFF — filed under §9 by mistake in the audit doc; the row is at checklist L189, in §4) | +1 | 543 |
| Post-re-audit rows: §4 SW-trigger (L187), §4 multi-select (L188), §12 R3 (L410), §13 R1/R2 (L427–426) | +5 | 548 |
| Re-audit-omission rows added by this lane: §21 script-mode getters (grouped row, L561), §16 long-press-seek (L474) | +2 | **550** |

The header's old 542 was therefore right as a *total* only at the moment the
audit rows landed — and its §9/§4 attribution was already wrong then (it said
§9 41 / §4 34; the truth at that point was §9 40 / §4 35). The end table's old
Total of 547 was a plain arithmetic slip: its own per-section numbers already
summed to 548 before this lane's two new rows.

### Where this lane disagrees with the numbers in its own brief (recorded, not silent)

The brief carried the re-audit-time figures (total 543; E 34→35, G1 57→56,
H 52→53, G2 33→34; Beta.6 385). Those were correct **at re-audit time** and
are stale now: the five post-re-audit rows landed after the re-audit
(SW-trigger +1 §4, multi-select +1 §4, R3 +1 §12, R1/R2 +2 §13), so the
recount-verified figures are **E 37, G1 56, H 56, G2 34, Beta.6 390, total 550**.
This lane wrote the recount-verified numbers, not the brief's. Beta.6's own
walk: 380 (staging line) → 383 (audit rows D1 + D2/D3) → 385 (Gap 16 + §14
revocability) → 390 (the five post-re-audit rows). Beta.7: 124 → 126
(the two re-audit-omission rows, both Beta.7 scope).

### Settled disagreements (§3, §9, §27)

- **§3 = 29, not 28.** The tabs-crash re-audit (R6) and the coordinator's
  "count settlement" both claim 28. Direct count: 29 `| `-prefixed data rows,
  checklist L118–L146 (header L116 + separator L117 excluded — the separator
  is `|---|---|`, which does not match `^| `, so a hand count that subtracts
  "header + separator" from the pipe-line total gets 28 by mistake). The
  browser-core re-audit (the §3 span owner) also counted 29 total ("§3 28/29"
  = 28 of 29 verified), and the crash-hardening lane reported §3 = 29.
  Settled as 29; the header already said 29 and was correct.
- **§9 = 40, not 41.** F-HANDOFF's "§9 40→41" claim is wrong: no Gap 16 row
  ever landed in §9's table (§9 rows are L322–L361, 40 rows, all Batch G1).
  The Gap 16 row ("Pending SW Prepared: take-for-URL") is in §4 at L189.
  The tabs-crash R6 claim that "§9 was already 39" before F-HANDOFF is also
  wrong, and its "Gap 16 row present at line 185" citation points into §4's
  table (L187 is the SW-trigger row), which confirms the §4 filing.
  Settled as 40; the header's 41 was the misattribution.
- **§27 = 9, not 10.** The "10" claims (coordinator settlement; capture-downloads
  lane) counted the table header (`| Constraint | Status |`) as a row. The
  table has 9 constraint rows (L654–L662). Settled as 9; the header already
  said 9 and was correct.
- **§4 = 37** (34 → 37 = Gap 16 + SW-trigger + multi-select; the
  "Prepared → DownloadInfo" row L184 pre-existed as a Batch E/G1 row).
  **§12 = 15** (+R3), **§13 = 13** (+R1/R2), **§14 = 11** (+D2/D3 + revocability).

## 2. Row flips (Task 2) — each verified in code with a grep before flipping

No row's done/partial status was changed except the ones listed here.

| # | File:line | Row | Old → New | Code evidence (verified this lane) |
|---|---|---|---|---|
| R5/G-4 | `1dm-parity.md:441` | §14 Per-site `getHttpsEverywhere()` flag | partial → **done** | `fulguris-core/.../view/WebPageClient.kt:357-359` passes `httpsEverywhereForPage = { pageUrl -> domainSettings.httpsEverywhere(hostOf(pageUrl) ?: "") }` into the pipeline (step-6 hook, `RequestPipeline.kt:219`). (Re-audit cited :347-348; the code has drifted 10 lines since — same lambda.) |
| G-5 | `1dm-parity.md:543` | §20 row 4: `removeIdentifyingHeader` + `httpsEverywhere` per-site flags | not started → **partial** | `httpsEverywhere` half built: per-site field `feature-browser/.../BrowserChrome.kt:146` (+ `BrowserDb.kt:38,216`) and the pipeline consult above. `removeIdentifyingHeader` half NOT built per-site: only a global pref (`fulguris-core/.../FulgurisCorePreferences.kt:62`; `FulgurisBrowserHost.kt:790`, default false; `WebViewSettingsApplier.kt:343,359`). Remainder stays in Batch K4. |
| G-6 | `1dm-parity.md:605` | §24: 4 quick-settings tiles | not started → **partial** | 1 tile ships: `DownloadTileService` (pause/resume-all, Phase 3.12), declared in `app/src/main/AndroidManifest.xml:245`; sole file in `app/.../tile/`; exactly 1 `TileService` in the manifest; zero `TileInfo` hits in production code. Tiles 2–4 + `TileInfo` + settings screen missing; existing tile is a plain `TileService` (no `:IDMTileService` process, no `specialUse` type). |
| G-7 | `1dm-parity.md:610` | §24 flags row 9: `networkSecurityConfig`, `allowBackup`, legacy-storage flags | not started → **partial** | `allowBackup="false"` (`AndroidManifest.xml:107`) and `networkSecurityConfig="@xml/network_security_config"` (`:116`) ARE declared; `preserveLegacyExternalStorage` / `requestLegacyExternalStorage` absent; `usesCleartextTraffic` absent (correct). |
| G-8 | `1dm-parity.md:530` | §19 Find-in-page — verify `WebViewTextFindListener` semantics | partial — verify → **done** | `NeoState.rerunFindIfOpen()` (`app/.../model/NeoState.kt:1722`) called on tab switch (`FulgurisBrowserHost.kt:1198`, `onTabChanged`) and on page finish (`:1253`, `onPageFinished`). Test references exist (`NeoStateBrowserTest.kt`, `BrowserEdgeStateTest.kt`). Verification tick on existing tests, no new code. (Re-audit cited :1180/:1228 and `onPageStarted`; the code drifted — the second call now sits in `onPageFinished`, which still satisfies "re-run on navigation when open".) |
| §21 gate | `1dm-parity.md:563` | §21 Subdomain inheritance (`isUseForSubDomain()`) | done → **partial** | Walk-up IS live in both paths, but `isUseForSubDomain()` exists nowhere in code except the KDoc at `feature-browser/.../SiteSettingsResolver.kt:12` ("Batch J adds the `isUseForSubDomain` gate") — the only `isUseForSubDomain` hit in all `*.kt` files. A parent record therefore applies to subdomains unconditionally, where 1DM applies it only when the record opts in. Batch J owns the gate. |
| R4 | `1dm-parity.md:399` | §12 "Some flows open at `indexOfCurrentTab()` exactly (not +1)" | not started → **n/a** (with evidence) | FEATURE_MAP §12 (`FEATURE_MAP.md:369`) states only that "some flows" open at `indexOfCurrentTab()` exactly — it names none of them, so the claim "no NeoDM flow needs it" is unverifiable from the map. No behaviour evidence of a wrong placement exists (refresh opens at `START_OF_TAB_LIST`, an explicit placement choice, not exact-current). Re-open only if a decompile follow-up names the flows. |
| G-12 | `1dm-parity.md:500` | §17 System autofill wiring (`setSystemAutofillEnabled(pref)`) | not started → **n/a** (duplicate) | Duplicates §1 step 2, already done (2026-12-02; F-BROWSER-SETTINGS A7 split it into its own `autofillEnabled` pref). Batch K1 must re-scope this row to the password-manager pref explicitly before building, or leave it struck. |
| R-8 | `1dm-parity.md:561` (new row) | §21 Script-mode getters (6): `getAjaxOverrideMode()`, `getPopupOverrideMode()`, `getTextSelectionMode()`, `getViewportMode()`, `isWebSocketOverrideEnabled()`, `isResourceTypeHintsEnabled()` | — → **not started — Batch J** | Zero occurrences of any of the six names in §21's table (L545–564) — verified by grep. The names occur elsewhere only as §3 `JsBridge` methods / script-mode reads, never as per-site getters. Added as ONE grouped row, matching §21's established convention (its other rows group 11/10/19/9/3/10/4/11 getters each); §21 15→16, program +1. |
| G-11 | `1dm-parity.md:474` (new row) | §16 Long-press seek (press-and-hold on the player seeks; per-site `getOverlayLongPressSeek()`) | — → **not started — Batch I** | FEATURE_MAP §16 names "long-press seek" in the player feature set (`FEATURE_MAP.md:461`); the checklist had only the "Long-press labels" row + the getter inside the 12-getters row. Batch I Delivers already names it. §16 21→22, program +1. |

## 3. Plan-scope fixes (Task 3) — `plan.md`

| # | Location | Old → New |
|---|---|---|
| Counts | `plan.md:4-5` (sources line) | "542 rows — 489 + 49 + 4 audit-added rows: §26 D1 + §14 D2/D3 + §9 Gap 16" → "550 rows — 489 + 49 + 5 audit-added rows (§26 D1, §14 D2/D3, §14 revocability, §4 Gap 16 — filed under §9 by mistake in the audit doc) + 5 post-re-audit rows (§4 SW-trigger, §4 multi-select, §12 R3, §13 R1/R2) + 2 re-audit-omission rows (§21 script-mode getters, §16 long-press-seek)". |
| Counts | `plan.md:18,22` (staging) | Beta.6 "380 parity rows" → **390**; Beta.7 "124 parity rows" → **126**. |
| Counts | `plan.md:36,38,39,40,41,42` (batch map) | E 34→**37**, G1 57→**56**, G2 33→**34**, H 52→**56**, I 21→**22**, J 30→**31**; Total 542→**550**. |
| Counts | `plan.md:54` (drift note) | Replaced the "sums to 541, one short of 542 — one batch count is stale by 1 somewhere" note with the resolved drift: four stale counts (E −3, G1 +1, H −4, G2 −1 = −7) + two re-audit-omission rows (I +1, J +1); table now sums to 550. |
| Counts | `plan.md:61` (UX note) | "Beta.6 352 → 380 (+28); Beta.7 103 → 124 (+21); total 489 → 538" → "Beta.6 352 → 390 (+28 UX + 3 audit + 2 re-audit-count + 5 post-re-audit); Beta.7 103 → 126 (+21 UX + 2 re-audit-omission); total 489 → 550". |
| Counts | Batch Covers lines (`plan.md:200,250,297,332,381,435`) | E §4 34→37; G1 §9 41→40 (§9+§10 = 46); G2 §26 17→18 (§11+§26 = 31); H §12 14/§13 11/§14 10 → 15/13/11 (= 51); I §16 21→22; J §21-full 14 of 15 → **15 of 16** rows (= 26 + 5 UX). |
| Counts | `plan.md` coverage-audit table | §4 34→37, §9 41→40, §12 14→15, §13 11→13, §14 10→11, §16 21→22, §21 15→16 (and "A (1) + J (14)" → "A (1) + J (15)"); Total 542→550 (`plan.md:824`). |
| G-9 | Batch J UX-09 scope (`plan.md:460`) | "(search-by-image entry + suggestions toggle only — picker/dialog already ship)" → "(search-by-image entry only — picker/dialog + suggestions toggle already ship; gap audit G-9)". Evidence re-verified: `app/.../screens/SettingsScreen.kt:211` — `ToggleRow("Search suggestions", state.searchSuggestEnabled, …)`. |
| G-10 | Batch K3 (`plan.md:553,587`) | Covers "§19 (13 rows) + UX-04/05/38/39" → "+ UX-04/05/38/39/**40**"; exit criteria "all §19 rows + UX-04/05/38/39 ticked" → "+ UX-**40**". Table count (18) was already right. |
| G-14 | Batch K4 (`plan.md:597`) | Relay-decision bullet gains the composition sentence: step 18 already has a real producer — F-RELAY wires `relay = { request -> webResourceRelay.serve(request) }` into it (`WebPageClient.kt:367`), the §3.1 AJAX transport, with an explicit code comment that it is NOT K4's VPN relay (`WebPageClient.kt:360-366`). K4 adds its DNS/VPN gating so it composes with that serve path (gate first, then serve) — it must not replace or clobber the transport; the VPN/DNS relay decision and the AJAX relay transport stay separate layers. |
| G-16 | Batch L (`plan.md:645`) | Tiles bullet now reads "3 more quick-settings tiles (… — 1 tile, `DownloadTileService`, already ships; §24 row now partial, gap audit G-6)" + the adopt-or-diverge sentence: 1DM's tiles run in process `:IDMTileService` with `foregroundServiceType="specialUse"` while the shipped tile is a plain `TileService` — Batch L states whether the 4-tile build adopts the 1DM process/type shape for all four tiles (including retrofitting the existing one) or records a divergence with the reason. Batch L's manifest-target-values bullet also notes the G-7 partial (`allowBackup="false"` + `networkSecurityConfig` already exist; legacy-storage flags are Android 10/11-scoped, ignored at targetSdk 36 — record n/a, don't declare). |
| G-13 | Batch B (`plan.md:116`) + §28 handling row 2 (`plan.md:693`) | **CLOSED, not placed:** B4 surrogate/redirect factory built by the F-B4-SURROGATE lane (`SurrogateResponses` maps the 30 decoded filenames to catalog surrogates, wired as the pipeline's `staticUrlResponse`, `WebPageClient.kt:340`); the §2 step-3 row is done. No Beta.7 placement needed. The dex list's trailing '…' (more filenames may exist) is a future dex pass, not an unplaced batch. |
| Relay | Batch D (`plan.md:186`) + Batch J (`plan.md:454`) | Relay activation recorded **CLOSED** 2026-12-03 (relay-activation + host-line lanes; re-audit R-2/R-3): per-site `SiteSettings.ajaxOverrideMode` (default 1) persisted in `BrowserPrefsStore`, read by `DomainSettings.getAjaxOverrideMode`, production host override in `FulgurisBrowserHost.NeoDomainSettings` (:931-932) — the relay is no longer inert in production. **Batch J still owns the per-site UI for the mode field** (added to Batch J's UI scope, with the `isUseForSubDomain()` gate and the six script-mode getters). NOT K4's VPN relay — no VPN/DNS touched. |

## 4. What I could NOT settle (evidence gaps — recorded, not picked silently)

1. **§3's 28 → 29 transition timing.** The count itself is settled (29, see §1).
   What is not provable from the files: *when* the 29th §3 row arrived.
   `proof-gap-audit.md` says "one row landed from a sibling lane after the
   re-audit", but the browser-core re-audit (the §3 span owner, landed the same
   hour as the tabs-crash re-audit) already counted 29 total — so the
   tabs-crash lane's "28" reads more like a hand miscount than a row landing.
   There is **no `.git` directory under `~/workspace/project-neo`**, so no
   commit history exists to check which lane added which row when. The
   542→550 walk in §1 is therefore reconstructed from the proofs' own
   at-the-time counts (which are mutually consistent), not from version
   history. If the parent wants the archaeology proven, it needs the repo
   history, not another recount.
2. **Re-audit line-number drift.** Three cited code locations have moved since
   the re-audit wrote them (WebPageClient :347-348 → :357-359; host
   :1180/:1228 → :1198/:1253 with the second call in `onPageFinished`, not
   `onPageStarted`; BrowserChrome :123-124 → :145-146). Every flip above was
   verified at the *current* lines, so no status depends on the stale numbers
   — but any future lane re-checking these rows should use the current lines
   in the table above, not the re-audit's.
3. **Nothing else is open.** Every other count and row in the brief was
   verifiable from the files themselves and is settled above. No row's
   done/partial status was changed except the eight flips + two additions in §2.

## 5. Files changed (docs only)

- `specs/025-1dm-logic-parity/1dm-parity.md` — header counts + recount note,
  8 status flips (§12 R4, §14 httpsEverywhere, §19 find-in-page, §20 row 4,
  §21 subdomain, §24 tiles, §24 flags row 9, §17 autofill), 2 new rows
  (§16 long-press-seek, §21 script-mode getters), end-table counts.
- `specs/025-1dm-logic-parity/plan.md` — sources line, staging, batch map,
  drift note, UX note, 6 Covers lines, Batch B (G-13), Batch D (relay),
  Batch J (UX-09 + relay UI + gate/getter ownership), Batch K3 (UX-40),
  Batch K4 (G-14), Batch L (tiles + G-16 + G-7), coverage-audit table,
  §28 handling row 2.
- `specs/025-1dm-logic-parity/proof-gap-doc-reconcile.md` — this file.
- No production code, no test code, no other file touched. No push, no CI, no SSH/VPS.
