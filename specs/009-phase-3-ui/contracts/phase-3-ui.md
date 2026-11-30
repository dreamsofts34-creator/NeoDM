# Contract: Phase 3 — App Shell, Downloads UI, Queues, Scheduler

Normative rules for the Phase 3 build. Every rule is testable; the combined Phase 3 gate proves each § or lists it as an open on-device row.

## §1. Add-download flows (3.1)

1.1 Every intake path probes before creating a row. A direct Room insert of an unprobed download is a contract violation (caught by an architecture test: no UI file may call `DownloadRepository.insert` except through `DownloadCommands.add`).
1.2 The probe card shows exactly: file name, size (or "unknown size"), `Resumable` when range-supported, category, queue, Start now / Later. No other field is shown before the probe returns.
1.3 `ACTION_VIEW` filters cover downloadable MIME types and extensions only. A filter that matches `text/html` navigation is a violation.
1.4 Shared text with several URLs takes the first; shared text with no URL creates nothing and says so.

## §2. List + categories (3.2)

2.1 Branches are Room queries; the list is a `LazyColumn` with stable keys (`download id`) and `contentType`. A `Column` + `verticalScroll` list is a violation.
2.2 Rows show only engine-reported state. A row must never show a stage the engine did not report (no guessed "connecting", no fake percentage when `totalBytes` is null).
2.3 Category resolution order: per-download category → extension match → General. A deleted custom category falls back to General; files are never moved by a category delete.
2.4 Sort and filter choices persist per branch in DataStore (not in memory).

## §3. Details + notifications (3.3)

3.1 The detail screen reads `DownloadEvent.Progress.segmentRanges` for the segment map and draws it only while visible.
3.2 Exactly one combined + one per-download notification exist per active set, on channel `neodm_downloads` (LOW). No new channel is created.
3.3 Notification actions go through `DownloadCommands` and acknowledge within 100 ms (the action updates the row state at once; the engine follows).
3.4 `POST_NOTIFICATIONS` is requested in context at the first download only. Denial never stops a download.
3.5 Progress UI updates obey the tier tick (LOW 1 Hz / MID 2 Hz / HIGH 2–4 Hz). The UI never reads the DB per frame and never blocks the engine.

## §4. Queues (3.4)

4.1 Main + Synchronization are seeded by the migration. A queue is the query in FR-3.4-03; no in-memory queue list may exist.
4.2 Promotion enforces `maxConcurrent` (default 4, range 1–8) at promotion time. Counting RUNNING rows after the fact is not enforcement.
4.3 Queue deletion moves items to Main first (repository-enforced, single transaction). A delete that orphans a row is a violation.
4.4 Failed items re-queue at the end with `nextRetryAt` ≥ 30 s (the 2.4 rule), at most 3 queue-level retries.

## §5. Scheduler (3.5)

5.1 A window is a permission to run a chunk, never a promise to start at an exact minute. The words "02:00:00 exact start", "auto-start on reboot", and "overnight without the user on every phone" must not appear in code, UI copy, or docs as promises.
5.2 The scheduler drives `WorkChunkHost.scheduleChunk` / `ExactAlarmHost.setExact` / `cancelChunk` only; it never calls the engine directly.
5.3 Window close checkpoints and pauses; no segment is killed mid-write.
5.4 Cap accounting counts bytes the engine actually wrote in the current period, in the same transaction as the checkpoint. `WAITING_LIMIT` is entered when spent and exited at the next period without a user tap.
5.5 The exact-alarm rung is attempted only with the grant; without it the window uses chunks/notification and the UI states the precision honestly.

## §6. Settings + credentials (3.6)

6.1 Every 2.5/2.10/2.11 hook is surfaced in Settings with minimal professional English copy (owner Settings copy rule). No extra labels, no long explanations.
6.2 The production `CredentialStore` is Keystore (AES/GCM) + Tink AEAD behind the existing interface. `EncryptedSharedPreferences` / `security-crypto` is not used.
6.3 A credential value never appears in Room, a log, an error string, a backup, or a diagnostics export. `resolve` never logs the value. (Gate greps prove this.)
6.4 Per-download overrides beat globals per the 2.11 rules (row OR global for `wifiOnly`; nullable `allowMetered` inherits when null; effective rate = min(per-download cap, global cap)).

## §7. Full speed when away (3.7)

7.1 Away = screen OFF, or 1 minute without app interaction (adopted proxy signal). The desktop input-inactivity signal is not claimed to exist.
7.2 The bypass lifts only the global cap, only when the toggle is ON, and only while away. A per-download cap always binds.
7.3 UI copy states the adaptation honestly (FR-3.7-03).

## §8. Batch + bulk + commands (3.8)

8.1 Batch probes run at most 4 concurrently; a failed probe is listed with its reason and never blocks the batch.
8.2 `DownloadCommands` (`list/add/pause/resume/remove/startQueue/stopQueue`) in `:automation` is the single write path for UI. No UI file may import the engine or Room write paths directly (architecture test). `startQueue`/`stopQueue` have no engine method — they are implemented in the command layer via queue promotion control (repositories + supervisor pause/resume of the queue's items), not by delegating to a `DownloadEngine` method that does not exist.
8.3 `DownloadCommands` has no settings access — no command reads or writes a setting (architecture test + grep).
8.4 `remove` pauses a running download first; files are deleted only on explicit instruction (default keeps files).

## §9. Onboarding (3.9)

9.1 Onboarding is at most 4 steps, runs once, and asks no permission before its context appears.
9.2 NIA is offered with default OFF; the offer is never forced.
9.3 Crash reporting is opt-in (Play vitals only); analytics is default OFF. No third-party crash/analytics SDK is added.
9.4 The battery guide uses an intent to the system screen; `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is never requested (gate grep).
9.5 Settings → Diagnostics shows the latest Doctor rebuild ("Database rebuilt — N downloads restored", or "No rebuilds"), the HealLog summary newest first, and a diagnostics-export action. The export contains no credential value (gate grep). A RUNNING row at rebuild time rests as PAUSED (T048), never silently resumed. The debug `SelfHealActivityScreen` is the screen body, moved under Settings; it stays out of the release bottom nav.

## §10. History + storage (3.10)

10.1 History is the `downloads` rows plus the `downloads_fts` FTS4 index. The index is rebuilt from the truth on demand and never presented as a second truth.
10.2 Search results are paged; no full-table load on a low-end device.
10.3 Auto-delete is opt-in, OFF by default; when on, the user chooses files-only or files+records, shown every time the rule runs. Cleanup never touches a running, queued, or paused download.
10.4 Duplicate cleanup uses name+size only. The hash-based duplicate index is Phase 6.3 and is not built here.

## §11. Post-processing + preview (3.11)

11.1 Extract: ZIP via `java.util.zip`, AES-ZIP via zip4j, 7z via Apache Commons Compress — each license-verified at implement time. RAR is not supported; "open with" is offered.
11.2 A path-traversal entry (`../`) in an archive is refused and reported; nothing escapes the target folder.
11.3 Extraction is memory-bounded (streaming, never the whole file in RAM) and runs as a bounded background job with progress.
11.4 Preview uses Media3 and never modifies the file; preview of VERIFYING/PUBLISHING is blocked with the reason; preview never reads a `.part` file.
11.5 Sequential mode is a planner mode (`sequential` flag, in-order segments), opt-in per download, with the speed cost stated in one line.

## §12. Quick-access surfaces (3.12)

12.1 No background clipboard read exists anywhere. The prompt fires only on foreground with a URL on the clipboard, and never repeats for a dismissed URL.
12.2 The Quick Settings tile calls `DownloadCommands` and reflects the real state.
12.3 The Glance widget updates on download state change, coalesced to at most one update per 5 s, with no periodic refresh job.
12.4 Shortcuts deep-link into the real flows, never into debug screens.

## §13. Personalization, accessibility, privacy (3.13)

13.1 Themes: Light / Dark / AMOLED (pure-black) / Material You (system dynamic color). The choice applies without restart.
13.2 All layouts use `start`/`end`; all copy lives in `strings.xml`; per-app language is wired (`localeConfig`). Shipped copy stays professional English only — no Urdu/Arabic translations in this spec.
13.3 Every interactive element has an accessibility label; the add → complete flow completes with TalkBack.
13.4 Tablet/foldable layouts adapt via `WindowSizeClass`; the phone layout is unchanged.
13.5 Biometric app-lock is opt-in; lock-screen privacy hides filenames (`VISIBILITY_PRIVATE`); incognito rows are excluded from history, recents, and the FTS index by every query.
13.6 Analytics stays default OFF; no analytics SDK is added.

## §14. Power features (3.14)

14.1 Priority feeds the queue order; per-queue concurrency (1–8) is enforced at promotion; conflict default is Rename; Skip leaves FAILED/`FILE_EXISTS`.
14.2 Custom headers/Referer/UA are stored as a reference and sent on every request including retries. Site credentials go through the 3.6 store; a wrong credential fails fast with the auth reason and never retries silently.
14.3 Pattern batches expand to at most 100 URLs; past 100 the pattern is rejected with the count shown.
14.4 Mirrors implement the 2.12 `MirrorProvider` hook: tried only after the primary fails, accepted only when validators match; a mismatch is skipped with a HealLog entry.
14.5 Site rules are evaluated at add time and shown on the row. "Only when" conditions and VPN-only reuse the 2.11 policy engine and park in `WAITING_NETWORK` with the reason named.
14.6 Bandwidth profiles switch the global cap by time window as a settings change, not a scheduler window. DoH is opt-in, default OFF, with no hard-coded endpoint.
14.7 Backup/restore exports downloads + settings as JSON without secrets; restore re-enqueues as QUEUED (never auto-starts — T048) and reports skipped rows with reasons.
