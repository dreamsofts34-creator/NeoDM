# NeoDM Architecture

Android-only native Kotlin download manager. One module = one
responsibility; modules talk only through defined interfaces. The
design is inspired by Mister Download Manager's architecture
(blueprint only — every line of code is our own Kotlin, no GPL).

No YouTube downloader, no NewPipe, no yt-dlp — by owner decision.

## Modules

| Module | Responsibility | Depends on |
| --- | --- | --- |
| `:app` | Glue only: Hilt wiring, navigation, foreground service, notifications | all modules |
| `:core-runtime` | Device profile (LOW/MID/HIGH tiers), health bus, supervisor, startup doctor, safe mode | — |
| `:core-data` | Room database + DataStore; the single source of truth for app state | `:core-runtime` |
| `:core-network` | Shared OkHttp client, probe, speed-limiter interceptors | `:core-runtime` |
| `:core-engine` | Download lifecycle: probe → plan → workers → verify → publish; crash recovery | `:core-data`, `:core-network`, `:core-runtime` |
| `:feature-downloads` | Download list, detail, add flows, queue/scheduler UI, settings | `:core-engine`, `:core-data`, `:core-runtime` |
| `:feature-browser` | Chrome-class in-app browser in its own `:browser` process; download capture | `:core-engine`, `:core-network`, `:core-runtime` |
| `:feature-extractor` | HLS/DASH parsing and site extractors (own code only) | `:core-engine`, `:core-network`, `:core-runtime` |
| `:feature-torrent` | Placeholder — the real engine is behind a decision gate (after Alpha) | — |
| `:automation` | Command layer (`DownloadCommands`): the single write path for UI, remote, and MCP | `:core-engine`, `:core-data`, `:core-runtime` |
| `:mcp` | MCP server: LAN HTTPS + relay, pairing, permissions, audit log | `:automation`, `:core-data`, `:core-engine`, `:core-runtime`, `:feature-browser` |

`build-logic` holds the convention plugins (`neodm.android.library`,
`neodm.android.application`, `neodm.compose`). `:harness` (fault-
injection test server) and `:macrobenchmark` (benchmarks) are
supporting modules, not product code.

Layering rules, enforced by ArchUnit tests: `:app` may depend on
everything but holds no business logic; `feature-*` depends on
`core-*` only, never on another `feature-*`; `core-*` never depends
on `feature-*` or `:app`; UI lives only in `:app` and `feature-*`.

## Engine

- **Probe** — a `Range: bytes=0-0` request learns size, range
  support, validators (strong ETag / Last-Modified), and file name.
  No range support is a mode (single-stream), not an error.
- **Planner** — pure Kotlin, no Android, no network. Splits a file
  into segments; when a connection frees up, the largest remaining
  segment is halved and a new worker starts there.
- **Workers** — one HTTP/1.1 connection each, writing at its own
  offset into a sparse `.part` file in app-private storage. Default
  8 connections per file (max 32; 128 behind an advanced toggle).
- **State** — Room is the only source of truth. Durability order:
  bytes to `.part` → `FileChannel.force()` → Room transaction
  commits the offset. A checkpoint never claims bytes that are not
  on disk yet.
- **Verify + publish, one pass** — reading the `.part` file builds
  the SHA-256 while writing into a MediaStore entry (`IS_PENDING=1`);
  on a hash match the entry is published, otherwise it is deleted
  and the download fails.
- **Retry** — timeouts, 5xx, and 429 retry with exponential backoff
  and jitter; 404 is fatal. An expired link goes through
  `LinkRefresher` (user-assisted refresh in the browser), never a
  silent background fetch.
- **Speed limiter** — shared token buckets: one per download, one
  global. Throttling wraps the response source; the interceptor
  never throttles the body itself.

## Execution model

The platform decides how a download runs, not the app:

- **User-visible** — a user-initiated job (API 34+) or a dataSync
  foreground service while the app is in the foreground.
- **Background** — WorkManager chunks, or a "tap to resume"
  notification (the tap is the exemption that allows the foreground
  service to start).
- **Boot** — WorkManager re-schedules, state is read from the
  database, and the user is asked to resume. Nothing promises a
  download restarts itself after a reboot.

## Self-healing

Every module reports health (`OK` / `DEGRADED` / `FAILED`) to a
supervisor that restarts a failing module alone, with backoff and a
circuit breaker — never an infinite restart loop. A startup Doctor
reconciles the database, `.part` files, and MediaStore on launch.
Three crashes in a row put the app in Safe Mode (core modules only)
with a banner and a diagnostics export. All healing is bounded,
idempotent, and written to a HealLog.

## Principles

- **Low-end first** — device tiers (LOW/MID/HIGH) scale
  connections, parallel files, buffers, and live browser tabs.
  The reference device is 2 GB RAM, A53-class, 720p.
- **Crash-safe** — a killed process loses no downloaded bytes;
  after a power loss at most one checkpoint interval of work is
  re-downloaded. The bound is measured, never claimed.
- **Truthful UI** — the app shows only what the engine reports.
- **No mock data** — the real app uses real data only.
- **Privacy** — downloads, cookies, and tokens stay on the device
  (Keystore-backed secrets); nothing is uploaded by default.
