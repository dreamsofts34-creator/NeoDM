# Proxy defect — diagnosis log (started 2026-11-30 ~01:05 PKT)

## Verdict so far (VPS re-run, finished 22:51 PKT 2026-11-29)

`ProxyHarnessTest` on a clean VPS: **9 tests, 6 failed, BUILD FAILED in 19m 4s.**
The gate's "ENVIRONMENTAL" verdict (sandbox egress policy) is **DISPROVEN**.

6 failures, all `TimeoutCancellationException: Timed out waiting for 180000 ms`
at `ProxyHarnessTest$awaitStatus$2` (test polls the Room row for COMPLETED):
1. loopback hostname bypasses the proxy
2. proxy credentials never appear in Room rows or logs
3. FTP through the SOCKS proxy completes with a matching hash
4. global HTTP proxy carries every request
5. global SOCKS proxy carries the whole file
6. per-download override wins over the global proxy

3 legs PASS (all await FAILED): wrong proxy credentials → PROXY_AUTH_FAILED,
unreachable proxy → clear reason, FTP with HTTP-only proxy → clear reason.
So the engine's failure path works; only downloads that must COMPLETE through
a proxy never complete.

## Harness + proxy EXONERATED (curl reproduction, VPS, 01:03 PKT)

With the harness running (JAVA_HOME set — the installDist launcher needs it;
a manual start without JAVA_HOME fails silently, which invalidated the first
curl attempt):
- direct `GET /range-ok/file.bin`: **200, 10,485,760 bytes**
- via HTTP proxy 18031: **200, 10,485,760 bytes**
- via SOCKS5 18034: **200, 10,485,760 bytes**
- all three files byte-identical (md5 `8e53463838adc859873bbb1a172e1ab1`)

The harness file server and both proxy fronts work. The defect is in the
ENGINE's proxy path (or the test's await of it), not the harness.

## Open question

Hang vs fast-fail? The 6 legs only await COMPLETED, so a download that fails
fast (row → FAILED) would ALSO time out at 180s and mask the real reason.
The single-leg run below will capture the harness proxy-log to answer the
first half: did the engine's requests reach the proxy at all?

## Single-leg diagnostic (launched 01:05 PKT, VPS, detached)

`/root/proxy-oneleg.sh` — runs ONLY `global HTTP proxy carries every request`,
then curls `GET /__harness/proxy-log` and `GET /__harness/log` BEFORE stopping
the harness. Outputs: `/root/gate-proxy-oneleg.log`,
`/root/proxy-log-after-oneleg.json`, `/root/harness-log-after-oneleg.json`.

- proxy-log EMPTY after the run → engine never talked to the proxy
  (config/selector not applied, or the client never built with it).
- proxy-log HAS entries but download never completes → hang is in the
  transfer (Range/segments, gzip, concurrency, timeouts).

## Single-leg result (finished ~01:47 PKT, VPS)

`global HTTP proxy carries every request` STILL FAILED (BUILD FAILED in 3m 15s,
test time 180.454s = the full awaitStatus timeout). BUT the captured logs
prove the transfer itself SUCCEEDED:

- proxy-log: 6 entries, all `status 206`, all through listener 18031:
  probe (1 byte) + 4 segments × 2,621,440 bytes + one extra 1,114,112 bytes.
- harness file log: same 6 requests, userAgent `okhttp/5.4.0`, all 206:
  probe `bytes=0-0`, segments `0-2621439`, `2621440-5242879`,
  `5242880-7864319`, `7864320-10485759`, plus an extra
  `bytes=1507328-2621439` (1,114,112 bytes).
- The extra request is a **dynamic re-split (steal)**: segment 1
  (`0-2621439`) was slow, so another worker stole its tail
  (`1507328-2621439`). It arrived ~24ms after the last segment started.
- fileRequests.size (6) == proxied.size (6) — the test's log-equality
  assertion would hold. The failure is the awaitStatus timeout: the Room
  row never reached COMPLETED even though every byte was served by ~1s in.

**Revised diagnosis: the proxy works. The hang is in the engine's
POST-transfer phase — segment completion / finalize (merge/hash/Room commit)
after a re-split (steal).** The proxy only makes it reproduce reliably
(it adds enough latency/jitter to trigger the steal; without the proxy the
segments finish before any steal, so non-proxy tests pass). This looks like a
Phase 2.2 dynamic re-splitting completion-accounting bug, NOT a proxy bug.
Next: read EngineImpl's segment-completion/finalize path (what happens after
the last segment's bytes arrive, and how a stolen segment is reconciled) and
find where it stalls.

## Completion path (read 2026-11-30 ~04:47 PKT, EngineImpl.kt)

- `runParallel` → `runSegmentWorkers` → on `ParallelOutcome.Completed`
  emits final progress + `publishStep` (marks COMPLETED). The stall is
  inside `runSegmentWorkers`.
- `runSegmentWorkers` (line 3176): launches one worker per segment; each
  sends exactly one `SegmentResult` to an UNLIMITED channel; the supervisor
  `results.receive()`s them. On `Done` → `trySteal()`; on `Split` →
  `handleSplit()` + `trySteal()`. A prior hang of this exact shape
  (supervisor waiting on `receive()` forever) was fixed 2026-11-27 (SC-11.3)
  by reporting the outcome in the worker's CancellationException catch.
- Completion check (end of `runSegmentWorkers`): reads the Room segment
  table fresh; `complete = all segments DONE && sum(downloadedBytes) ==
  totalBytes`. If complete → `Completed`, else → `Failed("SEGMENT_INCOMPLETE")`.
  **Hang vs fast-fail is UNDETERMINED from the test output**: the test only
  awaits COMPLETED, so a fast `SEGMENT_INCOMPLETE` fail would ALSO time out
  at 180s. Both look identical.
- The steal in the single-leg run: segment 1 (`0-2621439`) was clipped at
  splitPoint 1507328 (victim had ~393,216 bytes live; thief takes
  `1507328-2621439`). `handleSplit` relaunches the shortened original
  (0-1507327) IF its row is still RUNNING, and launches the thief. **But
  the harness log shows NO re-request for the victim's remaining range
  (393,216-1,507,327)** — only the probe, 4 segments, and the thief. So
  either the relaunch never happened (victim row not RUNNING at split time)
  or the relaunched worker believed its range already complete (durable
  offset wrong). The victim's remaining ~1.1 MB was never re-downloaded —
  that is the prime suspect for `SEGMENT_INCOMPLETE` (total short) or a
  stranded segment (supervisor waiting on an outcome that never comes).
- Next experiment: add a temporary debug log to the completion check
  (freshSegments states + downloadedBytes + total + complete flag) and
  re-run the single leg on the VPS. That distinguishes hang vs
  SEGMENT_INCOMPLETE and names the offending segment row.

## Debug experiment (launched 2026-11-30 ~05:50 PKT, VPS, detached)

Static reading refined the suspect but could not settle it: the victim DID
download its full shortened range (0-1507327) before hitting the clip, so
there is NO missing range to re-download — the "victim's ~1.1 MB never
re-downloaded" theory is WRONG. The bytes are all present; the fault is in
the outcome/completion accounting after the steal.
TEMP debug printlns added to EngineImpl.kt (REMOVE after the run):
- `NEODM-DBG-OUTCOME` after every `results.receive()` (segment index +
  outcome type + liveWorkers) — shows which worker outcomes arrived.
- `NEODM-DBG-COMPLETION` in the completion check (segment table +
  total + complete flag) — shows whether runSegmentWorkers reached the
  check and what it decided.
Synced to the VPS (2 NEODM-DBG lines confirmed) and the single-leg run
re-launched (`/root/proxy-oneleg.sh` → `/root/proxy-oneleg2.out`,
`/root/gate-proxy-oneleg.log`). If the supervisor hangs, the OUTCOME log
names the missing worker; if it fails SEGMENT_INCOMPLETE, the COMPLETION
log names the offending segment row. Read the debug lines from the JUnit
XML `<system-out>` (or the Gradle log) after the run.

## Debug run 2 result (finished ~06:48 PKT, VPS) — the hang is AFTER the segments

NEODM-DBG lines from the XML system-out (leg still FAILED, 180.463s):
- `OUTCOME seg=2 Done`, `seg=3 Done`, `seg=1 Done`, `seg=0 Done`
  (liveWorkers 3→2→1→0) — all 4 workers finished.
- `COMPLETION id=1 total=10485760 totalBytes=10485760 complete=true`
  segs `0:DONE:0-2621439, 1:DONE:2621440-5242879, 2:DONE:5242880-7864319,
  3:DONE:7864320-10485759` — all DONE, total correct.
- **NO steal, NO thief in this run** (the 4 original segments finished
  before any steal could trigger). The earlier steal was incidental, NOT
  the cause. The re-split theory is DEAD.
- So `runSegmentWorkers` returned `Completed`, yet the test still timed
  out at 180s. The hang is AFTER the segments: in `runParallel`'s
  Completed branch (`emit` + `publishStep`) or in `publishStep` itself.
- `publishStep` (line 6168): VERIFYING → resolve folder/collision →
  `publisher.publish` (copy + SHA-256 hash + expectedHash check) →
  PUBLISHING → mark COMPLETED → hash-index write → completion consumer.
  It catches `PublishException` → `failRow(reason)` and generic
  `Exception` → `failRow("PUBLISH_FAILED")`. **A publish FAILURE would
  look exactly like a hang from the test** (it only awaits COMPLETED).
  The test kit uses `FakePublisher` (copy + `PublishStream.copyWithHashes`,
  nothing obviously blocking). So the stall is either a publish failure
  (hash mismatch → PublishException → FAILED row) or a hang inside
  publishStep (a suspend that never returns).

## Debug run 3 (launched ~06:59 PKT, VPS, detached)

Added 5 more TEMP printlns (7 total) inside `publishStep`:
`NEODM-DBG-PUBLISH enter` (part exists/len), `published` (uri/hash/
expected), `completed` (after the COMPLETED Room update), `failed`
(PublishException reason), `error` (generic Exception). Synced to VPS
(7 lines confirmed), single-leg re-launched (`/root/proxy-oneleg3.out`).
Read the PUBLISH lines from the XML system-out: they will show whether
publishStep entered, whether publish succeeded/failed, and whether the
row was marked COMPLETED. Then fix the root cause and REMOVE all 7
NEODM-DBG lines.

## Cleanup note (VPS)

`proxy-rerun.sh`'s `pkill -f "harness/bin/harness"` does NOT stop the harness:
the running process is java `com.dreamsofts.neodm.harness.MainKt` (cmdline has
the jar path, not `harness/bin/harness`). The harness (PID 27101) was left
running with all ports listening; killed 01:03 PKT with
`pkill -f "com.dreamsofts.neodm.harness.MainKt"` — ports free, 3,262 MB
available. Fix the pkill pattern in any future run script.

## Debug run #3 — ROOT CAUSE FOUND: HASH_MISMATCH (finished ~08:06 PKT 2026-11-30)

Leg STILL failed (BUILD FAILED 3m 38s, test 180.538s) but the PUBLISH
lines are decisive — it was NEVER a hang:

- `NEODM-DBG-PUBLISH enter id=1 status=VERIFYING partExists=true partLen=10485760`
- `NEODM-DBG-PUBLISH failed id=1 reason=HASH_MISMATCH`

All 4 segments DONE, total == totalBytes, part file the CORRECT length
(10,485,760) — but its SHA-256 does NOT match `expectedHash`. publishStep
called `failRow(HASH_MISMATCH)` fast; the test only awaits COMPLETED, so
the fast failure looked like a 180s hang. The "hang in publish/finalize"
wording is superseded: it is a fast publish FAILURE, reason HASH_MISMATCH.

What HASH_MISMATCH means: the part file has the right LENGTH but wrong
CONTENT (or the hash comparison is wrong). Two branches:
(a) content wrong — the segment writer placed bytes at wrong offsets
    (or a segment wrote stale/duplicate bytes);
(b) comparison wrong — `copyWithHashes` computed a wrong hash for a
    byte-perfect file (the Phase 2 gate already proved this shape once:
    digest() taken twice on the same instance — fixed since; see
    Publisher.kt comment ~line 176).

Expected values (computed locally, deterministic pattern byte o = o%256,
gen 1): full-file SHA-256
`aecf3c2ab8aca74852bca07b54136cecb3fdafdc35540068ed952c0b89538e0d`;
per-segment SHA-256 (all 4 identical, each 2,621,440 bytes, starts at a
multiple of 256) `b1ccfef6cbd6d79b9b77f126b2a2f1a58d8f3d54beccdeeec3b7f772453ffcee`.

## Debug run #4 — IN FLIGHT (relaunched ~08:15 PKT 2026-11-30)

3 more TEMP printlns added to the PublishException catch (10 NEODM-DBG
lines total): `seghashes` (SHA-256 of each quarter of the part file),
`firstdiff` (first offset where the byte differs from the deterministic
pattern; -1 = byte-perfect file, which would prove branch (b)).
Transfer note: rsync over the wrapper failed twice in a row
("connection unexpectedly closed") — the tunnel was flaky; the file was
transferred instead by `base64 | ssh base64 -d` (verified 10 lines on
the VPS). A stale-code run 4 was launched first, killed by PID
(`kill -9 33499 33447`; plain `pkill -f` did NOT kill it — one pkill
call also returned empty output, tunnel flakiness), then relaunched
(pid 34047) with the new code confirmed (`firstdiff` count 1).
Read `seghashes` + `firstdiff` from the XML system-out: if firstDiff
is -1, the bug is in copyWithHashes/comparison; if it is an offset,
the segment whose range contains it wrote wrong bytes — fix that
writer/comparison bug, then REMOVE all 10 NEODM-DBG printlns.

## Debug run #4 — FILE IS BYTE-PERFECT (finished ~08:20 PKT 2026-11-30)

Leg STILL failed (BUILD FAILED 3m 36s, test 180.55s) but the new lines
settle it:

- `seghashes ... hashes=b1ccfef6...,b1ccfef6...,b1ccfef6...,b1ccfef6...`
  — all four segment hashes EQUAL the locally computed expected
  per-segment SHA-256 (`b1ccfef6cbd6d79b...`).
- `firstdiff ... firstDiff=-1` — the part file matches the deterministic
  pattern (byte o = o%256, gen 1) at EVERY offset.

So the download, the proxy, and the segment writer are all CORRECT.
The bug is in the HASH COMPARISON — branch (b) proven.

## ROOT CAUSE — test/harness SIZE MISMATCH, not an engine bug

- `proxy-oneleg.sh` exports `NEODM_HARNESS_FILE_SIZE=67108864` (64 MiB)
  for the TEST, so `RealHarness.size` = 67,108,864 and
  `expectedHash` = deterministicSha256(64 MiB, gen 1)
  = `281e519df3077b557c6b03f5da83c4e8d397219259615dd7c3308f89cae8f2a6`.
- BUT the script starts the harness WITHOUT `--file-size`, so the
  harness serves its DEFAULT 10 MiB file (`HarnessConfig.fileSize`
  default `10L * 1024 * 1024`; the CLI option is `--file-size`).
- The engine correctly downloads the 10 MiB file the harness actually
  serves (partLen 10,485,760, byte-perfect) and correctly rejects it
  at publish: its hash (`aecf3c2a...`, the 10 MiB hash) != the expected
  64 MiB hash (`281e519d...`) → HASH_MISMATCH. The engine was RIGHT.
- The same omission is in `proxy-rerun.sh` (line 13) — so the VPS
  9-test re-run's 6 failures (22:51 PKT) have the SAME cause, not a
  proxy/engine defect. The gate's local proxy legs used the gate-proven
  harness start (`--file-size 64MiB`, quickstart.md §3) so their
  failure is a separate (environmental) matter, already judged.
- The gate's quickstart.md §3 already documents the rule: the harness
  start AND `NEODM_HARNESS_FILE_SIZE` must agree. Both diagnostic
  scripts violated it.

## FIX (applied 2026-11-30 ~08:35 PKT)

- `proxy-oneleg.sh` line 14 + `proxy-rerun.sh` line 13: harness start
  now `bin/harness --file-size 64MiB` (gate-proven form).
- All 10 NEODM-DBG printlns + TEMP-DEBUG comments REMOVED from
  EngineImpl.kt (local count 0, VPS count 0 — transferred by base64
  after rsync failed twice on the flaky tunnel).
- Debug run #5 relaunched (~08:35 PKT, pid 34879) with the fixed
  harness + clean engine: expect the leg GREEN. If green, re-run the
  full ProxyHarnessTest class on the VPS (delta rule) to close the
  "Proxy defect" as a setup bug and unblock Phase 8–9.

## CONFIRMATION — run #5 GREEN (finished ~08:45 PKT 2026-11-30)

- `BUILD SUCCESSFUL in 9s`, `ONELEG_EXIT:0`.
- XML: tests 1, failures 0, errors 0 — `PASS global HTTP proxy
  carries every request time: 1.538` (was 180.538s timeout).
- Debug lines clean (0 local, 0 VPS). The size-mismatch fix is
  PROVEN: with the harness serving 64 MiB (`--file-size 64MiB`)
  matching `NEODM_HARNESS_FILE_SIZE=67108864`, the leg passes and
  the hash matches. The engine was never broken.
- Full-class re-run launched ~08:48 PKT (`/root/proxy-fullclass.sh`,
  pid 35618, ~19 min): all 9 ProxyHarnessTest legs, same fixed
  harness, no installDist rebuild. When it is green, the "Proxy
  defect" is CLOSED as a setup bug and Phase 8–9 unblocks.

## CLOSED — full class GREEN (finished ~09:07 PKT 2026-11-30)

- `BUILD SUCCESSFUL in 11s`, `FULLCLASS_EXIT:0`.
- XML: tests 9, failures 0, errors 0 — ALL 9 legs PASS (0.08–0.79s
  each; the old 19m run was 6 × 180s timeouts, not real work).
- The "Proxy defect" is CLOSED as a test/harness setup bug. The
  engine was never broken: it downloaded byte-perfectly through the
  proxy and correctly rejected a mismatched hash. No engine code
  changed for this defect (only the two harness-start scripts gained
  `--file-size 64MiB`); all TEMP debug lines are removed (0 local,
  0 VPS). Phase 8–9 is UNBLOCKED.
