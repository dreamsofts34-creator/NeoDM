# NeoDM Constitution

## Core Principles

### I. Android-only, native Kotlin
The app targets **Android only** — no iOS, no desktop, no web. Native Kotlin:
Jetpack Compose UI, Coroutines/Flow, Room, DataStore, OkHttp, Hilt.
`minSdk 29`, `targetSdk 36`. Android-first library choices; official Compose
Navigation; Material 3 adapted to NeoDM's own theme tokens. Compose Cupertino
is out of scope.

### II. Clean-room — 100% our own code
No GPL component, ever. Mister Download Manager is a **blueprint only**
(architecture, features, engine logic) — its code, text, tool descriptions and
icons are never copied. **No YouTube downloader in the app** (owner decision,
2026-11-22): no NewPipe Extractor, no yt-dlp in any form. Every new dependency
passes a license check (permissive licenses only — Apache-2.0 and similar).
Filter lists and other data carry their own license check before use.

### III. Research first, never guess
Every external fact is sourced before it is used — library APIs, versions,
platform behavior, Play policy. Unverified claims are marked unverified and
decided on their own merit, never on "someone else did it". A spike settles
what documentation cannot.

### IV. The preview design is the law
The UI preview (`ui-preview/NeoDM_UI_Preview/index.html`) defines the look:
warm cream surfaces, ink text, vivid orange `#F2501B`, Geist + Geist Mono,
large radii, dark hero panel, 8-segment progress bars, mono numbers.
The app ships **the same design, polished** — same tokens, same components,
same spirit. Design tokens live in `design-tokens.md` and are the single
source of truth for color, type, shape and motion. No invented reskin.

### V. Modular architecture
One module = one responsibility. Modules talk only through defined interfaces;
dependency arrows always point down (features → core, never the reverse).
Engine never knows UI. Every module is independently testable. Module map and
boundaries live in `docs/architecture.md` — a boundary break is a failed
build, caught by architecture tests.

### VI. Engine truth
Probe before downloading (GET + Range 0-0, never trust HEAD alone). Room is
the **single source of truth** for state; bytes are fsynced before the DB
commit that claims them. HTTP downloads use HTTP/1.1 (one connection per
worker). Statuses show only what the engine actually reports — never a
guessed stage. Crash-safe resume: process-kill costs zero re-downloaded
bytes; power-loss costs at most one checkpoint interval.

### VII. Low-end first
DeviceProfile tiers (LOW/MID/HIGH) from day one — connections, parallel
files, buffers, UI tick and live tabs all scale with the device. Perf
budgets are enforced in CI and measured on a ~2 GB reference device.
Optimization is designed in, never bolted on at the end.

### VIII. Self-heal from day one
Every module registers a `ModuleDescriptor` and reports health; a Supervisor
restarts with backoff and a circuit breaker; a startup Doctor reconciles
DB ↔ `.part` ↔ MediaStore; crash-loop guard drops into Safe Mode. Healing is
bounded, idempotent, data-safe and visible in the HealLog. What healing
cannot fix (OS kill, force-stop, bad credentials) is stated plainly — never
hidden.

### IX. Privacy and Play compliance
Secrets (cookies, credentials, proxy passwords) live behind Keystore + Tink,
never plain. No ads in the download path. Automation (MCP server, remote
control) is default OFF and can never enable itself. No `MANAGE_EXTERNAL_STORAGE`,
no silent background clipboard monitoring, no AccessibilityService tricks.
Play listing wording respects copyright policy; site extractors pass a
site-gate (ToS/copyright review, no DRM).

### X. Verify before delivery
No micro-phase is "done" without its evidence: unit/contract tests, harness
runs, or on-device checks as the plan states. Delta testing only — test what
changed or is new, never re-run unchanged suites. A feature is delivered
when its proof exists, not when its code compiles.

## Governance

- Amendments to this constitution come from the owner. When a standing rule
  changes, update this file first, then the affected docs and code.
- The plan (`docs/plan.md`) is final (Rev 3, 2026-11-25). Phase order and
  locked decisions do not reopen without the owner's word.
- Spec Kit workflow governs development: every feature starts at
  `/speckit-specify` and runs through the team pipeline
  (`project-neo-speckit-pipeline`). Handoffs happen through `specs/`
  artifacts only.
- The owner's phone is the final check. A build is not "done" until its
  phone-visible result is confirmed.
