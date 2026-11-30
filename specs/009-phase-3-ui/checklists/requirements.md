# Requirements Checklist — Phase 3: App Shell, Downloads UI, Queues, Scheduler

This checklist mirrors spec.md's Requirements section. Each item is an FR or SC from the spec; the `Test` column names the test task that proves it in the combined gate (tasks.md §SC → test-task coverage).

## 3.1 Add-download flows

- [ ] FR-3.1-01 — Share intent extracts the first URL from shared text. (T013, test T012)
- [ ] FR-3.1-02 — Probe card shows name, size/"unknown size", Resumable before any row is created. (T014, test T012)
- [ ] FR-3.1-03 — Unresolvable/probe-failed/HTML-trap shared text shows the failure and creates no row. (T013, test T012)
- [ ] FR-3.1-04 — Add dialog accepts a URL, shows the probe card, renames, chooses category + queue. (T016, test T015)
- [ ] FR-3.1-05 — Invalid URL is rejected inline, no row created. (T016, test T015)
- [ ] FR-3.1-06 — Paste reads the clipboard only in the foreground. (T016, test T015)
- [ ] FR-3.1-07 — NeoDM appears in the chooser only for downloadable content. (T018, test T017)
- [ ] FR-3.1-08 — Ordinary web navigation never offers NeoDM. (T018, test T017)
- [ ] SC-3.1.1 — Share a URL → probe card → Start → download runs; share text with no URL → "no link found", no row. (T012)
- [ ] SC-3.1.2 — Paste → probe → rename → Start now queues under the new name; invalid URL rejected inline. (T015)
- [ ] SC-3.1.3 — `.zip` VIEW offers NeoDM; `https://` navigation does not. (T017)

## 3.2 Download list + categories

- [ ] FR-3.2-01 — Branches All / Unfinished / Finished / Queues as Room queries. (T020, test T019)
- [ ] FR-3.2-02 — Filter tabs All / Active / Done + sort by name/size/date/status, persisted per branch. (T020, test T019)
- [ ] FR-3.2-03 — Row shows ext badge, 8-segment bar, mono downloaded/total, real engine status. (T020, test T019)
- [ ] FR-3.2-04 — List survives process kill, identical on reopen. (T020, test T019)
- [ ] FR-3.2-05 — Six built-in categories by extension/MIME; General fallback. (T023, test T022)
- [ ] FR-3.2-06 — Custom category create/rename/delete. (T023, test T022)
- [ ] FR-3.2-07 — Each category publishes to its own folder; deleted category falls back to General without moving files. (T024, test T022)
- [ ] SC-3.2.1 — 50-item list: branches correct, sort persisted, kill/reopen identical. (T019)
- [ ] SC-3.2.2 — `.mp4` → Video folder, `.zip` → Compressed; delete a category → General, files unmoved. (T022)

## 3.3 Details, notifications, progress

- [ ] FR-3.3-01 — Detail screen shows live segments, speed, ETA, host, hashes. (T026, test T025)
- [ ] FR-3.3-02 — Segment map drawn only while the detail screen is visible. (T027, test T025)
- [ ] FR-3.3-03 — Unknown length shows bytes only, no percentage. (T026, test T025)
- [ ] FR-3.3-04 — Notification permission asked once, in context, at first download. (T032, test T031)
- [ ] FR-3.3-05 — One combined notification + one per active download; no new channel. (T029, test T028)
- [ ] FR-3.3-06 — Notification actions Pause/Cancel act through DownloadCommands within 100 ms. (T029, test T028)
- [ ] FR-3.3-07 — Notification tap deep-links to the detail screen. (T029, test T028)
- [ ] FR-3.3-08 — Notifications-off banner is one light banner + settings link. (T030, test T028)
- [ ] FR-3.3-09 — Progress updates are tier-ticked and conflated (LOW 1 Hz / MID 2 Hz / HIGH 2–4 Hz). (T032, test T031)
- [ ] SC-3.3.1 — 8-connection download shows 8 live segments; pause shows PAUSED at the durable offset. (T025)
- [ ] SC-3.3.2 — 3 active downloads → 4 notifications; Pause acts within 100 ms; tap deep-links. (T028)
- [ ] SC-3.3.3 — Permission asked once in context; deny still completes; tick is tiered. (T031)

## 3.4 Queue system

- [ ] FR-3.4-01 — Main drops finished items; Sync keeps them. (T034, test T033)
- [ ] FR-3.4-02 — Queue concurrency default 4, range 1–8, enforced at promotion. (T034, test T033)
- [ ] FR-3.4-03 — Queue state survives process kill from the DB. (T034, test T033)
- [ ] FR-3.4-04 — Custom queue create/rename/delete; list order respected at promotion. (T037, test T036)
- [ ] FR-3.4-05 — Deleting a queue moves its items to Main without deleting downloads. (T037, test T036)
- [ ] FR-3.4-06 — Priority reorders at once. (T037, test T036)
- [ ] FR-3.4-07 — A failed item retries at queue end, `nextRetryAt` ≥ 30 s, at most 3 queue-level retries. (T039, test T038)
- [ ] FR-3.4-08 — A failed item never blocks the rest of the queue. (T039, test T038)
- [ ] SC-3.4.1 — 10 items at concurrency 4 never exceed 4 RUNNING; kill -9 returns the identical queue. (T033)
- [ ] SC-3.4.2 — Custom queue CRUD + reorder; delete → items to Main, downloads kept. (T036)
- [ ] SC-3.4.3 — 404 item first: others run first; retries after ≥30 s; FAILED after 3 retries. (T038)

## 3.5 Scheduler

- [ ] FR-3.5-01 — Window with start/stop, once/daily, ticked days. (T041, test T040)
- [ ] FR-3.5-02 — Window open runs the chunk; window close checkpoints + pauses, no mid-segment kill. (T042, test T040)
- [ ] FR-3.5-03 — Window open that cannot run shows an honest notice, never a silent skip. (T042, test T040)
- [ ] FR-3.5-04 — Data cap per queue (N MB / H hours, default OFF, suggestion 200/5). (T044, test T043)
- [ ] FR-3.5-05 — Cap reached pauses with `WAITING_LIMIT` and auto-resumes next period from the durable offset. (T044, test T043)
- [ ] FR-3.5-06 — Data accounting counts bytes actually written. (T044, test T043)
- [ ] FR-3.5-07 — Exact alarm only with `SCHEDULE_EXACT_ALARM`; denied → chunk fallback or honest notice. (T046, test T045)
- [ ] FR-3.5-08 — Scheduler never promises "02:00:00 exact start" or "auto-start on reboot". (T046, test T045)
- [ ] SC-3.5.1 — Window closes mid-download → checkpoint + pause, no mid-segment kill; evaluator is pure. (T040)
- [ ] SC-3.5.2 — 200 MB / 5 h cap pauses the second file at 200 MB total; next period resumes from the offset. (T043)
- [ ] SC-3.5.3 — Grant denied → chunk fallback or notice; no exact-start promise in the copy. (T045)

## 3.6 Settings + per-download options

- [ ] FR-3.6-01 — Settings: speed cap, full-speed-when-away, proxy + kind, Wi-Fi-only, metered, charging-only, many-connections. (T048, test T047)
- [ ] FR-3.6-02 — Every setting writes through `EngineSettings` setters; the engine reacts live; every write survives a restart. (T048, test T047)
- [ ] FR-3.6-03 — `proxy_type` kind selector is Settings-only; per-download proxy inherits the global kind. (T048, test T047)
- [ ] FR-3.6-04 — Settings copy is minimal professional English, no extra labels. (T049, test T047)
- [ ] FR-3.6-05 — Credentials stored in Keystore + Tink, never in Room rows or logs. (T051, test T050)
- [ ] FR-3.6-06 — FTP + proxy resolve credentials from the store. (T052, test T050)
- [ ] FR-3.6-07 — Lost key fails safe (`FTP_CREDENTIAL_UNAVAILABLE`), never a crash. (T051, test T050)
- [ ] FR-3.6-08 — Per-download options: folder, name, category, checksum, Referer, User-Agent, Cookie. (T054, test T053)
- [ ] FR-3.6-09 — Per-download cap and global cap combine as min; per-download proxy wins for that download. (T054, test T053)
- [ ] FR-3.6-10 — Malformed checksum is rejected at add time. (T054, test T053)
- [ ] SC-3.6.1 — 500 KiB/s cap throttles within 1 s; Wi-Fi-only flip parks a mobile download; writes survive restart. (T047)
- [ ] SC-3.6.2 — Keystore+Tink round-trip; no credential in rows/logs/diagnostics; lost key fails safe. (T050)
- [ ] SC-3.6.3 — 1 MiB/s per-download under a 500 KiB/s global runs at 500 KiB/s; per-download proxy wins; options persist after kill -9. (T053)

## 3.7 "Full speed when away"

- [ ] FR-3.7-01 — Away = screen OFF or 1 minute without interaction. (T056, test T055)
- [ ] FR-3.7-02 — Toggle lifts only the global cap; per-download caps still bind. (T056, test T055)
- [ ] FR-3.7-03 — The setting explains itself in one honest line. (T057, test T055)
- [ ] SC-3.7.1 — Screen OFF = away; 1 min idle = away; 10 s off = not away; toggle OFF = cap never lifts. (T055)

## 3.8 Batch add + bulk actions + on-complete

- [ ] FR-3.8-01 — Batch add probes links 4 at a time; failures listed with reasons, none blocking the batch. (T059, test T058)
- [ ] FR-3.8-02 — Batch add respects the queue cap. (T059, test T058)
- [ ] FR-3.8-03 — The list stays responsive while probing. (T059, test T058)
- [ ] FR-3.8-04 — Bulk Start all / Pause all / Remove all act on the multi-select or whole branch. (T061, test T060)
- [ ] FR-3.8-05 — Bulk remove asks with the count and offers keep-files. (T061, test T060)
- [ ] FR-3.8-06 — On-complete: notify + open file. (T061, test T060)
- [ ] FR-3.8-07 — All UI write actions go through `DownloadCommands`. (T063, test T062)
- [ ] FR-3.8-08 — `DownloadCommands` never touches Settings. (T006, test T062)
- [ ] FR-3.8-09 — Unknown download id is a no-op everywhere. (T006, test T062)
- [ ] SC-3.8.1 — 100 links → 100 probed (4 at a time), failures listed, none blocking; list responsive. (T058)
- [ ] SC-3.8.2 — Select 10 → Pause all pauses all 10; Remove all with keep-files leaves files; open file works. (T060)
- [ ] SC-3.8.3 — No UI file imports engine or Room write paths; no settings access in `:automation`; unknown id no-ops. (T062)

## 3.9 Onboarding

- [ ] FR-3.9-01 — Onboarding runs once, ≤4 steps, skippable to Downloads. (T065/T066, test T064)
- [ ] FR-3.9-02 — NIA is offered default OFF; OFF keeps safe fixed defaults. (T065, test T064)
- [ ] FR-3.9-03 — Analytics default OFF; crash reporting is Play vitals only. (T065, test T064)
- [ ] FR-3.9-04 — Help page lists OEM battery steps + the system-settings row. (T068, test T067)
- [ ] FR-3.9-05 — No `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` request anywhere. (T068, test T067)
- [ ] FR-3.9-06 — Settings → Diagnostics shows the latest rebuild, the HealLog summary, and a diagnostics-export action; a RUNNING row at rebuild time rests as PAUSED. (T068a, test T067a)
- [ ] SC-3.9.1 — Fresh install shows the flow once; skip reaches Downloads; NIA stays OFF unless turned on; no permission before its context. (T064)
- [ ] SC-3.9.2 — Help lists OEM steps; the row opens the battery screen; no ignore-optimization request exists. (T067)
- [ ] SC-3.9.3 — After a corrupt-DB rebuild, Diagnostics shows "Database rebuilt — N downloads restored" and the list is intact; no rebuild → "No rebuilds"; the export contains no secret. (T067a)

## 3.10 History, search, filters, storage manager

- [ ] FR-3.10-01 — History shows completed + failed downloads with FTS search. (T071, test T069)
- [ ] FR-3.10-02 — FTS index is transaction-consistent and rebuildable from truth. (T070, test T069)
- [ ] FR-3.10-03 — Filters by name/type/site/date/size/status + tags. (T071, test T069)
- [ ] FR-3.10-04 — Storage manager shows space analysis, biggest/oldest/duplicates by name+size. (T073, test T072)
- [ ] FR-3.10-05 — Auto-delete is opt-in, default OFF, 30 days, files-only default; the choice is shown every run. (T073, test T072)
- [ ] FR-3.10-06 — Auto-delete never touches a running download. (T073, test T072)
- [ ] SC-3.10.1 — 5,000 rows: "report" under 200 ms, paged; tag filter exact; rebuild matches. (T069)
- [ ] SC-3.10.2 — 5 biggest listed correctly; auto-delete only completed files older than 30 days; running download never cleanable. (T072)

## 3.11 Post-processing + preview

- [ ] FR-3.11-01 — Post-processing: checksum verify, extract, auto-move/rename as bounded background jobs with progress. (T075, test T074)
- [ ] FR-3.11-02 — ZIP stdlib, AES-ZIP zip4j, 7z Commons Compress; RAR not supported ("open with"). (T075/T076, test T074)
- [ ] FR-3.11-03 — Corrupt zip errors clearly with the original intact; password zip asks once; path-traversal entries refused. (T075, test T074)
- [ ] FR-3.11-04 — Preview: Media3 image/audio/video + zip contents listing. (T078, test T077)
- [ ] FR-3.11-05 — Sequential mode is a per-download planner mode, opt-in, with the speed-cost note. (T079, test T077)
- [ ] FR-3.11-06 — Preview of a finished file only; never reads a `.part`. (T078, test T077)
- [ ] SC-3.11.1 — 500 MB zip extracts with progress; corrupt zip errors with the original intact; password zip asks once; `.rar` offers "open with". (T074)
- [ ] SC-3.11.2 — Finished MP4 previews; 50% sequential MP4 plays from the start while downloading; VERIFYING/PUBLISHING preview blocked; no `.part` read. (T077)

## 3.12 Quick-access surfaces

- [ ] FR-3.12-01 — Share target "Add to NeoDM" uses the same probe-then-add flow. (T081, test T080)
- [ ] FR-3.12-02 — Foreground clipboard prompt offers exactly the copied URL, one line, dismiss never repeats for that URL. (T081, test T080)
- [ ] FR-3.12-03 — No clipboard read while backgrounded, anywhere. (T081, test T080)
- [ ] FR-3.12-04 — QS tile pauses/resumes all through `DownloadCommands`; label reflects real state. (T083, test T082)
- [ ] FR-3.12-05 — App shortcuts: Add download, Pause all — deep links into real flows. (T084, test T082)
- [ ] FR-3.12-06 — Widget is event-driven, coalesced ≤1 update/5 s, no periodic job. (T084, test T082)
- [ ] SC-3.12.1 — Copy URL → foreground → prompt offers that URL; dismiss → no repeat; no background read. (T080)
- [ ] SC-3.12.2 — Tile tap pauses all and flips to "Resume all"; widget shows progress within 5 s of a state change with no timer wake. (T082)

## 3.13 Personalization, accessibility, privacy

- [ ] FR-3.13-01 — Themes: Light / Dark / AMOLED pure-black / Material You, Settings choice, no restart. (T086, test T085)
- [ ] FR-3.13-02 — All layouts `start`/`end`; all copy in `strings.xml`; per-app language wired. (T087, test T085)
- [ ] FR-3.13-03 — Shipped copy stays professional English only. (T087, test T085)
- [ ] FR-3.13-04 — Every interactive element has an accessibility label; progress announced as text. (T089, test T088)
- [ ] FR-3.13-05 — Adaptive layouts via WindowSizeClass (list+detail side by side on large widths; phone unchanged). (T090, test T088)
- [ ] FR-3.13-06 — Animator-off disables decorative motion; Lite-mode toggle exists. (T090, test T088)
- [ ] FR-3.13-07 — Biometric app-lock: opt-in, locks on background, device credential to unlock. (T092, test T091)
- [ ] FR-3.13-08 — Lock-screen privacy toggle hides filenames on the lock screen. (T092, test T091)
- [ ] FR-3.13-09 — Incognito downloads appear nowhere in history, recents, or search. (T093, test T091)
- [ ] FR-3.13-10 — Settings copy rule holds on every Phase 3 screen. (T049, test T085)
- [ ] SC-3.13.1 — AMOLED pure-black; Material You follows the wallpaper; RTL mirrors without clipped text; no hardcoded left/right. (T085)
- [ ] SC-3.13.2 — TalkBack completes add → download → complete with no unlabeled control; 840dp shows list+detail; animator-off disables motion. (T088)
- [ ] SC-3.13.3 — App-lock on → background + foreground asks biometric; lock-screen toggle hides filenames; incognito invisible everywhere. (T091)

## 3.14 Power features

- [ ] FR-3.14-01 — Per-download priority reorders at once (`priority DESC, createdAt ASC`). (T095, test T094)
- [ ] FR-3.14-02 — Per-queue concurrency 1–8, enforced at promotion. (T095, test T094)
- [ ] FR-3.14-03 — File-conflict policy: Rename default / Overwrite / Skip (→ FAILED/`FILE_EXISTS`). (T095, test T094)
- [ ] FR-3.14-04 — Custom headers / Referer / User-Agent profiles, stored as a reference, sent on every request incl. retries. (T097, test T096)
- [ ] FR-3.14-05 — Per-site HTTP Basic/Digest credentials through the 3.6 store. (T097, test T096)
- [ ] FR-3.14-06 — `cookies.txt` (Netscape) import with per-line error reporting. (T097, test T096)
- [ ] FR-3.14-07 — Pattern expander: `[01-20]` ranges, zero-padded, 100 cap, reject-with-count past 100. (T099, test T098)
- [ ] FR-3.14-08 — Mirrors: ordered, tried only after primary fails, validators must match. (T100, test T098)
- [ ] FR-3.14-09 — A mirror mismatch is skipped and HealLog-recorded, never silently accepted. (T100, test T098)
- [ ] FR-3.14-10 — Per-site rules: capture mode, folder, UA profile, max connections, extra-headers reference. (T102, test T101)
- [ ] FR-3.14-11 — "Only when" conditions (charging, battery, thermal) park with named `WAITING_NETWORK` reasons and staggered resume. (T103, test T101)
- [ ] FR-3.14-12 — VPN-only parks everything with `VPN_REQUIRED` when the VPN is off. (T103, test T101)
- [ ] FR-3.14-13 — Bandwidth profiles: day/night windows, current profile on the hero. (T105, test T104)
- [ ] FR-3.14-14 — Opt-in DoH with a user-chosen endpoint; no hard-coded endpoint. (T105, test T104)
- [ ] FR-3.14-15 — Settings + list backup/restore: JSON without secrets; restore re-enqueues as QUEUED, never auto-starts; skipped rows reported. (T106, test T104)
- [ ] SC-3.14.1 — High-priority jumps the queue; cap 2 never runs 3; Skip leaves FAILED/`FILE_EXISTS`, file untouched. (T094)
- [ ] SC-3.14.2 — Referer on probe + every segment; wrong credential fails fast; `cookies.txt` with 1 bad line reports line 3, imports 2. (T096)
- [ ] SC-3.14.3 — `file[01-20].jpg` → exactly 20 rows; 150-URL pattern rejected with the count; 404 primary completes from its mirror. (T098)
- [ ] SC-3.14.4 — Never site never auto-captures; charging-required parks/resumes on plug-in; VPN-only parks with `VPN_REQUIRED`. (T101)
- [ ] SC-3.14.5 — Night profile lifts the cap at midnight, restores at 06:00; DoH resolves via the chosen endpoint; backup restores as QUEUED with no secret. (T104)
