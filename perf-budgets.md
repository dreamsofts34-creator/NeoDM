# NeoDM performance budgets (Phase 2.13, FR-1307, contracts §9.7)

Source: architecture §14.2 (Rev 3, final 2026-11-25) — the numbers below
are **shuruaati targets**, to be calibrated on the reference device.
Every row is marked **TARGET** (uncalibrated) or **MEASURED** — a target
is never presented as a measurement (research Decision 2.13-3).

Reference device for calibration: ≈2 GB RAM, A53-class quad-core, 720p.
Until a phone measures them, the reference-device rows stay **OPEN**.

## Budgets

| Budget | Target | Status | Notes |
|---|---|---|---|
| Cold start → first frame | ≤ ~1.5 s | TARGET | `StartupBenchmark.coldStartup`, `timeToInitialDisplayMs` |
| Jank on 500-item list + 4 active downloads | < ~5% frames | TARGET | `DownloadBenchmark` frame timing (`FrameTimingMetric`) |
| Download CPU (copy + hash) | zero-alloc hot path | TARGET | Proven by `HotPathTest` (pool reuse, no per-chunk allocation) in the combined gate |
| AAB-delivered install size | TBD at calibration | TARGET | No number in architecture §14.2 — set when the reference device measures it |
| Idle main-process memory | TBD at calibration | TARGET | No number in architecture §14.2 — set when the reference device measures it |

## Machine-readable budget table (enforced by `.github/workflows/perf.yml`)

The CI job parses this table — it is the single source of the budgets.
`TBD` rows are skipped by enforcement (reported as open, never as a pass).

| id | target |
|---|---|
| `cold_start_ms` | `<= 1500` |
| `jank_pct` | `< 5` |
| `install_size_mb` | `TBD` |
| `idle_memory_mb` | `TBD` |

## Reference-device measurements (OPEN until a phone measures them)

| Measurement | Device | Value | Date |
|---|---|---|---|
| Cold start (`timeToInitialDisplayMs`, median) | ≈2 GB RAM, A53-class, 720p | OPEN | — |
| Jank % (500-item list + 4 active downloads) | ≈2 GB RAM, A53-class, 720p | OPEN | — |
| AAB install size | ≈2 GB RAM, A53-class, 720p | OPEN | — |
| Idle main-process memory | ≈2 GB RAM, A53-class, 720p | OPEN | — |
| 1 GB download wall time | ≈2 GB RAM, A53-class, 720p | OPEN | — |
| 4 parallel files wall time | ≈2 GB RAM, A53-class, 720p | OPEN | — |

## How measurements are taken

- `:macrobenchmark` module (`StartupBenchmark`, `DownloadBenchmark`,
  `BaselineProfileGenerator`) on the reference device, with the
  fault-injection harness serving the 1 GiB file
  (`--file-size 1GiB`, URL passed as the `downloadUrl` instrumentation
  argument). Baseline Profile applied (`CompilationMode.Partial`).
- The perf CI job (`.github/workflows/perf.yml`, file only) fails the
  build when a budget is exceeded, naming the budget and the measured value.
- The Baseline Profile is collected by `BaselineProfileGenerator`
  (`BaselineProfileRule`) under `:macrobenchmark:connectedCheck`; the
  generated file is copied into `app/src/main/` by the gate run.
  (Benchmark 1.5.0's `androidx.benchmark` Gradle plugin is library-only
  and is not applied to the macrobenchmark module.)
