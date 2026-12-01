# Spec 017 — Beta download engine fix + Debug logs section in Settings

Status: written 2026-12-01 ~07:42 PKT by parent. Two lanes: DOWNLOAD (Bug 3) and LOGS (debug logs section). Both feed the next Beta bug-fix build (with spec 016 browser + panel).

## 0. Owner report (2026-12-01 07:40 PKT)

"Ek kam aur hai download engine kaam ni kr rha kuxh b download ni hota. App storage ki permission hi ni leti, ye b 1dm se dekho aur wohi logic use kro permission k liye. Aur iss beta build ma Settings ma debug logs section add kro, taa k error ma asani ho, copy, txt save ka option b dena, aur poori debugging issi ma ho, iss se tum ko madad mile gi."

## §1 Bug 3 — downloads don't work at all

**Verified parent facts (2026-12-01, code, not guesses):**
- The app manifest declares NO storage permission: no `WRITE_EXTERNAL_STORAGE`, `READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`, or `MANAGE_EXTERNAL_STORAGE`. Present: FOREGROUND_SERVICE (+ DATA_SYNC), RUN_USER_INITIATED_JOBS, SCHEDULE_EXACT_ALARM, RECEIVE_BOOT_COMPLETED, INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS, CAMERA, RECORD_AUDIO, ACCESS_FINE_LOCATION/COARSE_LOCATION.
- The only runtime permission requests in the app are camera (`OnboardingHost.kt`, `QrScanner.kt`).
- Whether the missing permission is the actual cause is NOT proven. The download path may fail silently elsewhere (engine start, file location, error surfacing). Diagnose first, then fix.

**Reference (verified):**
- Fulguris (`fulguris-core-architecture.md:556-557`): Tiramisu+ needs no storage permission; older Android requests `READ/WRITE_EXTERNAL_STORAGE` via `PermissionsManager` first, then `doDownloadStart`. Use this as the reference implementation shape.
- 1DM: the 1DM research report has NO storage-permission notes. Check 1DM's public FAQ/docs (and, if accessible, its Play listing/help) for its permission behavior; if nothing authoritative is found, say so and use the Fulguris shape.

**Diagnosis (do this before writing the fix):**
1. Trace the download path end to end on the real code: add download (UI) → engine start → file write → progress → completion. Find the exact step that fails or stalls.
2. Where do files go (storage location)? Is the location reachable and visible to the user? What happens on a write failure — is any error surfaced (row state, toast, log), or is it silent?
3. What does the engine do when the permission/state it needs is missing? Reproduce the failure in a unit test (a download that cannot write must surface an error, not hang silently).

**Fix:**
- 1DM/Fulguris permission logic: request storage permission at download time (not at first launch), with the API-level split (API 33+ / Tiramisu+: no storage permission needed — MediaStore path; API 29–32: request `WRITE_EXTERNAL_STORAGE` before starting the download).
- Denial handling: explain why the permission is needed, re-ask once, then offer a deep-link to the app's Settings page when permanently denied ("don't ask again").
- SAF folder fallback if the public location is not writable (pick a folder; the engine writes there).
- Failures must be visible: the download row shows an error state and a toast appears; a download never hangs silently.
- Keep the fix minimal and honest: no fake "downloading" state, no mock permission.

## §2 Debug logs section in Settings

**What it is:** a "Debug logs" section in Settings, and the single place for debugging. Purpose: the next device bug comes back with logs attached, so the parent can diagnose from the owner's phone.

**Capture:**
- In-memory ring buffer (last ~500 lines) + a rotating log file (e.g. 1 MB, keep 1–2 files).
- Log levels (Verbose/Debug/Info/Warn/Error) and tags (engine, browser, network, download, ui, settings).
- Device + app info header at the top of any export: app version + versionCode, Android version + API level, device model, ABI.
- Wire the engine's key events into it: download start/progress/error/completion, network changes, browser errors, permission outcomes. A download failure must show up here.

**UI (Settings → Debug logs screen):**
- Log list with level filter + tag filter (and search if cheap).
- Copy button (copies the visible/all logs to the clipboard).
- Save as .txt (saves to Downloads via MediaStore, or a share sheet — pick the one that works on API 29–36).
- Clear button.
- Keep the UI minimal and professional English (per the Settings copy rule: no extra labels, no long explanations).

**Scope:** logs only. No remote upload, no auto-send, no analytics. The user copies/saves and shares the file himself.

## §3 File ownership (disjoint from the BROWSER lane)

- DOWNLOAD lane: `core-engine` download path (EngineImpl, storage), `app/.../AndroidManifest.xml` (storage permissions only), the permission request flow (new file + wiring at the download-start path), DownloadsScreen/NeoViewModel download-start wiring only. Must NOT touch: `NeoBrowser.kt`, `Overlays.kt`, `TabDrawer.kt`, `BrowserScreen.kt`, `NeoState` BROWSER fields, `NeoDmApp.kt` browser hosting, Settings screens.
- LOGS lane: new logging infra (new files), `SettingsScreen.kt` (add the Debug logs section), a new `DebugLogsScreen.kt`, `NeoState` LOG fields only, `NeoViewModel` log wiring only. Must NOT touch: browser files, panel files (DownloadsScreen/NetworkDiagram), the download engine.
- Both lanes: no SSH/VPS, no GitHub push, final report AS the response. If a lane's work needs a file another lane owns, it says so in its report instead of editing it.

## §4 Proof

- `:app:compileDebugKotlin` green with the lane's changes in place.
- New tests: permission flow (API-level split, denial, deep-link) + log capture (ring buffer, file rotation, export header, copy/save).
- Full `:app:testDebugUnitTest` green — run after the BROWSER lane lands compilable code (the suite is currently blocked by its in-progress refactor); report the numbers from the run, not from memory.
- No live device/emulator proof exists here; the owner's Poco M3 is the proof for the rendered result.

## §5 Honest gaps

- The exact on-device failure for Bug 3 is unknown until the owner reproduces it on the new build — the debug logs section exists precisely to capture it.
- 1DM's exact permission behavior is not yet verified from a public source; the lane reports what it found (or that it could not be verified) and uses the Fulguris shape.
