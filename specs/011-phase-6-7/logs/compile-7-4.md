# Compile gate 7.4 — Chunk 8 (7.4 relay) — PARTIAL: relay green, Android gate BLOCKED on host memory

Date: 2026-11-29 ~03:55 UTC (08:55 PKT). Lane 7C. Tasks T076–T082.
Spec 011 at gate start: 74/100 (Lane 6 Chunk 4 done 03:09 UTC, T034–T045 ticked).

## Relay side — GREEN

### `npm test` (Miniflare, real Worker + DO) — 5/5 PASS, ~2 s
```
> neodm-relay@0.1.0 pretest — esbuild bundle dist/worker.mjs (16.6 kb)
✔ health + echo (284 ms)
✔ pairing round-trips through Worker -> DO -> phone (157 ms)
✔ MCP initialize + tools/list + tools/call round-trip (218 ms)
✔ origin validation + missing auth fail closed (126 ms)
✔ tool-call rate limit (60/min per device) (477 ms)
ℹ pass 5, fail 0
```
Run: `cd relay && npm test` (exit 0). Three real bugs found and fixed on the way:
1. **Miniflare parses the entry as plain JS** — inline `type` imports and
   `interface` in `.ts` sources fail with `ERR_MODULE_PARSE`. Fixed by
   running Miniflare against the esbuild bundle (`dist/worker.mjs`,
   `pretest` builds it; `esbuild` 0.28.2 pinned as a devDependency —
   it was already present via wrangler).
2. **tsc emits extensionless imports** (`./device-do`) — Node ESM /
   Miniflare cannot resolve them. Fixed with explicit `.js` extensions
   in `src/*.ts` (standard `nodenext` pattern; wrangler/esbuild resolve
   `.js` → `.ts` fine). Typecheck still green.
3. **Bundled workerd caps the compatibility date at 2026-08-06**
   (Miniflare 4.20260730.0 ships workerd 2026-07-30). The test pins
   `compatibilityDate: "2026-08-06"`; `wrangler.toml` keeps the real
   `2026-11-29` (wrangler downloads a newer workerd).
4. **Test-hang mechanism (found while debugging):** a `start()` failure
   left Miniflare undisposed, so `node --test` never exited (the first
   run looked "hung" for 9 min at 0.2% CPU — it had failed fast on the
   parse error). Fixed by moving `start()` inside the `try` so the
   `finally { stop() }` always disposes. The tests now fail fast.

### `wrangler dev` smoke check — 9/9 PASS (exit 0)
`wrangler dev --port 8787` (wrangler 4.169.0, local DO, `GET /` →
`{"status":"ok","service":"neodm-relay"}`). Script:
`relay/scripts/smoke.mjs` (fake phone WS speaking `RelayTransport`
frames). Checks: phone WS connected, health, echo round-trip, pairing
(200 + token), MCP initialize (serverInfo `NeoDM`), tools/list = 11
tools, tools/list without token → 401, tools/call forwarded to the
phone, wrong token → `isError: true` result.
Two smoke-script bugs (not relay bugs) found on the way:
- MCP calls need the `X-NeoDM-Device` header (documented in `mcp.ts`
  header; the client pairs first, then sends device+token on every MCP
  call including `initialize`).
- A wrong-token tool call correctly returns a JSON-RPC **result** with
  `isError: true` (status 200) — MCP semantics, not a JSON-RPC error.
  The smoke script now asserts `result.isError === true`.

### T081 `relay/README.md` — DONE
Deploy steps, cost/limits (Workers Free plan), relay-down wording,
schema-drift warning (`src/tools.ts` vs phone registry), FR-738
ownership/hostname OPEN.

## Android compile gate (quickstart §1) — BLOCKED, not attempted

The gate was NOT launched: host memory `available` has been 576–872 MB
for ~20 min (measured 03:48–03:54 UTC), far below the GO-record
threshold of ≥ 3.5 GB. The full-app build needs a 2048 m Gradle daemon
+ 640 m Kotlin daemon + D8 (~3.5 GB peak). Launching into < 1 GB free
risks a host OOM kill of other agents' work, not just a failed gate.
- No Gradle/Java/node/workerd process is visible in this cell
  (`ps aux`, `pgrep -af java` empty) — the pressure is host-wide,
  outside this lane's control. Lane 6 finished 03:09 UTC (40+ min
  before the check), so it is not Lane 6's daemon (2-min idle timeout).
- No `run-build-lane*` process is running; the cell is otherwise quiet.
- `wrangler dev` was stopped after the smoke check (log saved below).

**Next step for the gate:** re-check `free -m`; launch
`sandbox/run-build-lane7c.sh` only when available ≥ 3.5 GB. If the
host stays tight, the parent must decide (free host memory / fresh
cell) — do NOT weaken the gate or lower the heap caps.

## Files (this chunk, relay side)
- `relay/src/index.ts`, `relay/src/mcp.ts` — `.js` import extensions.
- `relay/package.json` — esbuild 0.28.2 devDep; `build` = esbuild
  bundle to `dist/worker.mjs`; `pretest` runs the build.
- `relay/test/relay.test.mjs` — Miniflare entry `dist/worker.mjs`,
  compat date 2026-08-06, `start()` inside `try` (always disposes).
- `relay/scripts/smoke.mjs` — NEW, live-dev smoke check (9 checks).
- `relay/README.md` — NEW (T081).
- `relay/dist/` — build output (esbuild bundle; regenerable, not
  committed state).

## Tasks
- T076–T081: code + relay tests + README done; **NOT ticked yet** —
  the tick rule is "only after compile green", and the Android gate
  has not run. T082 stays open until the gate runs.

## Stage-1 Android gate — GREEN (split-gate decision, 2026-11-29 ~12:40 UTC)

Owner-delegated split-gate: host memory `available` has sat at
0.5–2 GB for 8+ hours against the ≥3.5 GB full-gate threshold, and
a cell/VM restart did not free it (pressure is host-wide). Waiting
is an indefinite stall and a fresh cell does not help. So the gate
is SPLIT: the modules 7C actually touched are proven NOW
(module-scoped compile at reduced heap), and the full-app
`assembleDebug` + combined Phase 6–7 gate remain the mandatory
final pass when memory allows, before anything ships. Compile
success at lower heap is still a true compile proof (heap affects
whether the build completes, not correctness); D8 dexing is skipped
in Stage-1 only because it was the OOM point, and `:app` Kotlin is
untouched by 7C (verified: no `:app` .kt file modified since 7C
started; 7B's green APK already proved `:app`).

Heap (Stage-1 only): Gradle daemon **1024m**, Kotlin daemon
**512m** (`sandbox/run-build-lane7c-stage1.sh` — a copy of
`run-build-lane7c.sh` with only the two jvmargs lines changed;
the 2048m/640m full-gate caps in the original script are untouched).
Script: `./sandbox/run-build-lane7c-stage1.sh :mcp:compileDebugKotlin
:mcp:compileDebugUnitTestKotlin :feature-browser:compileDebugKotlin
:feature-browser:compileDebugUnitTestKotlin :harness:compileKotlin
--continue`.

- Attempt 1 (`logs/stage1-modules-attempt1.log`, FAILED 3m 24s,
  95 tasks: 26 executed, 69 from cache): `:feature-browser`
  main+test + `:harness` GREEN (executed, no errors);
  `:mcp:compileDebugKotlin` FAILED — one error, one root cause:
  `RelayTransport.kt:62` `const val RELAY_BASE_URL: String? = null`
  — Kotlin `const val` cannot be nullable
  (TYPE_CANT_BE_USED_FOR_CONST_VAL). The previous 7C session never
  ran an Android compile (memory-blocked), so this was never caught.
- Fix (test of the batch rule — one fix, whole batch): `const val`
  → `val` in `RelayTransport.kt:62` (+ comment). Only use is
  `McpModule.kt:297` passing it as a `String?` parameter — a plain
  companion `val` behaves identically there.
- Attempt 2 (`logs/stage1-modules-attempt2.log`, FAILED 2m 19s,
  96 tasks: 8 executed, 88 up-to-date): `:mcp:compileDebugKotlin`
  GREEN after the fix; `:mcp:compileDebugUnitTestKotlin` FAILED —
  one error, one root cause: `OAuthBridgeTest.kt` backtick test
  names contain an em dash (—), and the compiler's generated class
  file name (`OAuthBridgeTest$pairing is still key-gated — wrong key
  rejected, no row$1.class`) is unmappable in the container's
  filesystem encoding (`InvalidPathException`). Two names in the
  file (`:116` + `:150`); both fixed in the same batch (em dash →
  ASCII hyphen). Non-ASCII in comments is unaffected (comments do
  not become file names); verified no non-ASCII test names remain in
  `:mcp`.
- Attempt 3 (`logs/stage1-modules-attempt3.log`): **BUILD
  SUCCESSFUL in 1m 26s, 96 tasks: 3 executed, 93 up-to-date** —
  `:mcp:compileDebugKotlin` UP-TO-DATE (green since attempt 2),
  `:mcp:compileDebugUnitTestKotlin` executed green.

Modules proven by Stage-1 (this chunk): `:mcp` main + test,
`:feature-browser` main + test, `:harness`. T077 note: the task
text says "bump the registry count" — stale; `RelayScenarios`
(dropped/reset/slow) is registered via the `extraScenarios` pattern
(`Main.kt:142-155`) and `EXPECTED_COUNT` stays 28, per the plan.

**Tasks T076–T082 TICKED on this Stage-1 green.** Still unproven
(final pass): full-app `assembleDebug` (D8 dexing) + all test
execution (incl. `McpRelayTest` live legs) in the combined
Phase 6–7 gate.
