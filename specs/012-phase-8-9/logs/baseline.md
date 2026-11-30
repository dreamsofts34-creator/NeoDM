# Baseline (Phase 8.1, T001/T002/T005/T006)

Recorded 2026-11-30, Lane 8.1. Pre-change tree = the spec 011 (Phase 6–7) gate state.

## T001 — baseline green (compile checks only)

- Spec 011 gate CLOSED 2026-11-29 22:28 PKT: spec 011 99/100 (only T002 open), **1,194/1,203 checks green** — relay 16/16, `:mcp` 73/73, `:automation` 17/17, `:core-runtime` 90/90, `:core-network` 68/68, `:core-engine` 404/412 (+8 judged), `:feature-browser` 123/123, `:feature-downloads` 97/97, `:app` 100/100, `:harness` 69/69, `:feature-extractor` 74/74, `:feature-torrent` 1/1, `:core-data` 62/63 (1 flake).
- `:app:assembleDebug` BUILD SUCCESSFUL in 2m 49s, APK 115,017,272 bytes (DEBUG build, unshrunk dex ~101 MB + ~18 MB Netty QUIC desktop natives; release in Phase 8.4 will be much smaller — exact size measured there).
- Proxy defect CLOSED 2026-11-30 ~09:07 PKT: full `ProxyHarnessTest` **9/9 GREEN** on the VPS. Root cause was a test/harness size mismatch (test expected 64 MiB, harness served its 10 MiB default) — NOT an engine bug; engine exonerated, no engine code changed.
- 6 real production bugs found and fixed in the Phase 6–7 gate; all in the tree, none reverted.
- This lane's compile confirmation: the parent compile-checks the 8.1 tree on the VPS (`:core-engine:compileDebugUnitTestKotlin` at minimum) and reports back. No suite execution during this build, per the workflow rule.

## T002 — harness 1 GiB flag + measurement tools

- Harness `--file-size 1GiB` parses: `HarnessConfig.parseBytes` handles `GIB` → 1024³. No harness code change needed. Gate command: harness started with `--file-size 1GiB` (equivalently `NEODM_HARNESS_FILE_SIZE=1073741824`).
- 1 GiB disk requirement: MOOT — the harness serves deterministic bytes on demand (byte `i` = `(i + generation - 1) % 256`); nothing materialises 1 GiB on disk.
- 1 GiB time requirement: REAL — 20 runs × 1 GiB per cost measurement (10 enabled + 10 suppressed), × 4 tunings for the full A/B = 80 runs. At localhost speed each 1 GiB run is a few seconds; budget several minutes for the full A/B on the VPS.
- `:macrobenchmark` exists (`StartupBenchmark`, `DownloadBenchmark`, `BaselineProfileGenerator`, `BenchmarkConfig`); `perf-budgets.md` + `scripts/perf/check_budgets.py` exist and are the 2.13 versions. No rebuild here.

## T005 — checkpoint code sites, re-grepped 2026-11-30 (line numbers moved again after spec 011)

- `checkpointSegment`: `EngineImpl.kt:4514` (spec cited :3452; lane plan re-grepped :4029 on 2026-11-28).
- Read-loop tick conditions (`if (now - lastCheckpointMs >= deviceProfile.checkpointIntervalMs || downloaded - lastCheckpointBytes >= checkpointBytesThreshold)`): `:4239` (`segmentAttempt`, parallel) and `:5852` (`downloadAttempt`, single-stream).
- `CHECKPOINT_BYTES = 4 MiB`: `EngineImpl.kt:6576` (spec :5198; lane plan :5918).
- `writerFactory`: field at `:229`; uses at `:3183` (`runSegmentWorkers`) and `:5611` (`downloadAttempt`).
- `SegmentWriter.force()`: `SegmentWriter.kt:68` — CONFIRMED unchanged (`channel?.force(false)`).
- `PRAGMA synchronous = FULL`: `DataModule.kt` comment block `:38-42`, `execSQL` at `:49`, callback registered `:71` — CONFIRMED.
- Checkpoint intervals: `DeviceProfile.forTier` — LOW 3000 / MID 2000 / HIGH 1000 ms (`checkpointIntervalMs` field `DeviceProfile.kt:33`).
- `CHECKPOINT_BYTES` also referenced at `EngineImpl.kt:228` (`checkpointBytesThreshold` field, default `CHECKPOINT_BYTES`).
- Line numbers are a starting point, not a contract — they move as code changes; re-grep at GO.

## T006 — torrent placeholder state

- `:feature-torrent` ships no production classes (main tree empty; only `TorrentPlaceholderTest.kt` in test). `TransferKind.TORRENT` exists (`DownloadStatus.kt:31`). `Transport` = HTTP, FTP, FTPS only — NO `TORRENT` value (`DownloadStatus.kt:34-38`).
- Owner order 2026-11-30 09:24 PKT: torrent DEFERRED — skip 9.1 (T049–T054) + 9.2 (T055–T080) for now; revisit after the Alpha release. The v5→v6 Room migration (9.2) is deferred with it. This does not change the placeholder state recorded here.
