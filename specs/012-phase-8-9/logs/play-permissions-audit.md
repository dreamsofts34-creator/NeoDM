# Play Permissions Audit — NeoDM (spec 012, US-8.8 / FR-820)

**Date:** 2026-11-30 | **Lane:** 8.3/8.5 (T030) | **Scope:** all manifests in the tree
**Method:** every `AndroidManifest.xml` read; every `<uses-permission>`,
`<uses-feature>`, `<service android:foregroundServiceType>`, and exported
component listed. Forbidden names grepped across the whole source tree
(`MANAGE_EXTERNAL_STORAGE`, `AccessibilityService`,
`REQUEST_INSTALL_PACKAGES` — zero hits outside `specs/`).

## 1. Where permissions live

All permissions are declared in exactly one file:
`app/src/main/AndroidManifest.xml`. Every feature/library module manifest
(`feature-browser`, `feature-downloads`, `feature-extractor`,
`core-engine`, `core-runtime`, `core-network`, `core-data`, `automation`,
`feature-torrent`, `macrobenchmark`) declares **no** permission. `:mcp` has
no manifest. There is one merged manifest to declare on Play.

## 2. Permission table

| Permission | Type | Justification | Play declaration note |
|---|---|---|---|
| `INTERNET` | Normal | The core function: fetch files from URLs the user provides. | Normal; no runtime prompt. |
| `ACCESS_NETWORK_STATE` | Normal | 2.11 network policy: registers a `ConnectivityManager` default-network callback to gate downloads on network state (Wi-Fi-only, metered). | Normal; no runtime prompt. |
| `FOREGROUND_SERVICE` | Normal | Base permission for the download foreground service. | Required to declare `FOREGROUND_SERVICE_DATA_SYNC`. |
| `FOREGROUND_SERVICE_DATA_SYNC` | Normal | The one FGS type used: `DownloadService` (`dataSync`) for long downloads. | **FGS declaration required on Play**: type `dataSync`, purpose "long-running downloads the user started". Demo video required by Play for FGS declarations — record with the submission (see §4). |
| `RUN_USER_INITIATED_JOBS` | Normal (API 34+) | 2.8 UIDT job: a user-initiated job that keeps transferring after the user acts. Granted at install. | Normal; no runtime prompt. |
| `SCHEDULE_EXACT_ALARM` | Special | 2.8 exact-alarm rung: the scheduler's exact start, user-granted in system settings (the app never requests `USE_EXACT_ALARM`, the alarm/clock-only permission — see §3). | Special-access declaration; the app guides the user to system settings instead of requesting it directly. |
| `RECEIVE_BOOT_COMPLETED` | Normal | 2.8 boot receiver: re-schedules the last chunk + posts a resume notification after reboot. Never starts a download. | Normal; no runtime prompt. |
| `POST_NOTIFICATIONS` | Runtime (API 33+) | Download progress / link-expired notifications. Denied = silent no-op. Requested once, in onboarding. | Runtime; user-grantable, deniable without breakage. |
| `CAMERA` | Runtime | 4.7 web platform: the in-app browser lets a website request the camera (e.g. video call, QR scan) — per-site, runtime-granted, never assumed. `WebPlatform.SitePermission.CAMERA`. | Runtime; only requested when a site asks, in the browser. |
| `RECORD_AUDIO` | Runtime | 4.7 web platform: same as camera, for microphone (`SitePermission.MICROPHONE`). | Runtime; per-site, in the browser only. |
| `ACCESS_FINE_LOCATION` | Runtime | 4.7 web platform: a website can request precise location (`SitePermission.LOCATION`). | Runtime; per-site, in the browser only. |
| `ACCESS_COARSE_LOCATION` | Runtime | Lint requires COARSE alongside FINE. Same per-site browser use. | Runtime; per-site, in the browser only. |
| `com.dreamsofts.neodm.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Signature (custom) | Gate fix 2026-11-28: `DownloadNotifications` registers its pause/cancel receiver with `RECEIVER_NOT_EXPORTED`; androidx.core throws unless the app holds this permission. Defined + requested by the app itself; only this app can hold it (`protectionLevel="signature"`). | App-internal; not a Play declaration. |
| `android.hardware.camera` (`uses-feature`, `required="false"`) | Feature | The CAMERA permission implies a camera hardware requirement on ChromeOS unless declared not-required. The app works without a camera. | Declared not-required so the app stays installable on camera-less devices. |

## 3. Forbidden — confirmed absent

| Forbidden item | Evidence |
|---|---|
| `MANAGE_EXTERNAL_STORAGE` (all-files access) | Zero hits in any `.xml`/`.kt` outside `specs/`. The app publishes through `MediaStore.Downloads` (scoped storage, API 29+ needs no storage permission). |
| `AccessibilityService` | Zero hits in any `.xml`/`.kt` outside `specs/`. No accessibility service is declared or used. |
| Executable-code download | No code downloads, loads, or executes remote code. Filter lists / site extractors are data shipped with the app, never remote code. No `REQUEST_INSTALL_PACKAGES`. (Note: the manifest's `VIEW` intent filter claims `application/vnd.android.package-archive` (`.apk`) as a *downloadable file type* — downloading an APK file is not installing it, and the app does not install packages.) |
| `USE_EXACT_ALARM` (alarm/clock-only) | Absent. Enforced by `ForbiddenPermissionsTest` (`app/src/test/.../execution/ForbiddenPermissionsTest.kt`), which greps `app/src`, `core-engine/src`, `core-runtime/src` for the forbidden names. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Absent. Same test enforces it; the user is guided to system settings instead. |

Note on the 2.8 test's scope: `ForbiddenPermissionsTest` greps for
`USE_EXACT_ALARM` + `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (the 2.8 pair).
`MANAGE_EXTERNAL_STORAGE` / `AccessibilityService` absence was verified
by a separate whole-tree grep for this audit (zero hits); it is not
covered by that test. If Play ever flags either name, add it to the
test's forbidden list.

## 4. Foreground-service declaration (Play)

- **One FGS type: `dataSync`** (`DownloadService`, not exported).
  `specialUse` is **not** declared. The MCP/remote server runs
  app-open only in v1.2 with no `specialUse` FGS
  (`mcp/.../McpServer.kt` KDoc — named Phase 7 follow-up). If a later
  release declares `specialUse` for the MCP server, this audit must be
  updated and the declaration justified then — never silently.
- **Demo video:** Play requires a demo video for FGS declarations.
  Record with the submission: a screen recording of a download
  running in the background with the persistent notification.
  (Video to be captured from the release build; not in this repo.)

## 5. Exported components (for the declaration review)

| Component | Exported | Notes |
|---|---|---|
| `MainActivity` | Yes | LAUNCHER + `SEND` (share target) + scoped `VIEW` (downloadable file types only; every `VIEW` is gated through `ViewTarget` before the Add sheet opens). |
| `DownloadService` (FGS `dataSync`) | No | — |
| `DownloadJobService` (UIDT) | No | Bound by the system (`BIND_JOB_SERVICE`). |
| `BootReceiver` | Yes | `BOOT_COMPLETED` only — a protected broadcast only the system can send. |
| `ExactAlarmReceiver` | No | Explicit `PendingIntent` target. |
| `DownloadTileService` (Quick Settings tile) | Yes | Bound by the system. |
| `DownloadsWidgetReceiver` | Yes | `APPWIDGET_UPDATE` only. |
| `BrowserService` / `BrowserActivity` (`:browser` process) | No | Started lazily when the user opens the browser. |

## 6. Verdict

The audit passes FR-820's bar: every permission and the single FGS type
is listed with its justification, and the forbidden three are absent.
Open items: the FGS demo video (capture from the release build) and the
`specialUse` question for the v1.2 MCP server (Phase 7 follow-up, not
declared now). Neither blocks the audit document; both block the Play
submission until resolved.
