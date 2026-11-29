# Feature Specification: Phase 3 — App Shell, Downloads UI, Queues, Scheduler

**Feature Branch**: `009-phase-3-ui`

**Created**: 2026-11-27

**Status**: Draft

**Input**: User description: "Phase 3 spec — app shell, downloads UI, queues, scheduler, history, post-processing, quick surfaces, power features"

**Sources**: `docs/plan.md` §3.1–§3.14 (Rev 3, final 2026-11-25) + §8.3 (release train), `docs/architecture.md` §1.4, §1.8, §1.9, §3, §4, §13, §14, `docs/features.md` (v1/v1.0/v1.1 rows), `docs/review.md` G-04, G-06, G-11, G-13, G-15, G-25, G-32–G-37, `.specify/memory/constitution.md`, `design-tokens.md`. Builds on Phase 1 (spec 003), Phase 2.1–2.3 (specs 004–006), Phase 2.4 (spec 007), and Phase 2.5–2.13 (spec 008). Consumes the Phase 3 handoffs in `specs/008-phase-2-5-to-2-13-combined/logs/handoffs.md` §4–§6.

**Workflow (owner decision 2026-11-27 — full-phase build, then one test pass; fast workflow, 24h deadline)**: 3.1–3.14 are built together under this one combined spec + plan (no separate pipeline per micro-phase), implemented in per-user-story chunks with **compile checks only**. Testing happens once, after the full phase: one verification gate + one proof report for Phase 3. Test names attribute failures to their micro-phase (e.g. `QueueHarnessTest` = 3.4, `SchedulerTest` = 3.5). There is **no per-micro-phase proof.md, no per-micro-phase suite run, and no per-micro-phase gate** in this spec. The success criteria below are proven in that combined pass, not earlier. Release slicing (Alpha = 3.1–3.10; v1.0 = 3.11–3.13; v1.1 = 3.14, plan §8.3) is a release concern, not a build gate — the build order below is dependency order, and the gate covers the whole phase.

## Scope boundary — what this combined spec is and is not

This spec turns the proven Phase 2 engine into an app a person can use: a link arrives (share, paste, chooser, clipboard prompt) and becomes a probed download with a name, a folder, and a queue (3.1); downloads live in a real list with branches and categories instead of a debug readout (3.2); each download has a detail screen and honest notifications (3.3); queues decide how many files run at once and in what order, from the database, not from memory (3.4); a scheduler opens windows and honours data caps instead of promising exact minutes the platform cannot keep (3.5); Settings writes every hook Phase 2 left behind, and secrets live behind Keystore + Tink (3.6); the speed cap lifts only when the user is truly away, by a signal Android can actually see (3.7); links arrive in bulk and act in bulk through one command layer (3.8); first run explains itself, including the battery guidance the platform forces on us (3.9); history is searchable and storage is manageable (3.10); a finished file can be verified, extracted, previewed, and watched while it still downloads (3.11); the app is reachable from a share target, a clipboard prompt, a Quick Settings tile, and a home widget (3.12); the app is themeable, RTL-safe, accessible, and lockable (3.13); and power users get per-download and per-site control without a second app (3.14).

It does **not** build:

- **The browser (Phase 4).** No WebView, no tabs, no omnibox, no sniffer, no grabber. The only browser-adjacent surfaces here are the intake ramps (share intent, `ACTION_VIEW` chooser, clipboard prompt) and the expired-link refresh *trigger* — the refresh flow itself runs through the Phase 2 `LinkRefresher` contract, and the in-app browser that will host it is Phase 4. A link that needs a browser to resolve is never silently web-viewed here.
- **Extraction (Phase 5).** No HLS/DASH parsing, no remux, no site extractors. 3.11's "preview" plays a finished (or sequentially downloading) file with Media3; it does not resolve streams. 3.11's "extract" unpacks archives that are already files on disk.
- **NIA adaptive policy (Phase 6.1/6.4) or the duplicate hash index (Phase 6.3).** 3.10's history search uses a local FTS index over names/URLs; the SHA-256 `hash_index` for duplicate warnings is Phase 6.3's table and is not built here. 3.10's duplicate cleanup uses name+size only (see Decision 3.10-2). 2.6's `host_history` is read-only here — no Phase 3 writer touches a learned limit.
- **MCP / remote control (Phase 7).** No MCP server, no remote server, no pairing. But see Decision 3.8-1: Phase 3 **builds** the `DownloadCommands` layer in `:automation` that Phase 7 later exposes — the layer is a Phase 3 deliverable, not a Phase 7 prerequisite the UI waits for.
- **Torrent (Phase 9).** No magnet/`.torrent` intake, no torrent UI. A magnet link or `.torrent` file offered to the app gets a clear "not supported yet" answer, never a silent failure and never a fake queue entry.
- **A second downloads list, a second settings store, or a second scheduler.** One list (Room `observeAll`), one settings store (`EngineSettings` + the new Phase 3 keys), one scheduler (the 2.8 ladder + the 3.5 window tables). The debug screens (`DebugDownloadScreen`, `HealthScreen`, `SelfHealActivityScreen`) are replaced by the real surfaces below and leave the release navigation; the macrobenchmark that drives the debug screen is re-pointed (T011).
- **Silent background clipboard monitoring, AccessibilityService link interception, `MANAGE_EXTERNAL_STORAGE`, or a YouTube downloader.** All prohibited by decision or by Play policy; none is built, and no task wires one.

**Terminology (canonical, used identically in spec, plan, tasks, research, data-model, and contracts):** a **queue** is a Room row in `queues` (Main, Synchronization, or custom) that owns a concurrency cap and an optional schedule; a **category** is a Room row in `categories` (built-in or custom) that owns extensions and a publish folder; a **window** is a scheduler permission to run a chunk (never a promise to start at an exact minute); a **cap** is always a data cap (N MB per H hours) or a speed cap (bytes/second) — the word is never used bare; **presence** means screen ON and the app in the foreground (the 2.5 definition); **away** means screen OFF or no interaction for X minutes (the 3.7 proxy signal); **incognito** means a download excluded from history, recents, and the FTS index; a **mirror** is an alternate URL for the same file, tried only after the primary fails.

## Clarifications

### Resolved from project context (not re-asked)

- **3.4 queues are database queries, not lists.** Architecture §3 and plan 3.4 agree: a queue is `status = QUEUED AND queueId = ? ORDER BY priority DESC, createdAt ASC`, promoted to RUNNING up to `maxConcurrent`. There is no in-memory queue list anywhere in this spec. Process death loses nothing.
- **3.5 windows are permissions, not promises (2.8 handoff).** A window arriving while the app is not visible runs the engine in background chunks (WorkManager/JobScheduler) or, where the platform forbids it, does not run and tells the user why. "02:00:00 exact start", "auto-start on reboot", and "overnight without the user on every phone" stay removed promises (spec 008, research Decision 2.8-1). The 2.0 spike measurements stay OPEN; a measurement refines a conservative branch, it never resurrects a removed promise.
- **3.5 wakes `WAITING_LIMIT`.** Spec 008 explicitly did not build the data cap and left `WAITING_LIMIT` dormant. This spec wakes it: the cap state is `WAITING_LIMIT` ("waiting: limit reached"), entered when a queue's cap is spent, exited at the next period. `WAITING_NETWORK` (2.11) stays the only other dormant state this spec touches.
- **3.6 writes the hooks; it does not re-decide them.** Every 2.5/2.10/2.11 hook (`global_speed_limit_bps`, `full_speed_when_away`, `proxy_host`/`proxy_port`/`proxy_credential_ref`/`proxy_type`, `wifi_only_global`, `allow_metered_global`, row `speedLimitBytesPerSec`/`proxyHost`/`proxyPort`/`proxyCredentialRef`/`wifiOnly`/`allowMetered`) already exists as a DataStore key or a row column. 3.6 builds the UI that writes them and the Keystore+Tink store that resolves the credential references. The `proxy_type` kind selector (chunk 6 decision) is a Settings row, not a per-download field — per-download proxy inherits the global kind.
- **3.8 builds `DownloadCommands`; Phase 7 reuses it (Decision 3.8-1).** Architecture §1.8 + G-25 require UI writes to go through `DownloadCommands` and reads through repositories. Plan 3.8 references "the layer in 7.1", but Phase 7 ships in v1.2, after this phase's Alpha. Waiting would leave the UI with no write path. So Phase 3 builds the interface + implementation in `:automation` (3.8); Phase 7 exposes the same layer over MCP/remote without rebuilding it.
- **3.9 decides crash reporting: Play vitals only.** No third-party crash/analytics SDK is added. Analytics default OFF (features §UX); crash reports are opt-in and go through Play vitals. This is an adopted default, owner-changeable without redesign.
- **3.10 history is a view, not a table.** History = the `downloads` rows themselves (completed, failed, cancelled, removed-keep-record) plus an FTS index. There is no separate `history` table to drift from the truth.
- **3.11 extract has a hard "no RAR" line.** ZIP via `java.util.zip` (stdlib), AES-ZIP via zip4j (license verified at implement time), 7z via Apache Commons Compress (license verified at implement time). RAR is not supported — license/size — and gets an "open with" external-app path, never a silent failure.
- **3.12 clipboard is foreground-only.** Android 10+ cannot read the clipboard in the background, so there is no silent clipboard watch. The prompt appears only when the app comes to the foreground with a URL on the clipboard.
- **3.13 i18n means infrastructure + English copy.** The app's shipped copy stays professional English only (owner decision 2026-11-26). 3.13 builds RTL-safe layouts (`start`/`end`, never `left`/`right`), all copy in `strings.xml`, per-app language (`localeConfig`, G-36), and the theme/a11y work — Urdu/Arabic string translations are **not** in this spec.
- **3.14 mirrors finally implement the 2.12 mirror hook.** The 2.12 stall ladder's "mirror try" step calls a `MirrorProvider` with no implementor; 3.14's `download_mirrors` table + provider is that implementor. A mirror is tried only after the primary URL fails, and only for the same file (validators must match).

### Adopted defaults (spec decisions, owner-changeable at plan review without redesign)

- **3.1 probe before any add commits.** Every intake path (share, paste, VIEW, batch, pattern) runs the Phase 1 probe before the row is created; a probe that finds `text/html` where a file was expected, or an unresolvable name, shows the probe card with the failure and never creates a row.
- **3.2 default branch is All; default sort is newest first.** Filter tabs are All / Active / Done (tokens). Sort options are name / size / date / status; the choice persists per branch.
- **3.4 queue concurrency default is 4** (Mister's default, plan 3.4). Per-queue override range 1–8. A failed item retries at the queue end after 30 s (the 2.4 queue-level rule).
- **3.5 window grace**: a window is a permission for the queue's downloads to run in chunks while it is open; when it closes, running downloads checkpoint and pause (they are not killed mid-segment). A window that opens while the app is visible starts rung 1 immediately; a window that opens in the background enqueues a chunk (rung 2) or, with the exact-alarm grant, fires rung 3.
- **3.5 data-cap default is OFF.** A cap, when set, is "N MB per H hours" per queue (Mister's default 200 MB / 5 h is the pre-filled suggestion, not an imposed value). Cap accounting counts bytes the engine actually wrote in the period.
- **3.6 secret handling**: a credential value is never stored in Room, never logged, never in an error string, and never in a backup. The row holds only the `CredentialRef`. The store is Keystore (AES/GCM key) + Tink AEAD; `EncryptedSharedPreferences` / `security-crypto` is deprecated and is not used (G-15).
- **3.7 away = screen OFF, or 1 minute with no app interaction.** The desktop 1-minute input-inactivity signal does not exist on Android; the proxy is screen state + an interaction timer (adopted from architecture §2.6). The bypass lifts only the global cap, never a per-download cap the user set on that file.
- **3.8 batch probe concurrency is capped at 4.** 100 pasted links probe 4 at a time; the rest wait in QUEUED-with-unprobed state and never block the list.
- **3.10 auto-delete is opt-in, off by default.** "Delete completed downloads older than N days" defaults OFF; when on, the user chooses files-only or files+records, and the choice is shown every time the rule runs.
- **3.11 sequential mode is opt-in per download.** Sequential constrains the planner to in-order segments (a new engine mode, not a UI-only flag); it costs speed on healthy hosts and the UI says so in one line.
- **3.12 widget updates are event-driven, never polled.** The Glance widget updates on download state change, coalesced to at most one update per 5 s; there is no periodic refresh job.
- **3.13 AMOLED theme is a pure-black background variant** (`#000000` bg, card `#0A0908`); Material You uses the system dynamic color scheme; Light/Dark follow the existing tokens with a Settings override (the `Theme.kt` comment already promises the override call site — this spec builds it).
- **3.14 file-conflict default is RENAME** (`name (1).ext`); OVERWRITE and SKIP are per-download or global choices. A SKIP that skips leaves the row FAILED with reason `FILE_EXISTS`, never silently COMPLETED.
- **3.14 pattern batch expands at most 100 URLs per pattern.** `file[01-20].jpg` expands to 20 rows; a pattern expanding past 100 is rejected with the count shown, never silently truncated.
- **3.14 "sirf jab" conditions reuse the 2.11 policy.** Charging / Wi-Fi / battery-above-X% / thermal-OK are evaluated by the same `NetworkPolicy` rule engine that owns `WAITING_NETWORK`; a download whose conditions are unmet parks in `WAITING_NETWORK` with the reason named (`CHARGING_REQUIRED`, `BATTERY_LOW`, `THERMAL_LIMIT`, `VPN_REQUIRED`).

## User Scenarios & Testing *(mandatory)*

The "user" of this combined spec is the person downloading on a real phone: sharing a link from Chrome, pasting ten links at once, watching a queue run overnight on a 2 GB device, and trusting that what the screen says is what the engine is doing. Nothing in this spec adds a second engine; every story below is a surface over the Phase 1–2 engine, the 2.8 ladder, and the Room truth.

### 3.1 — Add-download flows

#### User Story 3.1.1 — Share a link from any app and get an add dialog (Priority: P1)

A user in Chrome taps Share → NeoDM. The app opens on an add dialog for that link — never a silent download, never a dropped link.

- **FR-3.1-01**: `ACTION_SEND` with `text/plain` (and `*/*` carrying text) is handled; the URL is extracted from the shared text (first http/https/ftp/ftps URL; shared text with no URL shows "no link found" and creates nothing).
- **FR-3.1-02**: The probe runs before any row is created; the dialog shows the probe card (file name, size or "unknown size", `Resumable` when range-supported) and the user chooses Start now or Later.
- **FR-3.1-03**: A probe that finds `text/html` where a file was expected, or an unresolvable name, shows the failure on the probe card with the engine's reason; no row is created.

**Acceptance**: Chrome → Share → NeoDM shows the probe card for a 64 MiB file; Start now enqueues and the row appears in Downloads; a shared login-page URL shows the HTML-trap failure and creates no row.

#### User Story 3.1.2 — Paste a link and add it with its details chosen (Priority: P1)

A user opens the add sheet, pastes a link, and picks the name, category, and queue before anything downloads.

- **FR-3.1-04**: The add sheet has a link field with a Paste button that reads the clipboard in the foreground (no background read, ever).
- **FR-3.1-05**: An invalid URL (no scheme, unsupported scheme, blank) is rejected inline with the reason; no row is created.
- **FR-3.1-06**: After a successful probe the file-info dialog offers name (editable, sanitized), size, category, queue, and Start now / Later.

**Acceptance**: Pasting `https://example.com/file.zip` shows name + size + category + queue; renaming to `report.zip` enqueues under that name; pasting `notaurl` shows the rejection and creates no row.

#### User Story 3.1.3 — The app appears in the VIEW chooser for downloadable files (Priority: P2)

A user taps a download link in an app that fires `ACTION_VIEW`; NeoDM is offered for downloadable types only.

- **FR-3.1-07**: `ACTION_VIEW` intent filters cover downloadable MIME types and common download extensions; choosing NeoDM runs the same probe-then-add flow as 3.1.1.
- **FR-3.1-08**: Non-downloadable types (plain web pages, `text/html` navigation) are never claimed — the filter is scoped so the app does not hijack ordinary browsing.

**Acceptance**: Tapping a `.zip` link in a file manager offers NeoDM in the chooser and adds via the probe card; tapping an ordinary `https://` web link does not offer NeoDM as a browser.

### 3.2 — Download list + categories

#### User Story 3.2.1 — The downloads list shows branches, filters, and honest rows (Priority: P1)

A user opens Downloads and sees All / Unfinished / Finished / Queues, with All / Active / Done filter tabs and a sort that sticks.

- **FR-3.2-01**: Branches are All / Unfinished / Finished / Queues; each branch is a Room query over `downloads`, never an in-memory list.
- **FR-3.2-02**: Filter tabs are All / Active / Done (tokens: underline `pri` on active); the filter applies within the branch.
- **FR-3.2-03**: Sort is name / size / date / status; the choice persists per branch across restarts.
- **FR-3.2-04**: Each row shows the ext badge, file name, 8-segment progress bar, mono `downloaded / total`, and the engine-reported status (speed, `Waiting for Wi-Fi`, Done in green) — the token row, no invented stage.

**Acceptance**: With 3 running, 2 paused, and 5 completed downloads, All shows 10 rows, Active shows 5, Done shows 5; sorting by size reorders; killing the process and reopening shows the same list from the DB.

#### User Story 3.2.2 — Files sort themselves into categories with their own folders (Priority: P1)

A user downloads a video and a zip; the video lands in Video, the zip in Compressed, each in its own publish folder.

- **FR-3.2-05**: Six built-in categories exist by extension/MIME: General, Compressed, Documents, Music, Programs, Video.
- **FR-3.2-06**: A custom category has a name, an extension list, and a folder; it is created, renamed, and deleted from the Categories screen.
- **FR-3.2-07**: Each category owns its publish folder (MediaStore collection / relative path); a completed file publishes to its category's folder, and the row records the final folder.

**Acceptance**: A `.mp4` publishes under the Video folder and a `.zip` under Compressed; a custom category "Ebooks" (`.epub`, folder `Download/Ebooks`) receives an `.epub` there; deleting "Ebooks" moves its rule away but never deletes files.

### 3.3 — Details, notifications, progress

#### User Story 3.3.1 — A download has a detail screen that shows what is really happening (Priority: P1)

A user taps a download and sees its segments, speed, ETA, host, and hash — live, and only what the engine reports.

- **FR-3.3-01**: The detail screen shows the segment map, current speed, ETA (range when the total is unknown: bytes only, never a fabricated percentage), host, expected hash, and `actualHash` once verified.
- **FR-3.3-02**: The segment map is drawn from `DownloadEvent.Progress.segmentRanges` and only while the screen is visible; it is never drawn for rows in the list.
- **FR-3.3-03**: Every status on the screen is the engine's status verbatim; a stuck-looking card never invents a stage the engine did not report.

**Acceptance**: Opening the detail of an 8-connection download shows 8 live segments; pausing shows PAUSED with the durable offset; a download with unknown length shows bytes only, no percentage.

#### User Story 3.3.2 — Notifications keep the user in control without opening the app (Priority: P1)

A user gets one combined progress notification plus per-download notifications with pause and cancel — and tapping one opens the right download.

- **FR-3.3-04**: One combined progress notification (channel `neodm_downloads`, LOW) plus one per-download notification (same channel, separate id) — the 1DM pattern; no notification per segment, no spam.
- **FR-3.3-05**: Per-download notifications carry Pause and Cancel actions that act through `DownloadCommands`; the action answers at once (≤100 ms to an acknowledged state).
- **FR-3.3-06**: Tapping a notification opens the detail screen for that download (deep link with the download id).

**Acceptance**: With 3 downloads running, the shade shows 1 combined + 3 per-download notifications; Pause from the shade pauses within a second and the row reflects it; tapping opens that download's detail.

#### User Story 3.3.3 — Notification permission is asked in context, and progress never chokes the UI (Priority: P2)

A user starts a first download, is asked for notification permission right there, and the list stays smooth while bytes fly.

- **FR-3.3-07**: `POST_NOTIFICATIONS` is requested in context at the first download (with one line of reason), never at first launch and never again after a decision.
- **FR-3.3-08**: If the user denies, downloads still run (the UIDT/FGS notification still shows in Task Manager); the UI shows one light banner "notifications off" with a link to settings; the app never crashes or stops.
- **FR-3.3-09**: Progress UI updates are throttled and conflated per the tier tick (LOW 1 Hz, MID 2 Hz, HIGH 2–4 Hz, architecture §14.1); the UI never blocks the engine and never reads the DB per frame.

**Acceptance**: Fresh install → first download asks for permission once; denying still completes the download and shows the banner; 4 active downloads on a MID device update the list at most twice a second with no jank over the 5% budget.

### 3.4 — Queue system

#### User Story 3.4.1 — Main and Synchronization queues run at most 4 files at once (Priority: P1)

A user queues 10 files; exactly 4 run, the rest wait in order, and a killed process brings the queue back byte-identical.

- **FR-3.4-01**: Two built-in queues exist: Main (a finished item leaves the queue) and Synchronization (finished items stay). Both are Room rows, seeded by the v3→v4 migration.
- **FR-3.4-02**: Per-queue concurrency defaults to 4 (configurable 1–8); the dispatcher never promotes more than the cap to RUNNING at once.
- **FR-3.4-03**: The queue is a database query (`status = QUEUED AND queueId = ? ORDER BY priority DESC, createdAt ASC`); after a process kill the queue returns from the DB unchanged.

**Acceptance**: 10 items, concurrency 4 — never more than 4 RUNNING at any sampled instant; kill -9 mid-queue, reopen — the same 4 running, 6 queued, in the same order.

#### User Story 3.4.2 — Custom queues can be made, ordered, and removed safely (Priority: P2)

A user makes a "Night" queue, drags items into order, and deletes a queue without losing a download.

- **FR-3.4-04**: A custom queue has a name and a concurrency cap; it is created, renamed, and deleted from the Queues screen.
- **FR-3.4-05**: Order is the list order (drag/reorder + priority); the dispatcher respects it when promoting the next item.
- **FR-3.4-06**: Deleting a queue moves its items to Main; it never deletes a download or a file.

**Acceptance**: "Night" queue with 5 items runs in list order; deleting "Night" leaves all 5 items in Main, still queued, files untouched.

#### User Story 3.4.3 — A failed item goes to the end of the queue and retries (Priority: P2)

A download fails; it does not block the queue — it goes last and retries after 30 seconds.

- **FR-3.4-07**: A failed item is re-queued at the queue end with `nextRetryAt` ≥ 30 s (the 2.4 queue-level rule); the next item starts at once.
- **FR-3.4-08**: At most 3 queue-level retries; after the third the row stays FAILED with its reason, and the queue moves on.

**Acceptance**: With a 404 item first in a 3-item queue, the other two run first; the failed item retries after ≥30 s; after 3 retries it rests FAILED and the queue is empty of it.

### 3.5 — Scheduler

#### User Story 3.5.1 — A queue runs inside its window, and says when it could not (Priority: P1)

A user sets the "Night" queue to run 02:00–06:00 daily; in the morning the window's work is done — or the app says why it was not.

- **FR-3.5-01**: Per-queue schedule: start time (once, or daily on ticked days) and stop time; stored on the queue row.
- **FR-3.5-02**: When a window opens, the queue runs what the platform allows (rung 1 if visible, rung 2 chunks or rung 3 exact-alarm if granted); if the platform forbids running, the queue shows why instead of silently doing nothing.
- **FR-3.5-03**: When a window closes, running downloads checkpoint and pause; no segment is killed mid-write and no download is left in a half state.

**Acceptance**: Window 02:00–06:00 with the app in the background: chunks run (WorkManager) or a "could not run — battery optimization" notice appears; at 06:00 running downloads pause at a checkpoint and the queue shows the window closed.

#### User Story 3.5.2 — A data cap stops the queue at the limit and resumes next period (Priority: P1)

A user caps the "Night" queue at 200 MB per 5 hours; at 200 MB the queue waits, and next period it resumes by itself.

- **FR-3.5-04**: Per-queue data cap "N MB per H hours"; default OFF; the pre-filled suggestion is 200 MB / 5 h (Mister's default, not an imposed value).
- **FR-3.5-05**: When the cap is spent, running downloads pause into `WAITING_LIMIT` with the reason "waiting: limit reached" shown on the row.
- **FR-3.5-06**: At the next period the queue auto-resumes from the cap (no user tap needed — the cap, not a crash, is what paused it); accounting counts bytes the engine actually wrote in the period.

**Acceptance**: Cap 200 MB / 5 h, queue of 3×100 MB files: the second file pauses mid-way at 200 MB total with `WAITING_LIMIT` shown; next period it resumes from its durable offset and completes.

#### User Story 3.5.3 — Exact alarms are opt-in and never silently assumed (Priority: P2)

A user who wants precise starts grants the exact-alarm permission; a user who does not still gets windows, just less precise ones.

- **FR-3.5-07**: The exact-alarm rung (`SCHEDULE_EXACT_ALARM`) is used only after the user grants it in system settings, reached from an in-app guide; without the grant the rung is never attempted.
- **FR-3.5-08**: Without the grant, windows still work through WorkManager chunks and tap-to-resume; the UI states the precision honestly ("window, not an exact minute").

**Acceptance**: Grant denied → a 02:00 window still runs via chunks (or notifies); the schedule screen says "starts within the window" and never promises "02:00:00".

### 3.6 — Settings + per-download options

#### User Story 3.6.1 — Settings writes every hook Phase 2 left behind (Priority: P1)

A user opens Settings and finds the speed cap, the proxy, and the network rules — each in one place, each doing what it says.

- **FR-3.6-01**: Settings surfaces `global_speed_limit_bps` (null = unlimited, floor 1 KiB/s) and `full_speed_when_away` (default OFF) with minimal professional English copy and no extra explanation lines (owner Settings copy rule).
- **FR-3.6-02**: Settings surfaces the proxy (`proxy_host`, `proxy_port`, `proxy_credential_ref`, and the `proxy_type` kind selector — HTTP or SOCKS, default HTTP); an incomplete proxy config means "no proxy", never a half-configured one.
- **FR-3.6-03**: Settings surfaces `wifi_only_global` (default OFF), `allow_metered_global` (default ON), `chargingOnlyDownloads`, and `manyConnections`; every toggle writes through the `EngineSettings` setter and the engine reacts live.
- **FR-3.6-04**: The Settings copy rule holds on every screen in this phase: minimal professional English, no extra labels or comment lines, no long explanations.

**Acceptance**: Setting a 500 KiB/s global cap throttles a running download within a second; flipping Wi-Fi-only parks a mobile-data download in `WAITING_NETWORK`; every settings write survives a restart.

#### User Story 3.6.2 — Secrets live behind Keystore + Tink, never in plain text (Priority: P1)

A user saves an FTP password and a proxy password; neither ever appears in the database, a log, or a backup.

- **FR-3.6-05**: The production `CredentialStore` is Keystore (AES/GCM key) + Tink AEAD, plugged into the existing `CredentialStore` interface; the in-memory test provider stays test-only.
- **FR-3.6-06**: A credential value is never stored in Room (only the `CredentialRef`), never logged, never in an error string, and never in a backup or diagnostics export; `resolve` never logs the value.
- **FR-3.6-07**: `EncryptedSharedPreferences` / `security-crypto` is not used (deprecated, G-15); secrets live as an encrypted blob in DataStore, referenced by alias.

**Acceptance**: Save an FTP password → grep over Room, logcat, and the diagnostics zip finds no value; the FTP download still authenticates; uninstall/reinstall loses the key (new Keystore) and the row's reference fails safe with `FTP_CREDENTIAL_UNAVAILABLE`, not a crash.

#### User Story 3.6.3 — Each download can carry its own options (Priority: P2)

A user adds a file with a custom name, folder, checksum, and headers — and those options win over the globals.

- **FR-3.6-08**: Per-download options at add time: folder, file name, category, expected checksum (MD5/SHA-1/SHA-256, validated as 32/40/64 lowercase hex), Referer, User-Agent, Cookie (as a `CredentialRef`, never a value).
- **FR-3.6-09**: A per-download override beats the global: per-download speed cap beats the global cap's min (effective rate = min(per-download, global)); per-download proxy beats the global proxy; per-download `wifiOnly`/`allowMetered` beat the globals per the 2.11 rules (row OR global; nullable `allowMetered` inherits when null).
- **FR-3.6-10**: Per-download options survive a restart and a recovery; editing them on a QUEUED/PAUSED row applies before the next start, never mid-flight.

**Acceptance**: A download with a 1 MiB/s per-download cap under a 500 KiB/s global cap runs at 500 KiB/s; the same download with a per-download proxy uses it while others use the global one; options persist after kill -9.

### 3.7 — "Full speed when away" (Android adaptation)

#### User Story 3.7.1 — The cap lifts only when the user is truly away (Priority: P2)

A user with a 500 KiB/s cap locks the phone; a minute later the download runs at full speed. Unlocking puts the cap back.

- **FR-3.7-01**: Away = screen OFF, or 1 minute with no app interaction (the adopted proxy signal — the desktop input-inactivity signal does not exist on Android; architecture §2.6).
- **FR-3.7-02**: The bypass lifts only the global cap, never a per-download cap; it is gated by the `full_speed_when_away` toggle (default OFF) and by presence.
- **FR-3.7-03**: The UI states the adaptation honestly ("Full speed when away — screen off or no interaction for 1 minute"), never as desktop parity.

**Acceptance**: On-device: screen on = cap active; screen off 1 minute = full speed; screen on again = cap back within a second; with the toggle OFF the cap never lifts.

### 3.8 — Batch add + bulk actions + on-complete

#### User Story 3.8.1 — Paste a list of links and they all probe into the queue (Priority: P1)

A user pastes 100 links; all 100 probe (4 at a time) and land in the queue — none lost, none blocking the list.

- **FR-3.8-01**: Batch add accepts a pasted/imported list of links (one per line); each link is probed before its row is created, with probe concurrency capped at 4.
- **FR-3.8-02**: A link that fails its probe is listed as failed with the reason; it never blocks the rest of the batch and never creates a row.
- **FR-3.8-03**: URL pattern batches (`file[01-20].jpg`, 3.14) reuse this flow; the batch screen shows progress (probed / total) and the queue concurrency cap is respected throughout.

**Acceptance**: 100 links pasted → all 100 probed, 97 queued, 3 listed failed with reasons; the list stays responsive during probing; queue concurrency never exceeds 4.

#### User Story 3.8.2 — Bulk actions and on-complete actions work on the whole selection (Priority: P1)

A user selects ten downloads, pauses them all at once, and sets "notify when done" — and it works.

- **FR-3.8-04**: Bulk actions: Start all / Pause all / Remove all (multi-select or whole branch); each acts through `DownloadCommands` and the result is read back from Room.
- **FR-3.8-05**: On-complete actions per download or per queue: notify, open the file. Desktop actions (shutdown/sleep) do not exist on Android and are never offered.
- **FR-3.8-06**: Remove-all never deletes files by default; file deletion needs an explicit choice per action (the 7.1 safety posture, applied here first).

**Acceptance**: Select 10 → Pause all pauses all 10 (DB confirms); Remove all with "keep files" removes rows and leaves files in `Download/`; on-complete "open file" opens the finished file from the detail screen.

#### User Story 3.8.3 — One command layer carries every write, for UI and for automation alike (Priority: P1)

A developer (and later MCP/remote) uses the same commands the UI uses — there is no second write path.

- **FR-3.8-07**: `DownloadCommands` is built in `:automation` (interface + implementation): `list/add/pause/resume/remove/startQueue/stopQueue` over the engine + repositories; UI write-actions call it, UI reads come from repositories (G-25).
- **FR-3.8-08**: `DownloadCommands` has no settings access — no command reads or writes a setting (the Phase 7 safety posture, enforced from the first implementation).
- **FR-3.8-09**: `remove` pauses a running download first and deletes files only on explicit instruction; the default keeps files.

**Acceptance**: Architecture test: no UI file imports the engine or Room write paths directly — writes go through `DownloadCommands`; a grep finds no settings access in `:automation`.

### 3.9 — Onboarding: battery guidance, disclaimer, privacy

#### User Story 3.9.1 — First run explains itself and asks only what it needs (Priority: P1)

A user installs the app and gets a short first-run flow: what the app does, the copyright note, notification permission in context, and the NIA offer — then the app gets out of the way.

- **FR-3.9-01**: First-run onboarding shows the copyright/user-responsibility note, the notification-permission context, and the privacy-policy link; it completes in at most 4 steps and never repeats.
- **FR-3.9-02**: Onboarding offers the "Neo Intelligence Algorithm (NIA)" toggle (default OFF, per automation-design); OFF means safe fixed defaults and the offer is never forced.
- **FR-3.9-03**: Crash reporting is opt-in (Play vitals only, no third-party SDK); analytics is default OFF and the choice is recorded.

**Acceptance**: Fresh install shows the flow once; skipping still reaches Downloads; the NIA toggle stays OFF unless the user turns it on; no permission is asked before its context appears.

#### User Story 3.9.2 — When downloads stop in the background, the app explains why (Priority: P2)

A user's overnight queue stalls; Settings → Help explains battery optimization in plain words, per OEM, with a path to the system screen.

- **FR-3.9-04**: Settings has a "Help: downloads stop" page with the in-app battery-optimization guide (OEM-wise steps, intent to the system screen; no direct restricted-permission request, review.md §C).
- **FR-3.9-05**: The guide names the honest limits (Doze, OEM killers, force-stop) instead of promising the app can prevent them.

**Acceptance**: The Help page lists the OEM steps for the test device; tapping the system-settings row opens the battery-optimization screen; no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` request exists in the code (grep).

#### User Story 3.9.3 — After a crash rebuilds the database, the user can see what happened (Priority: P2)

A corrupt database forces the Doctor to rebuild from the journal snapshot; Settings → Diagnostics shows the rebuild in plain words, with the HealLog summary and a diagnostics export — the user is never left wondering why downloads changed state. This consumes the 2.12 handoff (spec 008 `logs/handoffs.md` §4): the Doctor's rebuild state gets user-facing surfacing in Phase 3; the existing `SelfHealActivityScreen` is debug-only and stays out of release nav.

- **FR-3.9-06**: Settings → Diagnostics shows the latest rebuild ("Database rebuilt — N downloads restored", or "No rebuilds"), the HealLog summary (newest first), and a diagnostics-export action; a RUNNING row at rebuild time rests as PAUSED (T048), never silently resumed.

**Acceptance**: After a corrupt-DB rebuild, Diagnostics shows "Database rebuilt — N downloads restored" and the list is intact; no rebuild → the screen says "No rebuilds"; the export contains no secret (grep).

### 3.10 — History, search, filters, storage manager

#### User Story 3.10.1 — Five thousand downloads stay searchable and smooth (Priority: P1)

A user with a year of downloads searches "report" and gets instant, paged results — by name, type, site, date, size, or status.

- **FR-3.10-01**: History search covers name, type, site (host), date, size, and status, with filters and tags; results are paged (never a full-table load on a low-end device).
- **FR-3.10-02**: Search runs on a local FTS index (`downloads_fts`, Room FTS4) over names and URLs; the index is built from the `downloads` truth and never drifts from it (rebuild on demand, never a second truth).
- **FR-3.10-03**: Tags are user-assigned (one download, many tags) from the `download_tags` table; filtering by a tag is a single indexed query.

**Acceptance**: 5,000 seeded rows: searching "report" returns in under 200 ms on the reference device and scrolls without jank over the 5% budget; a tag filter returns exactly the tagged rows.

#### User Story 3.10.2 — Storage is visible and cleanable, only with permission (Priority: P2)

A user opens the storage manager, sees what is big and old, and chooses what to delete — nothing is auto-deleted without asking.

- **FR-3.10-04**: The storage manager shows space analysis (total used by NeoDM, biggest files, oldest files, duplicates by name+size) from MediaStore + the Room rows.
- **FR-3.10-05**: "Delete completed downloads older than N days" is opt-in and OFF by default; when on, the user chooses files-only or files+records, and the choice is shown every time the rule runs.
- **FR-3.10-06**: Cleanup never touches a running, queued, or paused download, and never deletes a file without a matching row decision (files and records are deleted together only when the user chose both).

**Acceptance**: Storage manager lists the 5 biggest files correctly; enabling auto-delete (30 days, files-only) deletes only completed files older than 30 days and keeps their rows; a running download is never listed as cleanable.

### 3.11 — Post-processing + preview

#### User Story 3.11.1 — A finished file can be verified, extracted, and filed away (Priority: P2)

A user downloads a zip, verifies its checksum, extracts it, and the app moves it by rule — with a clear error on a corrupt archive.

- **FR-3.11-01**: Post-processing offers checksum verify against a user-supplied hash (MD5/SHA-1/SHA-256), archive extract, and auto-move/rename rules; each runs as a bounded background job with progress, never on the UI thread.
- **FR-3.11-02**: Extract supports ZIP (`java.util.zip`), AES-ZIP (zip4j, license verified at implement time), and 7z (Apache Commons Compress, license verified at implement time); RAR is not supported and offers "open with" an external app.
- **FR-3.11-03**: A corrupt or password-protected archive without a password fails with a clear error and leaves the original file untouched; extraction is memory-bounded (streaming, never the whole file in RAM).

**Acceptance**: A 500 MB zip extracts with progress and the files land in the target folder; a corrupt zip errors clearly with the original intact; a password zip without a password asks once, then errors; a `.rar` offers "open with".

#### User Story 3.11.2 — Preview plays a file, and a video can start while it still downloads (Priority: P2)

A user taps a finished video to preview it, and taps a half-downloaded video to watch from the start while the rest arrives.

- **FR-3.11-04**: Preview supports image / audio / video via Media3 (Apache-2.0) and lists a zip's contents without extracting; preview never modifies the file.
- **FR-3.11-05**: Sequential mode ("watch while downloading") is an opt-in per-download flag; the planner serves segments in order and playback starts from the beginning while the rest downloads; the UI states the speed cost in one line.
- **FR-3.11-06**: Preview of a file that is still VERIFYING/PUBLISHING is blocked with the reason; preview never reads a `.part` file directly.

**Acceptance**: A finished MP4 previews with play/pause/seek; a 50%-downloaded MP4 in sequential mode starts playing from the start while the download continues; a `.part` file is never offered for preview.

### 3.12 — Quick-access surfaces

#### User Story 3.12.1 — A link can be added from anywhere, without opening the app first (Priority: P2)

A user copies a link, opens NeoDM, and is offered to add it; from any app, Share → NeoDM adds it.

- **FR-3.12-01**: The share target ("Add to NeoDM") works from any app sharing a URL, through the same probe-then-add flow as 3.1.1.
- **FR-3.12-02**: Foreground clipboard prompt: when the app comes to the foreground with a URL on the clipboard, a one-line prompt offers to add it; dismissing it never asks again for that URL.
- **FR-3.12-03**: There is no silent background clipboard monitoring (Android 10+ forbids it) and no background read of any kind.

**Acceptance**: Copy a URL → open NeoDM → the prompt offers exactly that URL; dismiss → no repeat for that URL; the app never reads the clipboard while backgrounded (no clipboard access in a background component — grep).

#### User Story 3.12.2 — Pause-all lives in Quick Settings, shortcuts, and a widget (Priority: P2)

A user pauses all downloads from the Quick Settings tile, and the home widget shows what is active — without draining the battery.

- **FR-3.12-04**: A Quick Settings tile pauses/resumes all downloads through `DownloadCommands`; the tile label reflects the real state (paused vs running).
- **FR-3.12-05**: App shortcuts offer Add download and Pause all; both deep-link into the real flows, never into debug screens.
- **FR-3.12-06**: The home widget (Glance) shows active downloads with progress; updates are event-driven, coalesced to at most one per 5 s, with no periodic refresh job.

**Acceptance**: Tile tap pauses all running downloads and the tile flips to "Resume all"; the widget shows the active download's progress within 5 s of a state change and does not wake the app on a timer.

### 3.13 — Personalization, accessibility, privacy

#### User Story 3.13.1 — Themes and languages work from the first day (Priority: P2)

A user picks AMOLED dark, another picks Material You, and the layout never breaks right-to-left.

- **FR-3.13-01**: Themes are Light / Dark / AMOLED (pure-black variant) / Material You (system dynamic color); the choice lives in Settings and applies without restart.
- **FR-3.13-02**: All layouts use `start`/`end` (never `left`/`right`); all copy lives in `strings.xml`; per-app language is wired (`localeConfig`, G-36). Shipped copy stays professional English only (owner decision 2026-11-26) — Urdu/Arabic translations are not in this spec.
- **FR-3.13-03**: Theme follows the system by default with an explicit Light/Dark override in Settings (the override call site the `Theme.kt` comment already promises).

**Acceptance**: AMOLED shows a pure-black background; Material You follows the wallpaper scheme; an RTL locale mirrors the list and the bottom nav without clipped text; no hardcoded `left`/`right` layout remains (grep).

#### User Story 3.13.2 — The app is usable by TalkBack and on a tablet (Priority: P2)

A user drives add → complete with TalkBack alone, and the same app adapts to a foldable.

- **FR-3.13-04**: Every interactive element has an accessibility label; the add → complete flow completes with TalkBack (content descriptions on icons, progress announced as text, never as image-only state).
- **FR-3.13-05**: Tablet/foldable layouts adapt via `WindowSizeClass` (list + detail side-by-side on large widths); the phone layout is unchanged (the desktop standard rule: mobile must not change).
- **FR-3.13-06**: Animations respect the system animator-off / reduced-motion setting and the Lite-mode toggle (design-tokens motion rule).

**Acceptance**: TalkBack completes add → download → complete with no unlabeled control; a 840dp-wide window shows list+detail side by side; animator-off disables decorative motion.

#### User Story 3.13.3 — Private downloads stay private (Priority: P2)

A user locks the app with a fingerprint, hides filenames on the lock screen, and downloads one file incognito — it never appears in history.

- **FR-3.13-07**: Biometric app-lock is opt-in (`androidx.biometric`, verified at implement time); the app locks when backgrounded and unlocks with the device credential.
- **FR-3.13-08**: Lock-screen notification privacy: a toggle hides filenames on the lock screen (per-download notification title becomes "NeoDM download running"; the downloads channel uses `VISIBILITY_PRIVATE`).
- **FR-3.13-09**: Incognito downloads (flagged at add time) are excluded from history, recents, and the FTS index; the flag is stored on the row (`incognito`) and honoured by every history query.
- **FR-3.13-10**: Analytics stays default OFF and crash reports stay opt-in (3.9); no analytics SDK is added in this phase.

**Acceptance**: App-lock on → background + foreground asks for biometric; lock-screen toggle on → the lock screen shows no filename; an incognito download completes and appears nowhere in history or search.

### 3.14 — Power features (per-download and per-site control)

#### User Story 3.14.1 — Priority, concurrency, and file conflicts are under the user's control (Priority: P3)

A user sets a download to high priority, caps a queue at 2, and chooses "skip if the file exists" — and each behaves as chosen.

- **FR-3.14-01**: Per-download priority (Low / Normal / High) feeds the queue order (`priority DESC, createdAt ASC`); changing it reorders the queue at once.
- **FR-3.14-02**: Per-queue concurrency (1–8) is set from the queue screen and enforced by the dispatcher; the global default stays 4.
- **FR-3.14-03**: File-conflict policy (Rename / Overwrite / Skip) is set globally and per download; default Rename (`name (1).ext`); a Skip that skips leaves the row FAILED with reason `FILE_EXISTS`, never silently COMPLETED.

**Acceptance**: A High-priority item jumps the queue; a queue capped at 2 never runs 3; adding a file that already exists with Skip leaves FAILED/`FILE_EXISTS` and the existing file untouched.

#### User Story 3.14.2 — Custom headers and per-site credentials work, safely (Priority: P3)

A user adds a file with a custom Referer and User-Agent, saves HTTP Basic credentials for a site, and imports a `cookies.txt`.

- **FR-3.14-04**: Per-download custom headers / Referer / User-Agent profiles are stored (headers as a reference, never as a plain log line) and sent on every request for that download, including retries.
- **FR-3.14-05**: HTTP Basic/Digest credentials per site are stored through the 3.6 Keystore+Tink store (reference only on the row/site rule); a wrong credential fails with `FTP_AUTH_FAILED` / `HTTP_AUTH_FAILED` and never retries silently.
- **FR-3.14-06**: `cookies.txt` import (Netscape format) parses into credential references; malformed lines are reported with their line numbers and skipped, never applied half-way.

**Acceptance**: A download with a custom Referer sends it on the probe and on every segment request (harness request-log proof); a wrong site credential fails fast with the auth reason; importing a 3-line `cookies.txt` with 1 bad line reports line 3 and imports 2.

#### User Story 3.14.3 — One pattern becomes many downloads, and a mirror saves a failed one (Priority: P3)

A user pastes `file[01-20].jpg`, gets 20 downloads, and when the first URL dies the mirror takes over.

- **FR-3.14-07**: URL pattern batches (`file[01-20].jpg`, `[1-100]`, zero-padded ranges) expand to one row per URL, at most 100 per pattern; past 100 the pattern is rejected with the count shown, never silently truncated.
- **FR-3.14-08**: Mirrors are alternate URLs for the same file (`download_mirrors`, ordered); on primary failure the engine tries the next mirror — this implements the 2.12 `MirrorProvider` hook at last.
- **FR-3.14-09**: A mirror is accepted only when its validators (size/ETag) match the primary's; a mismatching mirror is skipped with a HealLog entry, never blended into the file.

**Acceptance**: `file[01-20].jpg` creates exactly 20 rows; a pattern expanding to 150 is rejected with "150 URLs — limit 100"; a primary that 404s completes from its mirror with a matching hash.

#### User Story 3.14.4 — Per-site rules and "only when" conditions park downloads honestly (Priority: P3)

A user sets a site to always ask, requires charging for big files, and turns on VPN-only — and each rule parks the download with its reason named.

- **FR-3.14-10**: Per-site rules (`site_rules`): capture mode (Ask / Auto / Never), folder, UA profile, max connections, extra headers (reference) — evaluated at add time and shown on the row.
- **FR-3.14-11**: "Only when" conditions per download (charging, Wi-Fi, battery above X%, thermal OK) reuse the 2.11 policy engine; an unmet condition parks the download in `WAITING_NETWORK` with the reason named (`CHARGING_REQUIRED`, `BATTERY_LOW`, `THERMAL_LIMIT`).
- **FR-3.14-12**: VPN-only mode: with no VPN transport active, downloads park in `WAITING_NETWORK` with reason `VPN_REQUIRED`; the moment a VPN connects they resume (staggered backoff, the 2.11 rule).

**Acceptance**: A site set to Never never auto-captures; a download requiring charging parks on battery with `CHARGING_REQUIRED` and resumes on plug-in; VPN-only with the VPN off parks everything with `VPN_REQUIRED`, and VPN-on resumes them.

#### User Story 3.14.5 — Bandwidth profiles, DoH, and backup keep the power user in control (Priority: P3)

A user sets a night profile, turns on DoH, and backs up the download list — without secrets — to restore later.

- **FR-3.14-13**: Bandwidth profiles (day/night) switch the global cap by time window; the switch is a settings change, not a scheduler window, and the current profile is shown on the Downloads hero.
- **FR-3.14-14**: DNS-over-HTTPS is opt-in (default OFF); when on, OkHttp resolves through the configured DoH endpoint; when off, the platform resolver is used. No DoH endpoint is hard-coded.
- **FR-3.14-15**: Settings + list backup/restore exports downloads + settings as JSON without secrets; restore re-enqueues rows as QUEUED (never auto-starts — the T048 rule) and reports skipped rows with reasons.

**Acceptance**: A night profile (00:00–06:00, unlimited) lifts the cap at midnight and restores it at 06:00; DoH on resolves through the chosen endpoint; a backup restored on a fresh install re-creates the rows as QUEUED with no file re-downloaded and no secret present in the export (grep).

## Edge Cases

### 3.1
- Shared text with several URLs: only the first is taken; the dialog names it. Shared text with no URL: "no link found", nothing created.
- A probe that returns unknown length: the card shows bytes-only, never a fabricated size or percentage.
- The app is killed while the add sheet is open: no row exists (the row is created only after Start).

### 3.2
- A category is deleted while its downloads run: running rows keep their category id until they complete, then fall back to General; no crash, no lost file.
- 5,000 rows in All: the list pages (never loads all rows); the filter tabs stay responsive.
- A file's extension is unknown: it lands in General, never in a wrong category.

### 3.3
- The detail screen is opened for a download that completes while open: it transitions to COMPLETED with the published URI and hash, without a reload.
- Notification permission is revoked in system settings mid-download: the combined notification disappears, the download continues, the banner returns.
- Total size unknown: ETA is never shown; only bytes + speed.

### 3.4
- All queues are empty and the user taps Start all: nothing happens, no error, no phantom row.
- A queue's concurrency is lowered below the running count: running downloads finish; no new promotion until under the cap.
- Two queues share one host at its learned limit: the 2.6 limit still binds across queues (the limit is per host, not per queue).

### 3.5
- A window opens while the phone is in Doze: the chunk may not run; the queue shows the honest reason at the next foreground.
- The exact-alarm permission is revoked after being granted: the next window falls back to chunks and the schedule screen says so.
- A cap period boundary passes mid-download: accounting resets per period; the download resumes only if the new period has budget.

### 3.6
- The Keystore key is lost (reinstall / key invalidation): stored references fail safe with `FTP_CREDENTIAL_UNAVAILABLE` / `PROXY_AUTH_FAILED`, never a crash, and the Settings screen offers to re-enter.
- A per-download proxy is set but the global kind is SOCKS and the download is FTP: the FTP-via-SOCKS path is used; an HTTP-only proxy + FTP fails fast with `PROXY_UNSUPPORTED` (the 2.10 rule).
- The user clears app data: settings reset to defaults; rows are gone with the DB (documented, not a bug).

### 3.7
- The screen turns off for 10 seconds only: the 1-minute timer has not elapsed; the cap stays.
- The toggle is ON but a per-download cap is set: the per-download cap still binds (effective rate = min(per-download, global-or-unlimited)).

### 3.8
- A batch contains the same URL twice: the second is flagged as a duplicate of the first in the batch (name+size check), never silently double-queued.
- Bulk Remove all is tapped with a filter active: it acts on the selection/branch shown, and the confirmation names the count.
- `DownloadCommands` is called with an unknown id: it no-ops with a logged warning, never a crash.

### 3.9
- The user denies notification permission during onboarding: onboarding continues; the first download asks again in context (3.3).
- The battery guide is opened on an unknown OEM: it shows the generic Android steps and says the OEM is not listed.
- A rebuild happens while a download is RUNNING: the row rests as PAUSED (T048); Diagnostics names the rebuild, never a silent resume.

### 3.10
- The FTS index is stale after a bulk delete: the delete path updates the index in the same transaction; a rebuild action exists in Settings → Storage.
- Auto-delete runs while a download is VERIFYING: the row is not completed yet and is never deleted.
- A tag is deleted: rows lose the tag; the rows themselves are untouched.

### 3.11
- An archive contains a path-traversal entry (`../`): extraction refuses that entry and reports it; nothing escapes the target folder.
- Sequential mode is on but the host does not support ranges: the download runs single-stream in order (the mode is a no-op, not an error).
- Preview is tapped on a 0-byte completed file: it shows "empty file", never a player crash.

### 3.12
- The clipboard holds a non-URL: no prompt appears.
- The widget is added while no download is active: it shows the empty state with an Add shortcut.
- The QS tile is tapped with the app force-stopped: the tile reports "app stopped — open NeoDM once" and does nothing (OS rule, stated plainly).

### 3.13
- Biometric hardware is absent: the app-lock toggle is disabled with the reason shown, never a crash.
- The device locale is Urdu (RTL) but the copy is English: layout mirrors, copy stays English (the 3.13 decision).
- AMOLED + Material You are both requested: the explicit theme choice wins; Material You applies only when the theme is set to it.

### 3.14
- A pattern range is reversed (`[20-01]`): rejected with the reason, never expanded backwards.
- All mirrors fail: the download fails with the primary's reason; the HealLog records each mirror attempt.
- Restore imports a row whose URL is now a magnet link: it is skipped with the reason (torrent is Phase 9), never queued.
- DoH endpoint is unreachable: the download fails with a clear DNS reason; the toggle offers one-tap disable.

## Requirements *(mandatory)*

### Functional Requirements

#### 3.1 — Add-download flows

- **FR-3.1-01**: `ACTION_SEND` with `text/plain` (and `*/*` carrying text) MUST be handled; the first http/https/ftp/ftps URL in the shared text MUST be extracted; shared text with no URL MUST show "no link found" and create nothing.
- **FR-3.1-02**: The probe MUST run before any row is created; the dialog MUST show the probe card (file name, size or "unknown size", `Resumable` when range-supported) with Start now / Later.
- **FR-3.1-03**: A probe finding `text/html` where a file was expected, or an unresolvable name, MUST show the failure with the engine's reason on the probe card; no row MUST be created.
- **FR-3.1-04**: The add sheet MUST have a link field with a Paste button that reads the clipboard in the foreground; no background clipboard read may exist.
- **FR-3.1-05**: An invalid URL MUST be rejected inline with the reason; no row MUST be created.
- **FR-3.1-06**: After a successful probe the file-info dialog MUST offer name (editable, sanitized), size, category, queue, and Start now / Later.
- **FR-3.1-07**: `ACTION_VIEW` intent filters MUST cover downloadable MIME types and common download extensions; choosing NeoDM MUST run the probe-then-add flow.
- **FR-3.1-08**: Non-downloadable types MUST never be claimed; the filter MUST be scoped so ordinary web navigation is not hijacked.

#### 3.2 — Download list + categories

- **FR-3.2-01**: Branches MUST be All / Unfinished / Finished / Queues, each a Room query over `downloads`, never an in-memory list.
- **FR-3.2-02**: Filter tabs MUST be All / Active / Done (tokens, underline `pri` on active) and apply within the branch.
- **FR-3.2-03**: Sort MUST be name / size / date / status and MUST persist per branch across restarts.
- **FR-3.2-04**: Each row MUST show the ext badge, file name, 8-segment progress bar, mono `downloaded / total`, and the engine-reported status — the token row, no invented stage.
- **FR-3.2-05**: Six built-in categories MUST exist by extension/MIME: General, Compressed, Documents, Music, Programs, Video.
- **FR-3.2-06**: A custom category MUST have a name, an extension list, and a folder, and MUST be creatable, renameable, and deletable.
- **FR-3.2-07**: Each category MUST own its publish folder; a completed file MUST publish to its category's folder and the row MUST record the final folder.

#### 3.3 — Details, notifications, progress

- **FR-3.3-01**: The detail screen MUST show the segment map, current speed, ETA (bytes only when the total is unknown, never a fabricated percentage), host, expected hash, and `actualHash` once verified.
- **FR-3.3-02**: The segment map MUST be drawn from `DownloadEvent.Progress.segmentRanges` and only while the screen is visible.
- **FR-3.3-03**: Every status on the screen MUST be the engine's status verbatim; no stage the engine did not report may be shown.
- **FR-3.3-04**: One combined progress notification (channel `neodm_downloads`, LOW) plus one per-download notification (same channel, separate id) MUST exist — the 1DM pattern.
- **FR-3.3-05**: Per-download notifications MUST carry Pause and Cancel actions through `DownloadCommands`, answered at once (≤100 ms to an acknowledged state).
- **FR-3.3-06**: Tapping a notification MUST open the detail screen for that download (deep link with the download id).
- **FR-3.3-07**: `POST_NOTIFICATIONS` MUST be requested in context at the first download, never at first launch and never again after a decision.
- **FR-3.3-08**: If the user denies, downloads MUST still run; the UI MUST show one light banner "notifications off" with a link to settings; the app MUST never crash or stop.
- **FR-3.3-09**: Progress UI updates MUST be throttled and conflated per the tier tick; the UI MUST never block the engine and never read the DB per frame.

#### 3.4 — Queue system

- **FR-3.4-01**: Two built-in queues MUST exist as Room rows seeded by the migration: Main (finished items leave) and Synchronization (finished items stay).
- **FR-3.4-02**: Per-queue concurrency MUST default to 4 (configurable 1–8); the dispatcher MUST never promote more than the cap to RUNNING at once.
- **FR-3.4-03**: The queue MUST be a database query (`status = QUEUED AND queueId = ? ORDER BY priority DESC, createdAt ASC`); after a process kill the queue MUST return from the DB unchanged.
- **FR-3.4-04**: A custom queue MUST have a name and a concurrency cap and MUST be creatable, renameable, and deletable.
- **FR-3.4-05**: Order MUST be the list order (drag/reorder + priority); the dispatcher MUST respect it when promoting the next item.
- **FR-3.4-06**: Deleting a queue MUST move its items to Main; it MUST never delete a download or a file.
- **FR-3.4-07**: A failed item MUST be re-queued at the queue end with `nextRetryAt` ≥ 30 s (the 2.4 rule); the next item MUST start at once.
- **FR-3.4-08**: At most 3 queue-level retries are allowed; after the third the row MUST stay FAILED with its reason.

#### 3.5 — Scheduler

- **FR-3.5-01**: Per-queue schedule MUST store start time (once, or daily on ticked days) and stop time on the queue row.
- **FR-3.5-02**: When a window opens, the queue MUST run what the platform allows (rung 1 if visible, rung 2 chunks or rung 3 exact-alarm if granted); if the platform forbids running, the queue MUST show why instead of silently doing nothing.
- **FR-3.5-03**: When a window closes, running downloads MUST checkpoint and pause; no segment may be killed mid-write.
- **FR-3.5-04**: Per-queue data cap "N MB per H hours" MUST exist; default OFF; the pre-filled suggestion is 200 MB / 5 h.
- **FR-3.5-05**: When the cap is spent, running downloads MUST pause into `WAITING_LIMIT` with "waiting: limit reached" shown on the row.
- **FR-3.5-06**: At the next period the queue MUST auto-resume from the cap; accounting MUST count bytes the engine actually wrote in the period.
- **FR-3.5-07**: The exact-alarm rung MUST be used only after the user grants `SCHEDULE_EXACT_ALARM` in system settings, reached from an in-app guide; without the grant it MUST never be attempted.
- **FR-3.5-08**: Without the grant, windows MUST still work through WorkManager chunks and tap-to-resume; the UI MUST state the precision honestly ("window, not an exact minute").

#### 3.6 — Settings + per-download options

- **FR-3.6-01**: Settings MUST surface `global_speed_limit_bps` (null = unlimited, floor 1 KiB/s) and `full_speed_when_away` (default OFF) with minimal professional English copy.
- **FR-3.6-02**: Settings MUST surface the proxy (`proxy_host`, `proxy_port`, `proxy_credential_ref`, `proxy_type` kind selector — HTTP or SOCKS, default HTTP); an incomplete proxy config MUST mean "no proxy".
- **FR-3.6-03**: Settings MUST surface `wifi_only_global` (default OFF), `allow_metered_global` (default ON), `chargingOnlyDownloads`, and `manyConnections`; every toggle MUST write through the `EngineSettings` setter and the engine MUST react live.
- **FR-3.6-04**: The Settings copy rule MUST hold on every screen: minimal professional English, no extra labels or comment lines, no long explanations.
- **FR-3.6-05**: The production `CredentialStore` MUST be Keystore (AES/GCM key) + Tink AEAD, plugged into the existing `CredentialStore` interface; the in-memory test provider MUST stay test-only.
- **FR-3.6-06**: A credential value MUST never be stored in Room (only the `CredentialRef`), never logged, never in an error string, and never in a backup or diagnostics export; `resolve` MUST never log the value.
- **FR-3.6-07**: `EncryptedSharedPreferences` / `security-crypto` MUST NOT be used (deprecated, G-15); secrets MUST live as an encrypted blob in DataStore, referenced by alias.
- **FR-3.6-08**: Per-download options at add time MUST include folder, file name, category, expected checksum (MD5/SHA-1/SHA-256, validated 32/40/64 lowercase hex), Referer, User-Agent, Cookie (as a `CredentialRef`).
- **FR-3.6-09**: A per-download override MUST beat the global: effective rate = min(per-download cap, global cap); per-download proxy beats the global proxy; per-download `wifiOnly`/`allowMetered` beat the globals per the 2.11 rules.
- **FR-3.6-10**: Per-download options MUST survive a restart and a recovery; editing them on a QUEUED/PAUSED row MUST apply before the next start, never mid-flight.

#### 3.7 — "Full speed when away"

- **FR-3.7-01**: Away MUST be screen OFF, or 1 minute with no app interaction (the adopted proxy signal — the desktop input-inactivity signal does not exist on Android).
- **FR-3.7-02**: The bypass MUST lift only the global cap, never a per-download cap; it MUST be gated by the `full_speed_when_away` toggle (default OFF) and by presence.
- **FR-3.7-03**: The UI MUST state the adaptation honestly ("Full speed when away — screen off or no interaction for 1 minute"), never as desktop parity.

#### 3.8 — Batch add + bulk actions + on-complete

- **FR-3.8-01**: Batch add MUST accept a pasted/imported list of links (one per line); each link MUST be probed before its row is created, with probe concurrency capped at 4.
- **FR-3.8-02**: A link that fails its probe MUST be listed as failed with the reason; it MUST never block the rest of the batch and never create a row.
- **FR-3.8-03**: URL pattern batches MUST reuse this flow; the batch screen MUST show progress (probed / total) and the queue concurrency cap MUST be respected throughout.
- **FR-3.8-04**: Bulk actions (Start all / Pause all / Remove all, multi-select or whole branch) MUST act through `DownloadCommands` with the result read back from Room.
- **FR-3.8-05**: On-complete actions per download or per queue MUST be notify and open the file; desktop actions (shutdown/sleep) MUST NOT be offered.
- **FR-3.8-06**: Remove-all MUST never delete files by default; file deletion MUST need an explicit choice per action.
- **FR-3.8-07**: `DownloadCommands` MUST be built in `:automation` (interface + implementation): `list/add/pause/resume/remove/startQueue/stopQueue`; UI write-actions MUST call it and UI reads MUST come from repositories (G-25).
- **FR-3.8-08**: `DownloadCommands` MUST have no settings access — no command may read or write a setting.
- **FR-3.8-09**: `remove` MUST pause a running download first and MUST delete files only on explicit instruction; the default MUST keep files.

#### 3.9 — Onboarding

- **FR-3.9-01**: First-run onboarding MUST show the copyright/user-responsibility note, the notification-permission context, and the privacy-policy link; it MUST complete in at most 4 steps and never repeat.
- **FR-3.9-02**: Onboarding MUST offer the NIA toggle (default OFF); OFF means safe fixed defaults and the offer MUST never be forced.
- **FR-3.9-03**: Crash reporting MUST be opt-in (Play vitals only, no third-party SDK); analytics MUST be default OFF and the choice MUST be recorded.
- **FR-3.9-04**: Settings MUST have a "Help: downloads stop" page with the in-app battery-optimization guide (OEM-wise steps, intent to the system screen; no direct restricted-permission request).
- **FR-3.9-05**: The guide MUST name the honest limits (Doze, OEM killers, force-stop) instead of promising the app can prevent them.
- **FR-3.9-06**: Settings → Diagnostics MUST show the latest rebuild ("Database rebuilt — N downloads restored", or "No rebuilds"), the HealLog summary (newest first), and a diagnostics-export action; a RUNNING row at rebuild time MUST rest as PAUSED (T048), never silently resumed.

#### 3.10 — History, search, filters, storage manager

- **FR-3.10-01**: History search MUST cover name, type, site (host), date, size, and status, with filters and tags; results MUST be paged.
- **FR-3.10-02**: Search MUST run on a local FTS index (`downloads_fts`, Room FTS4) over names and URLs; the index MUST be built from the `downloads` truth and never drift from it.
- **FR-3.10-03**: Tags MUST be user-assigned (one download, many tags) from the `download_tags` table; filtering by a tag MUST be a single indexed query.
- **FR-3.10-04**: The storage manager MUST show space analysis (total used by NeoDM, biggest files, oldest files, duplicates by name+size) from MediaStore + the Room rows.
- **FR-3.10-05**: "Delete completed downloads older than N days" MUST be opt-in and OFF by default; when on, the user MUST choose files-only or files+records, shown every time the rule runs.
- **FR-3.10-06**: Cleanup MUST never touch a running, queued, or paused download, and MUST never delete a file without a matching row decision.

#### 3.11 — Post-processing + preview

- **FR-3.11-01**: Post-processing MUST offer checksum verify against a user-supplied hash, archive extract, and auto-move/rename rules; each MUST run as a bounded background job with progress, never on the UI thread.
- **FR-3.11-02**: Extract MUST support ZIP (`java.util.zip`), AES-ZIP (zip4j, license verified at implement time), and 7z (Apache Commons Compress, license verified at implement time); RAR MUST NOT be supported and MUST offer "open with" an external app.
- **FR-3.11-03**: A corrupt or password-protected archive without a password MUST fail with a clear error and leave the original file untouched; extraction MUST be memory-bounded (streaming, never the whole file in RAM).
- **FR-3.11-04**: Preview MUST support image / audio / video via Media3 and MUST list a zip's contents without extracting; preview MUST never modify the file.
- **FR-3.11-05**: Sequential mode MUST be an opt-in per-download flag; the planner MUST serve segments in order and playback MUST start from the beginning while the rest downloads; the UI MUST state the speed cost in one line.
- **FR-3.11-06**: Preview of a file still VERIFYING/PUBLISHING MUST be blocked with the reason; preview MUST never read a `.part` file directly.

#### 3.12 — Quick-access surfaces

- **FR-3.12-01**: The share target ("Add to NeoDM") MUST work from any app sharing a URL, through the same probe-then-add flow as 3.1.1.
- **FR-3.12-02**: Foreground clipboard prompt: when the app comes to the foreground with a URL on the clipboard, a one-line prompt MUST offer to add it; dismissing it MUST never ask again for that URL.
- **FR-3.12-03**: No silent background clipboard monitoring and no background clipboard read of any kind may exist.
- **FR-3.12-04**: A Quick Settings tile MUST pause/resume all downloads through `DownloadCommands`; the tile label MUST reflect the real state.
- **FR-3.12-05**: App shortcuts MUST offer Add download and Pause all, deep-linking into the real flows, never into debug screens.
- **FR-3.12-06**: The home widget (Glance) MUST show active downloads with progress; updates MUST be event-driven, coalesced to at most one per 5 s, with no periodic refresh job.

#### 3.13 — Personalization, accessibility, privacy

- **FR-3.13-01**: Themes MUST be Light / Dark / AMOLED (pure-black variant) / Material You (system dynamic color); the choice MUST live in Settings and apply without restart.
- **FR-3.13-02**: All layouts MUST use `start`/`end` (never `left`/`right`); all copy MUST live in `strings.xml`; per-app language MUST be wired (`localeConfig`, G-36). Shipped copy stays professional English only — Urdu/Arabic translations are not in this spec.
- **FR-3.13-03**: Theme MUST follow the system by default with an explicit Light/Dark override in Settings (the override call site the `Theme.kt` comment already promises).
- **FR-3.13-04**: Every interactive element MUST have an accessibility label; the add → complete flow MUST complete with TalkBack.
- **FR-3.13-05**: Tablet/foldable layouts MUST adapt via `WindowSizeClass` (list + detail side-by-side on large widths); the phone layout MUST be unchanged.
- **FR-3.13-06**: Animations MUST respect the system animator-off / reduced-motion setting and the Lite-mode toggle.
- **FR-3.13-07**: Biometric app-lock MUST be opt-in (`androidx.biometric`, verified at implement time); the app MUST lock when backgrounded and unlock with the device credential.
- **FR-3.13-08**: Lock-screen notification privacy: a toggle MUST hide filenames on the lock screen (per-download title becomes "NeoDM download running"; the downloads channel uses `VISIBILITY_PRIVATE`).
- **FR-3.13-09**: Incognito downloads (flagged at add time) MUST be excluded from history, recents, and the FTS index; the flag is stored on the row (`incognito`) and honoured by every history query.
- **FR-3.13-10**: Analytics MUST stay default OFF and crash reports stay opt-in (3.9); no analytics SDK may be added in this phase.

#### 3.14 — Power features

- **FR-3.14-01**: Per-download priority (Low / Normal / High) MUST feed the queue order (`priority DESC, createdAt ASC`); changing it MUST reorder the queue at once.
- **FR-3.14-02**: Per-queue concurrency (1–8) MUST be set from the queue screen and enforced by the dispatcher; the global default stays 4.
- **FR-3.14-03**: File-conflict policy (Rename / Overwrite / Skip) MUST be set globally and per download; default Rename (`name (1).ext`); a Skip that skips MUST leave the row FAILED with reason `FILE_EXISTS`, never silently COMPLETED.
- **FR-3.14-04**: Per-download custom headers / Referer / User-Agent profiles MUST be stored (headers as a reference, never as a plain log line) and sent on every request for that download, including retries.
- **FR-3.14-05**: HTTP Basic/Digest credentials per site MUST be stored through the 3.6 Keystore+Tink store (reference only); a wrong credential MUST fail with `FTP_AUTH_FAILED` / `HTTP_AUTH_FAILED` and never retry silently.
- **FR-3.14-06**: `cookies.txt` import (Netscape format) MUST parse into credential references; malformed lines MUST be reported with their line numbers and skipped, never applied half-way.
- **FR-3.14-07**: URL pattern batches MUST expand to one row per URL, at most 100 per pattern; past 100 the pattern MUST be rejected with the count shown, never silently truncated.
- **FR-3.14-08**: Mirrors MUST be alternate URLs for the same file (`download_mirrors`, ordered); on primary failure the engine MUST try the next mirror — implementing the 2.12 `MirrorProvider` hook.
- **FR-3.14-09**: A mirror MUST be accepted only when its validators (size/ETag) match the primary's; a mismatching mirror MUST be skipped with a HealLog entry, never blended into the file.
- **FR-3.14-10**: Per-site rules (`site_rules`) MUST cover capture mode (Ask / Auto / Never), folder, UA profile, max connections, extra headers (reference) — evaluated at add time and shown on the row.
- **FR-3.14-11**: "Only when" conditions per download (charging, Wi-Fi, battery above X%, thermal OK) MUST reuse the 2.11 policy engine; an unmet condition MUST park the download in `WAITING_NETWORK` with the reason named (`CHARGING_REQUIRED`, `BATTERY_LOW`, `THERMAL_LIMIT`).
- **FR-3.14-12**: VPN-only mode: with no VPN transport active, downloads MUST park in `WAITING_NETWORK` with reason `VPN_REQUIRED`; the moment a VPN connects they MUST resume (staggered backoff, the 2.11 rule).
- **FR-3.14-13**: Bandwidth profiles (day/night) MUST switch the global cap by time window; the switch is a settings change, not a scheduler window, and the current profile MUST be shown on the Downloads hero.
- **FR-3.14-14**: DNS-over-HTTPS MUST be opt-in (default OFF); when on, OkHttp MUST resolve through the configured DoH endpoint; when off, the platform resolver MUST be used. No DoH endpoint may be hard-coded.
- **FR-3.14-15**: Settings + list backup/restore MUST export downloads + settings as JSON without secrets; restore MUST re-enqueue rows as QUEUED (never auto-start — the T048 rule) and report skipped rows with reasons.

## Key Entities

- **Queue**: A Room row in `queues`: id, name, `isBuiltIn` (MAIN / SYNC), `maxConcurrent` (default 4, range 1–8), schedule fields (start/stop, days, `scheduleEnabled`), data-cap fields (`capBytes`, `capHours`, `capEnabled`). A queue owns its downloads through `downloads.queueId`.
- **Category**: A Room row in `categories`: id, name, extensions (list), target collection/folder, `isBuiltIn`. Six built-ins are seeded by the migration.
- **Schedule window**: A queue's open interval (start/stop + days). A window is a permission to run a chunk, never a promise to start at an exact minute. Windows are evaluated by the scheduler against the 2.8 ladder.
- **Data cap**: A queue's "N MB per H hours" budget. Accounting counts bytes the engine actually wrote in the current period. A spent cap parks rows in `WAITING_LIMIT`.
- **Site rule**: A Room row in `site_rules`: host, capture mode (ASK/AUTO/NEVER), folder, UA profile, max connections, extra-headers reference. Evaluated at add time.
- **Mirror**: A Room row in `download_mirrors`: download id, URL, order. Tried only after the primary fails, only when validators match.
- **Tag**: A Room row in `download_tags`: download id, tag. One download has many tags; filtering by tag is one indexed query.
- **Credential store**: The production `CredentialStore` (Keystore AES/GCM + Tink AEAD) behind the existing interface. Rows hold only a `CredentialRef`; values never enter Room, logs, backups, or exports.
- **DownloadCommands**: The `:automation` command layer (`list/add/pause/resume/remove/startQueue/stopQueue`). The single write path for UI (and later MCP/remote). No settings access, ever.
- **Notification set**: One combined progress notification + one per-download notification (channel `neodm_downloads`, LOW), plus the existing HIGH channels (`neodm_resume`, `neodm_link_expired`, `neodm_captive_portal`, `neodm_rebuild`). Tap deep-links to the detail screen.
- **FTS index**: `downloads_fts` (Room FTS4) over names and URLs. Built from the `downloads` truth; rebuilt on demand; never a second truth.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-3.1.1**: Share from Chrome → probe card → Start now: the row appears in Downloads within 1 s of Start; a login-page URL shows the HTML-trap failure and creates no row.
- **SC-3.1.2**: Paste `https://example.com/file.zip` → name/size/category/queue shown; renaming enqueues under the new name; `notaurl` is rejected with no row.
- **SC-3.1.3**: A `.zip` link offers NeoDM in the VIEW chooser and adds via the probe card; an ordinary `https://` web link does not offer NeoDM.
- **SC-3.2.1**: With 3 running + 2 paused + 5 completed, All shows 10 rows, Active 5, Done 5; sort by size reorders; kill -9 + reopen shows the identical list from the DB.
- **SC-3.2.2**: A `.mp4` publishes to the Video folder and a `.zip` to Compressed; a custom "Ebooks" category (`.epub`) receives an `.epub` in its folder.
- **SC-3.3.1**: The detail of an 8-connection download shows 8 live segments from `Progress.segmentRanges`; unknown length shows bytes only, no percentage.
- **SC-3.3.2**: With 3 downloads running, the shade shows 1 combined + 3 per-download notifications; Pause from the shade pauses within 1 s; tapping opens that download's detail.
- **SC-3.3.3**: Fresh install → first download asks `POST_NOTIFICATIONS` once in context; denying still completes the download and shows the banner; 4 active downloads update the list at most twice a second on MID with jank under the 5% budget.
- **SC-3.4.1**: 10 items, concurrency 4 — never more than 4 RUNNING at any sampled instant; kill -9 mid-queue → the same 4 running, 6 queued, same order.
- **SC-3.4.2**: A "Night" queue with 5 items runs in list order; deleting "Night" leaves all 5 items in Main, files untouched.
- **SC-3.4.3**: A 404 item first in a 3-item queue: the other two run first; the failed item retries after ≥30 s; after 3 retries it rests FAILED.
- **SC-3.5.1**: Window 02:00–06:00 in the background: chunks run or an honest "could not run" notice appears; at 06:00 running downloads pause at a checkpoint.
- **SC-3.5.2**: Cap 200 MB / 5 h, 3×100 MB files: the second file pauses at 200 MB total with `WAITING_LIMIT` shown; next period it resumes from its durable offset and completes.
- **SC-3.5.3**: Exact-alarm grant denied → the 02:00 window still runs via chunks (or notifies); the schedule screen promises a window, never "02:00:00".
- **SC-3.6.1**: A 500 KiB/s global cap throttles a running download within 1 s; flipping Wi-Fi-only parks a mobile-data download in `WAITING_NETWORK`; every write survives a restart.
- **SC-3.6.2**: After saving an FTP password, a grep over Room, logcat, and the diagnostics zip finds no credential value; the FTP download still authenticates.
- **SC-3.6.3**: A per-download cap of 1 MiB/s under a 500 KiB/s global cap runs at 500 KiB/s; per-download options persist after kill -9.
- **SC-3.7.1**: On-device: screen on = cap active; screen off 1 minute = full speed; screen on again = cap back within 1 s; toggle OFF = cap never lifts.
- **SC-3.8.1**: 100 links pasted → 100 probed (4 at a time), 97 queued, 3 listed failed with reasons; the list stays responsive during probing.
- **SC-3.8.2**: Select 10 → Pause all pauses all 10 (DB confirms); Remove all with "keep files" leaves files in `Download/`; on-complete "open file" opens the finished file.
- **SC-3.8.3**: Architecture test: no UI file imports engine or Room write paths directly — writes go through `DownloadCommands`; no settings access exists in `:automation` (grep).
- **SC-3.9.1**: Fresh install shows the flow once (≤4 steps); skipping still reaches Downloads; NIA stays OFF unless the user turns it on.
- **SC-3.9.2**: The Help page lists OEM steps for the test device; tapping the system-settings row opens the battery-optimization screen; no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` request exists (grep).
- **SC-3.9.3**: After a corrupt-DB rebuild, Diagnostics shows "Database rebuilt — N downloads restored" and the list is intact; no rebuild → "No rebuilds"; the export contains no secret (grep).
- **SC-3.10.1**: 5,000 seeded rows: searching "report" returns in under 200 ms on the reference device and scrolls without jank over the 5% budget; a tag filter returns exactly the tagged rows.
- **SC-3.10.2**: The storage manager lists the 5 biggest files correctly; auto-delete (30 days, files-only) deletes only completed files older than 30 days and keeps their rows; a running download is never listed as cleanable.
- **SC-3.11.1**: A 500 MB zip extracts with progress to the target folder; a corrupt zip errors clearly with the original intact; a `.rar` offers "open with".
- **SC-3.11.2**: A finished MP4 previews with play/pause/seek; a 50%-downloaded MP4 in sequential mode starts playing from the start while the download continues.
- **SC-3.12.1**: Copy a URL → open NeoDM → the prompt offers exactly that URL; dismiss → no repeat for that URL; no clipboard read while backgrounded (grep).
- **SC-3.12.2**: Tile tap pauses all running downloads and flips to "Resume all"; the widget shows the active download's progress within 5 s of a state change with no timer wake.
- **SC-3.13.1**: AMOLED shows a pure-black background; Material You follows the wallpaper scheme; an RTL locale mirrors the list and bottom nav without clipped text.
- **SC-3.13.2**: TalkBack completes add → download → complete with no unlabeled control; an 840dp-wide window shows list+detail side by side.
- **SC-3.13.3**: App-lock on → background + foreground asks for biometric; lock-screen toggle on → no filename on the lock screen; an incognito download completes and appears nowhere in history or search.
- **SC-3.14.1**: A High-priority item jumps the queue; a queue capped at 2 never runs 3; Skip with an existing file leaves FAILED/`FILE_EXISTS` and the file untouched.
- **SC-3.14.2**: A download with a custom Referer sends it on the probe and every segment request (harness request-log proof); a wrong site credential fails fast with the auth reason.
- **SC-3.14.3**: `file[01-20].jpg` creates exactly 20 rows; a 150-URL pattern is rejected with the count; a 404 primary completes from its mirror with a matching hash.
- **SC-3.14.4**: A Never site never auto-captures; a charging-required download parks with `CHARGING_REQUIRED` and resumes on plug-in; VPN-only with the VPN off parks everything with `VPN_REQUIRED`.
- **SC-3.14.5**: A night profile lifts the cap at midnight and restores it at 06:00; DoH on resolves through the chosen endpoint; a backup restored on a fresh install re-creates rows as QUEUED with no secret in the export (grep).

## Assumptions

- Phase 2 is complete and verified (spec 008 gate green); the engine APIs, hooks, and states this spec consumes exist as named. If the Phase 2 gate is still red when Phase 3 starts, Phase 3's UI work proceeds against the engine as built, and the gate's fixes land as engine patches — the UI does not wait, but the combined Phase 3 gate re-runs the affected suites.
- The 2.0 spike measurements stay OPEN; the scheduler's conservative branches are not revisited until a phone measures them.
- Play account type is still undecided (owner: "baad ma dekh len ge"); the 0.5 closed-test clock is a Phase 8 concern, not a Phase 3 blocker.
- Reference low-end device (≈2 GB RAM, A53-class) measurements for SC-3.3.3 / SC-3.10.1 are on-device rows; the harness numbers are proven in the gate, the device numbers stay open until a phone runs them.
- New dependency versions (Tink, Media3, Glance, Coil 3, zip4j, Commons Compress, biometric, WindowSizeClass) are pinned from Maven Central at implement time with a license check each; the spec names the library, not the version, where the version was not verified while writing.
