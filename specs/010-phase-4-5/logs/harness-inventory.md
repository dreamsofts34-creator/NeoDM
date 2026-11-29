# Harness inventory — lane 4A setup (T002)

**Date**: 2026-11-27 (Phase B, lane 4A). **Source**: `harness/src/main/kotlin/com/dreamsofts/neodm/harness/ScenarioRegistry.kt`
(`FIRST_LIST`, `EXPECTED_COUNT = 28`) + `harness/SCENARIOS.md`.

## Present (28, first-list — DO NOT edit `FIRST_LIST`, DO NOT bump `EXPECTED_COUNT`)

| # | Scenario | Used by |
|---|---|---|
| 1 | `range-ok` | baseline |
| 2 | `no-range` | Phase 1 |
| 3 | `slow` | Phase 1 |
| 4 | `slow-range` | Phase 2.2 |
| 5 | `dropped-connection` | Phase 2.3 |
| 6 | `reset-connection` | Phase 2.3 |
| 7 | `reset-on-connect` | Phase 2.3 |
| 8 | `mid-download-change` | Phase 2.4 |
| 9 | `weak-etag` | Phase 1 |
| 10 | `http2-only` | Phase 2.1 (SC-003a negative control) |
| 11 | `gzip-range` | Phase 2.4 |
| 12 | `chunked` | Phase 1 |
| 13 | `head-405` | Phase 1 |
| 14 | `range-200` | Phase 1 |
| 15 | `out-of-range-416` | Phase 1 |
| 16 | `truncated-body` | Phase 2.4 |
| 17 | `rate-limited-429` | Phase 2.4 |
| 18 | `unavailable-503` | Phase 2.4 |
| 19 | `connection-limit` | Phase 2.6 |
| 20 | `forbidden-first-request` | Phase 2.4 |
| 21 | `forbidden-all-connections` | Phase 2.4 |
| 22 | `signed-url-expiry` | Phase 2.4 (engine side; reused by 4.4 T050) |
| 23 | `redirect-chain` | Phase 1 |
| 24 | `redirect-loop` | Phase 1 |
| 25 | `disk-full` | Phase 2.3 |
| 26 | `wifi-mobile-switch` | Phase 2.11 |
| 27 | `corrupted-byte` | Phase 2.7 |
| 28 | `captive-portal` | Phase 2.11 |

Extension pattern (used by T035): `HarnessServer.start(config, extraScenarios = …)` —
`ScenarioRegistry.build(extra)` appends extras after the 28 first-list ones.
`ScenariosDocTest` enforces exactly 28 registered = exactly 28 documented,
so an extra scenario is documented in `harness/SCENARIOS.md` but never counted
in `EXPECTED_COUNT`.

## Missing hooks this spec needs (added by later tasks, not here)

| Hook | Owner task | Notes |
|---|---|---|
| `media-pages` (cookie-gated page; 403 without the session cookie) | T035 (this lane, 4.2) | `MediaScenarios.kt` (new file) |
| `hls-manifests` (multi-variant + live-style + AES-128 + byterange) | T110 (5.2 lane) | `ManifestScenarios.kt` (new file) |
| `dash-manifests` (SegmentTemplate / SegmentTimeline / CMAF) | T110 (5.2 lane) | `ManifestScenarios.kt` (new file) |
| `signed-playlist-expiry` (expire mid-download → re-resolve → resume) | T131 (5.5 lane) | `SignedPlaylistScenarios.kt` (new file) |
| media-page scenarios for SC-4.5 (direct-MP4, HLS page, MSE/blob page) | T038 (lane 4B, 4.3) | Appends to `MediaScenarios.kt` |
| 500-image gallery page for SC-4.14 | T095 (lane 4B, 4.10) | Appends to `MediaScenarios.kt` |

## Stale prose (pre-existing, NOT this lane's to fix)

`harness/SCENARIOS.md` header still says "22 scenarios" and "exactly 22
registered, exactly 22 documented" — stale since spec 008 (28 registered).
T035 adds only its own scenario entry; the header count is a follow-up for
the combined gate readiness (T149 quickstart check), not a T002 edit.
