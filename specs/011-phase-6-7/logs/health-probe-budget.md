# Health-probe budget — 6.4 (T008)

**Date**: 2026-11-29 (Lane 6) | **Tests**: `NiaHealthTest` (T040), `HealthCheckWorkerTest` (T041, SC-6.4)

## What a probe costs

One probe = one `GET Range: bytes=0-0` request (contract §5.2 — HEAD is forbidden).
The server answers 206 with 1 byte (or 200 with the full body on a range-ignorant
server — the client reads headers only and closes the body immediately; it never
follows a probe into a download).

| Item | Size / cost |
|---|---|
| Request line + headers (GET, Range, User-Agent, Host) | ~250–400 bytes out |
| Response headers (206, Content-Range, ETag/Last-Modified, Content-Length) | ~300–500 bytes in |
| Response body read | 1 byte (Range: bytes=0-0); closed immediately after headers on a 200 |
| Per-link probe total | **< 1 KiB** on the wire in the normal case |
| 100 queued links, one worker run | **< 100 KiB** total |
| WorkManager periodic run (15-min minimum, Doze-deferrable) | One run per 15 min at most; the worker itself is a few ms of CPU + one Room read of the queued/paused rows |

## Battery / data rules (what the proof records)

- Wi-Fi-only by default: the worker constrains itself to unmetered Wi-Fi
  (`NetworkType.UNMETERED`); on mobile-data-only it defers and never spends
  mobile data on probes (SC-6.4 scenario 4).
- Opt-in only: with health check never opted in, **no probe runs at all**
  (SC-6.4 scenario 5) — zero cost.
- Single-use exclusion: a URL carrying `expires=` / `signature=` / `token=` /
  `auth=`-style params is never probed (contract §5.3) — the check must not
  kill the link. Cost: zero for that link.
- Unreachable host → verdict UNKNOWN, never a false DEAD; the probe still
  costs one failed connection attempt (timeouts bounded by the probe client,
  default OkHttp timeouts, no retries).

## How it is measured (for the proof)

- Probe count × 1-byte ranged GET + headers, counted from the harness
  request log (`GET /__harness/log`) in the `NiaHealthTest` killed-link leg:
  the test asserts the exact number of probe requests and that every one
  carries `Range: bytes=0-0` and none is a HEAD.
- WorkManager run cost: `HealthCheckWorkerTest` asserts the periodic
  constraints (15-min minimum, Doze-deferrable, Wi-Fi-only) and records
  the verdict mapping + the per-run probe count from the worker's own
  accounting (in-memory counter, surfaced in the worker result).
