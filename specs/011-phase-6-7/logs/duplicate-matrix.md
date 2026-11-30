# Duplicate matrix — 6.3 (T007)

**Date**: 2026-11-29 (Lane 6) | **Tests**: `DuplicateCheckTest` (T028), `DuplicateHarnessTest` (T029, SC-6.3)
**Verdicts**: `NO_MATCH` | `SAME_URL` | `SAME_NAME_SIZE` | `PARTIAL_HASH_MATCH` | `EXACT_MATCH`
**Rules** (contract §4): cheap checks first (URL, then name+size); partial hash
(SHA-256 first 64 KiB ‖ last 64 KiB, two ranged requests) only after the user
confirms add; a warning never blocks; without range support, size+name only,
never a ranged request; the UI states the index covers only this app's downloads.

| # | Case | Setup | Expected verdict | Expected UI |
|---|---|---|---|---|
| 1 | Same URL | Completed download exists; add the same URL again | `SAME_URL` | Warning before any new network request, with original date |
| 2 | Same file, different name | Completed download `Movie.2024.mp4` (sha256 H); add a different URL serving the same bytes under `Film.mp4` | `PARTIAL_HASH_MATCH` (then `EXACT_MATCH` at completion) | Warning after confirm, with original date |
| 3 | Different file, same size | Completed download 64 MiB; add a different 64 MiB file (different bytes) | `NO_MATCH` | No warning |
| 4 | Same name + size, different bytes | Completed download `data.bin` 10 MiB; add same name + same size, different content | `SAME_NAME_SIZE` (cheap check) then `NO_MATCH` (partial hash differs) | Cheap warning at add; no hash warning after confirm |
| 5 | Range-unsupported server | Server answers 200 to Range (no 206); same name + size as a completed download | `SAME_NAME_SIZE` | Size+name warning only; no ranged request attempted (request-log assertion) |
| 6 | Running download, same URL | A download with the same URL is RUNNING; add it again | `SAME_URL` | Warning (the URL is already in the app) |
| 7 | Queued download, same URL | Same URL is QUEUED; add it again | `SAME_URL` | Warning |
| 8 | Same URL, original deleted | Completed download deleted (row pruned); add the same URL again | `NO_MATCH` | No warning (prune on row delete, FR-636) |
| 9 | Same file, no range, different name | Range-unsupported server; same bytes under a different name | `NO_MATCH` | No warning — without range there is no partial hash, and name differs |
| 10 | Partial hash match, size differs | Same first/last 64 KiB but different total size (crafted file) | `NO_MATCH` | No warning — partial lookup is keyed on (partialHash, sizeBytes) |
| 11 | Exact match at completion | Same bytes added and completed | `EXACT_MATCH` | Completion writes `hash_index` with the whole-file SHA-256 (single pass with the 2.7 verify) |
| 12 | Empty file (0 bytes) | Add a 0-byte file twice | `SAME_URL` if same URL, else `NO_MATCH` | No partial hash (no bytes to range); cheap checks only |
