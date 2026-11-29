# Commands migration audit (Phase 3, T063)

Date: 2026-11-28 ~04:05 PKT. Auditor: lane C. Scope: every UI write
path built in 3.1–3.7 must go through `DownloadCommands` (lane A
T006, `automation/.../DownloadCommands.kt`); no UI file may write to
the engine or Room directly. The T062 architecture test enforces the
import side; this audit is the behaviour side.

## Audited — clean

- **3.3 QueueScreen / QueueViewModel** (lane B): `commands.list()`
  for summaries; start/stop go through `commands.startQueue` /
  `commands.stopQueue`. The screen never touches the engine.
- **3.3 DownloadDetailScreen** (lane B): reads live progress via
  `engine.observe(id)` — a READ, allowed. All actions are callbacks
  wired by the caller through `DownloadCommands` (KDoc line 51).
  No direct engine write from the screen.
- **3.5 SchedulerScreen** (lane C): state hoisted; the only write is
  the `onSave` callback (the caller persists the schedule). No
  engine/Room access.
- **3.6 SettingsScreen** (lane C): writes `EngineSettings` only
  (theme, caps, proxy, network, privacy toggles). Settings writes are
  not download commands — out of scope, no migration needed.
- **3.7 Away detection** (lane C): no UI write path at all
  (`AppPresenceProvider` + `SpeedLimiter`).
- **3.8 BatchAddScreen / BulkActionsBar** (lane C): add path is
  `DownloadCommands.add` via callbacks; bulk actions are callbacks
  the caller wires to `commands.pause/resume/remove`. No direct
  engine/Room access in either file.

## Design note — queue CRUD has no command surface

`QueueViewModel.kt:75` creates a queue via
`queueRepository.insert(QueueEntity(...))` directly. This is queue
CRUD, not a download command — `DownloadCommands` has no
`createQueue`/`renameQueue`/`deleteQueue` — and the T062 test does
not forbid it. Recorded as a question for the gate, not a defect:
either queue CRUD stays a repository write from the ViewModel, or a
command surface is added for it. No change made in this lane.

## Re-audit (2026-11-28 ~05:50 PKT) — screens landed, both clean

- **3.1 AddDownloadSheet / AddDownloadViewModel** (lane A): probe
  runs through `commands.probe(url)` (ViewModel:184); Start
  enqueues through `commands.add(EnqueueRequest(url,
  fileNameOverride, categoryId, queueId, startNow))`
  (ViewModel:216–224) — the whole sheet path, including the
  category / queue / Start-now-Later choices, goes through
  `DownloadCommands`. No row is created before Start; a failed
  or trapped probe creates none. Clean.
- **3.3 DownloadsListScreen / DownloadsListViewModel** (lane B):
  rows are reads only (branch queries + `commands.list()`
  summaries); per-row tap is navigation (`onDownloadClick`).
  The only writes are the T061 bulk actions, added by lane C
  into the ViewModel (`startAll` / `pauseAll` / `removeAll`,
  ViewModel:142–161) — each goes through
  `commands.resume` / `commands.pause` / `commands.remove`,
  filtered by the row's status (start = PAUSED only, pause =
  RUNNING only). The `BulkActionsBar` is appended in the screen
  (whole-branch mode, `branchCount = rows.size`; the Clear
  button shows only with a selection, which the list does not
  have yet). Clean.

## Verdict

**Complete.** Every UI write path built in 3.1–3.7 goes through
`DownloadCommands`; the two missing screens are now audited
and clean. The queue-CRUD question above stands as a gate
question (repository write from QueueViewModel, not a download
command), not a defect.
