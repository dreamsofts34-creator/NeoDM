# Beta.6 phone verdict — FAILED (2026-12-03 13:52 PKT, Poco M3)

Owner tested the rebuilt Beta.6 (md5 495e76bb, CI green, crash fix + all 80 gap fixes).
Verdict: **FAILED — the fixes did not hold on the phone.**

## Bugs noted (owner's words)

1. **B-1 — Browser still crashes on search.** Search karte hi crash; koi tab open nahi hota.
   (Same crash as the 04:16 PKT report. The 04:53 crash fix — fail-open
   intercept guard + SafeMode drop-crashed-tab — did NOT stop it on the phone.)
2. **B-2 — UI/UX flow very bad.** Owner: "Ui ux flow b bohat kharab hai."
3. **B-3 — Downloads never start.** Download start hi nahi hota — **direct link se bhi nahi.**
   (Not a sniffer/capture problem: even a direct link never starts a download.)

## What this means

- Unit-test green (106/0 app, 126/0 feature-downloads, CI green) does NOT prove
  phone behaviour. The crash and the download failure are both in paths the
  tests cannot reproduce (real WebView + real network + real device state).
- Still missing: owner's Debug-logs export (Settings → Debug logs → save as .txt)
  and/or logcat for the search crash. Asked for it 13:53 PKT.

## Owner order — CORRECTED (13:58 PKT)

**NOT copy-paste.** The owner clarified: "Mene full code copy paste krne ko ni kahan
balke problems dhondho hamare ma" — and: "1dm ka full source parho smjo aur phir
dekho k hamare ma kya galti thi." So: read + understand 1DM's full source, then
find what is wrong in OUR code (compare our paths against 1DM's logic, find
every divergence, fix in our own code). The Lightning-rebuild pivot lane was
stopped immediately. A failure-based problem-finding audit lane is running
instead (tracker: `proof-phone-failure-audit.md`).

## Audit findings (2026-12-03, failure-based audit — owner correction: find OUR problems, 1DM as reference, no copy-paste)

Tracker: `proof-phone-failure-audit.md` (this file's parent dir). Per-lane proofs:
`proof-phone-failure-crash.md`, `proof-phone-failure-download.md`, `proof-phone-failure-ux.md`.
No code pasted from 1DM; no base swap; the Lightning-rebuild pivot lane was stopped.

### B-1 — search crash: mechanism proven, exact line NOT proven
- **P0-1:** `markCleanStartup()` only ran on page finish, but the home tab never
  finishes a page → `lastStartCrashed` stuck true forever → tab dropped on EVERY
  start. Fixed (mark clean in `notifyTabViewInitialized`).
- **P0-2:** crash is upstream of the 04:53 guards — unguarded `createWebView()` via
  thaw + live `webView!!` NPE in `onTabChanged`. Fixed (try/catch thaw + failure
  dialog, null-check).
- **P1-4:** persisted `-1` recent-tab indices defeated the crash-loop drop. Fixed.
- **P0-3 (suspect, NOT proven):** ~20 unguarded WebSettings calls in `loadUrl` on
  first real navigation. Now `runCatching`-guarded + logging.
- Verified: :fulguris-core 21/21, :app 67/67, :feature-browser compile green.
- Still needs: phone verdict on the fixed build + Debug-logs export / logcat for the
  exact throwing line.

### B-3 — downloads never start: NO deterministic root cause found in the tree
- Happy path is code-sound; failure must be phone-state-dependent.
- **P0 fix:** the hand-off (`resolveDownload` / `resolveRefreshCapture` /
  `onOverlayVideoPlayerDownload`) was unguarded — any exception killed it SILENTLY
  (no toast, no editor, no row). Now try/catch + "Could not start download" toast
  + `NeoLog.e` ("Download hand-off failed"). **P1 fix:** premature "Download
  started" toast removed.
- Verified: 90/0 (Handoff 52, Editor 38).
- Still needs: phone check on the next build + Debug-logs export after tapping a
  direct link.

### B-2 — UI/UX flow: 5 P0 fixes
- **F-1:** every download start / tab switch destroyed the browser page (`go()`
  cleared `pageUrl`). Fixed — page preserved.
- **F-2:** storage-permission denial dead-ended the download (Poco M3 API 29/30).
  Fixed — held start retained, Settings round-trip resumes.
- **F-3:** bulk import lost all but the last link. Fixed — `pendingWarnUrlQueue`.
- **F-4:** warn dialog named an anonymous "this download". Fixed — names the file/count.
- **F-5:** blocked-download notice never rendered. Fixed — `BlockedDownloadSnackbar`.
- Verified: 175/0 one fresh run. **P1 open (owner call):** launch on Downloads vs. browser.
- Still phone-only: manual checks M-1–M-6 in the UX proof.

### Overall still unverified
Phone verdict on a build with these fixes; exact search-crash line (needs Debug
logs / logcat); exact download blocker on the phone (needs Debug logs after a
direct-link tap). Nothing pushed, no CI run — parent does ONE push + ONE CI.
