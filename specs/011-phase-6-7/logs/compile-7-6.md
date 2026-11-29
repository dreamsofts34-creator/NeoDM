# Compile gate 7.6 — Chunk 8 (7.6 browser tools) — Stage-1 GREEN

Date: 2026-11-29 ~12:40 UTC (17:40 PKT). Lane 7C continuation. Tasks T083–T086.
Spec 011 at gate start: 74/100 (T076–T082 ticked on the Stage-1 run below; T083–T086 unticked).

## What was built (previous 7C session; proven here)

- `mcp/.../BrowserTools.kt` (T084): exactly the 4 browser tools —
  `browser_open`, `browser_navigate`, `browser_extract_links`,
  `browser_extract_media` — driving `BrowserEngine`. Page-text read /
  form / click are refused by construction (no such tools exist).
  `browser_extract_links` harvests `<a href>` via the engine's
  JS-evaluate link-harvest method — the GO decision from the plan
  (D-4): the sniffer cannot see DOM links. `browser_extract_media`
  rides on the 4.3 sniffer (`sniffedMedia`). Results map to
  `add_download` (`SourceType.MCP` via `CommandSchema`); extraction
  never enqueues by itself. Lazy start, single implicit tab.
- `BrowserEngine.extractLinks(tabId)` (GO decision implemented):
  interface `feature-browser/.../BrowserEngine.kt:45`,
  `SystemWebViewEngine.kt:164`.
- T085 "browser not ready" (FR-755): `BrowserTools(engine = null)`
  in the app graph (`McpModule.kt`) — no app-process `BrowserEngine`
  instance exists to inject (`SystemWebViewEngine` lives in the
  browser process); every browser tool refuses with "browser not
  ready" at runtime until a remote-engine proxy lands (named
  follow-up, T100 handoffs). The tool logic is proven by
  `McpBrowserTest` against a fake engine.
- `mcp/src/test/.../McpBrowserTest.kt` (T083, 215 lines): fake
  `BrowserEngine` — open → navigate → extract links/media →
  `add_download` with `SourceType.MCP`; Browser permission OFF →
  refused; page-text read / form / click → refused; no engine →
  "browser not ready"; empty page → empty list, not an error.

## Stage-1 gate — GREEN (split-gate decision; see `compile-7-4.md`)

Same split-gate run as T082 (one invocation, all five module tasks,
`--continue`, heap daemon 1024m / Kotlin daemon 512m via
`sandbox/run-build-lane7c-stage1.sh`):

- Attempt 1 (`logs/stage1-modules-attempt1.log`, FAILED 3m 24s):
  `:feature-browser:compileDebugKotlin` + `:feature-browser:
  compileDebugUnitTestKotlin` GREEN (executed, no errors) — the
  only failure was `:mcp:compileDebugKotlin` (`RelayTransport.kt:62`
  nullable `const val`; fixed `const` → `val`).
- Attempt 2 (`logs/stage1-modules-attempt2.log`, FAILED 2m 19s):
  `:mcp:compileDebugKotlin` GREEN; `:mcp:compileDebugUnitTestKotlin`
  FAILED on em-dash backtick test names in `OAuthBridgeTest.kt`
  (both names fixed to ASCII hyphens in the same batch).
- Attempt 3 (`logs/stage1-modules-attempt3.log`): **BUILD
  SUCCESSFUL in 1m 26s** — `:mcp:compileDebugUnitTestKotlin`
  executed green (covers `McpBrowserTest.kt`).

Modules proven by Stage-1 (this chunk): `:feature-browser` main +
test (attempt 1), `:mcp` test (attempt 3).

**Tasks T083–T086 TICKED on this Stage-1 green.** Still unproven
(final pass): full-app `assembleDebug` (D8 dexing) + all test
execution (incl. `McpBrowserTest` live legs) in the combined
Phase 6–7 gate.
