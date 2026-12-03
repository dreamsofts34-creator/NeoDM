# Launch-crash diagnosis — Beta.6 rebuilt (md5 022d3cef), owner verdict #2 17:24 PKT

**Symptom:** app crashes the moment the icon is tapped; it never opens.
Worse than the 13:52 verdict (old build opened, crashed on search).

**Owner answers (17:25 PKT) that shape this diagnosis:**
- Fresh install — old build uninstalled first. Install-over-old is NOT what happened.
- App info → Storage → Clear data tried already, did NOT help.

**Consequence:** the stale-persisted-state hypothesis is DEAD. No old `-1`
recent-tab indices, no old crash-loop data, no old SafeMode marker can be
involved. The crash is on the FIRST-LAUNCH cold-start path of the new
build itself. All restore/state candidates are deprioritised below.

## Candidate #1 — CERTAIN: NavHost startDestination "browser" has no composable in the graph

**Files:**
- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt:1112-1115` —
  `NavHost(navController, startDestination = NeoDMDestination.Browser.route, ...)`
- `feature-downloads/.../downloads/navigation/DownloadsNav.kt` —
  `Browser : NeoDMDestination("browser")`
- `app/src/main/java/com/dreamsofts/neodm/MainActivity.kt:1131-1520` — the
  graph's `composable()` entries: Downloads, Categories, Detail, Add,
  Extractor, Queues, Scheduler, Storage, Help, Diagnostics, debug
  "download"/"health"/"selfheal". **No `composable("browser")` anywhere.**
  The comment at MainActivity.kt:1261-1263 says so explicitly: "the
  Browser tab lives inside NeoDmApp now (real WebView via
  FulgurisBrowserHost) — no NavHost entry any more."

**The change that introduced it:** the Browser-home change (owner delegated
15:27 PKT) changed ONLY the start destination
(`Downloads.route` → `Browser.route`, MainActivity.kt:1115) and the
`NeoState.navTab` default (`Downloads` → `Browser`). The old build opened
because `"downloads"` IS registered (composable at MainActivity.kt:1131).
The new build's start destination is a route the graph does not contain.

**Why it crashes — proven against the pinned library, not from memory.**
Navigation 2.9.0 (`gradle/libs.versions.toml:37`, AARs in the local Gradle
cache, verified by `javap -c` on the shipped classes):

1. `NavHost` (`navigation-compose`) calls `navController.setGraph(graph)`
   DIRECTLY during the first composition (NavHostKt bytecode:
   `NavHostController.setGraph` invoked in the composable body, before any
   destination content is composed).
2. `NavController.setGraph` → `NavControllerImpl.onGraphCreated` → back
   queue empty, no deep link → `navigate(graph)`.
3. `navigate(graph)` → `NavGraphNavigator.navigate(entry)`:
   - `startDestinationId = graph.getStartDestinationId()` — this is just
     `createRoute("browser").hashCode()`; `setStartDestination(String)`
     stores the route and the hash WITHOUT checking the destination
     exists, so `createGraph`/`build()` succeed silently.
   - `startDestinationRoute = "browser"` (non-null) → `findNode("browser",
     false)` → **null** (no such destination in the graph).
   - Null branch throws (NavGraphNavigator bytecode):
     `IllegalArgumentException("navigation destination " +
     getStartDestDisplayName() + " is not a direct child of this NavGraph")`
     where the display name is the route, `"browser"`.
4. The throw is synchronous during the first `setContent` composition,
   before the first frame. No WebView is created, no restore runs, no
   SafeMode logic is reached. The app never visibly opens.

**Exact expected exception (logcat will show this line):**
```
java.lang.IllegalArgumentException: navigation destination browser is not a direct child of this NavGraph
    at androidx.navigation.NavGraphNavigator.navigate(...)
    at androidx.navigation.NavController.setGraph(...)
    at androidx.navigation.compose.NavHostKt.NavHost(...)
    at com.dreamsofts.neodm.MainActivity$onCreate$... (setContent)
```

**Determinism:** every launch, fresh install or upgrade, any entry point
that goes through `MainActivity.setContent` (launcher icon, share intent,
home-screen shortcut, widget) — all hit the same NavHost first. Clear data
cannot help: the crash is in the build's own graph, not in any stored state.

**Secondary consequence of the same root cause:** `navigateToBottomTab(
NeoDMDestination.Browser)` (MainActivity.kt:993-994, expired-link taps and
home-screen shortcuts) calls `navigate("browser")` on a graph that has no
such route → throws `IllegalArgumentException: No destination with route
browser`. Same missing destination, different call site. It is unreachable
today only because the launch crash fires first.

**Why CI was green:** no test renders `MainActivity`'s NavHost or asserts
the start destination — zero references to `startDestination` in
`app/src/test` and `feature-downloads/src/test`. `BrowserChromeUiTest`
renders `NeoDmApp` directly (bypassing the NavHost), and the new test
"app launches on the Browser tab" asserts `NeoState.navTab` only. The
graph/start-destination pair is untested.

## Candidate #2 — WebView created at launch (native/renderer crash) — UNREACHABLE, NOT PROVEN

With Browser as home, the first composition would create a WebView
immediately (old build: Downloads home, no WebView at launch). A native
WebView/renderer crash is uncatchable in Kotlin and would fit "crash on
tap". But: it is unreachable until #1 is fixed — the NavHost throw fires
during `setGraph`, before `NeoDmApp`/`BrowserScreen`/`FulgurisBrowserPage`
ever compose. No tree evidence of a throw on the WebView-creation path
(the audit wrapped thaw/`loadUrl`/`saveState` in fail-open guards and
replaced `webView!!` with a null-check → failure dialog). Revisit only
after #1 is fixed, as a launch smoke check — not a candidate for THIS crash.

## Candidate #3 — FulgurisBrowserHost constructor (`AdBlockEngineHolder.get`) — RULED OUT

The host is constructed in `remember {}` inside `setContent`, i.e. during
composition BEFORE the NavHost — so in principle it runs first. Ruled out
as the regression: the constructor is unchanged since the old build
(field assignments + store construction; `MediaProber` in `runCatching`;
`AdBlockEngineHolder.get(appContext)`), and the old build opened fine.
The audit's AdBlock change widened `start()`'s catch to `Throwable` —
`start()` runs later, not in the constructor. No new throw point here.

## Candidate #4 — SafeMode.onProcessStart on a fresh install — RULED OUT

`core-runtime/.../runtime/SafeMode.kt:98-129`: on a fresh install the marker
file does not exist, so `crashedLastStart = false`; every write is inside
`runCatching`. There is no throw path on a first start. (Also: this code
ran unchanged in the old build, which opened.)

## Candidate #5 — NeoState / NeoViewModel init — RULED OUT

`NeoState` (`app/src/main/java/com/neodm/ui/model/NeoState.kt:760`) has no
`init {}` block — field initializers only (hardcoded 3-tab list,
`navTab = Browser`). `engineSettings.themeMode.collectAsState` is a
DataStore Flow collection; nothing throws at composition. The
`handleBack` KDoc change is a comment. CI-fix-27 is test-only, no product
code. Nothing here can crash first composition.

## Audit fixes that run at launch — all AFTER the NavHost crash

For the record, every phone-failure-audit fix executes strictly after a
tab/WebView exists, i.e. after `NeoDmApp` composes, i.e. after the NavHost
navigates to `"downloads"` — which never happens while #1 stands:
thaw try/catch, `loadUrl` runCatching guards, `saveState` fallbacks,
`webView!!` → null-check + failure dialog, `markCleanStartup()` in
`notifyTabViewInitialized`, `recentIndicesFor` /
`resolveRestoreCurrentIndex`, `refreshDetectedMedia()` on the main thread,
`AdBlock.start()` catch widened. None of them can be the launch crash;
none of them runs before it.

## Evidence still worth collecting (confirmation only — diagnosis is proven)

1. **logcat after one tap** — `AndroidRuntime FATAL EXCEPTION` should show
   exactly `IllegalArgumentException: navigation destination browser is
   not a direct child of this NavGraph`. This confirms the message text;
   it cannot change the diagnosis.
2. Nothing else is needed from the device. Do NOT ask the owner to
   reinstall or clear data again — the cause is in the build, not the
   device; each reinstall is wasted effort.

## Fix options (for the parent — this lane is diagnosis only, nothing fixed)

- **Option A (one line, recommended):** revert the NavHost start
  destination to `NeoDMDestination.Downloads.route` (MainActivity.kt:1115)
  and keep `NeoState.navTab = Browser`. The shell (`NeoDmApp`, all three
  tabs) is rendered INSIDE the `composable(Downloads.route)` block and
  switches on `navTab` — so the app still OPENS on the Browser tab, and
  the graph is valid again. This is the minimal revert of the one line
  that broke the graph.
- **Option B:** register a `composable(NeoDMDestination.Browser.route)`
  rendering the same `NeoDmApp` shell. More code, two shell hosts, risk of
  divergent back-stack behaviour — not recommended without a reason.
- **Gap the fix must close:** add a test that renders `MainActivity`'s
  NavHost (or asserts every `NeoDMDestination` bottom-tab route has a
  `composable()` in the graph) — this class of bug (start destination with
  no destination) must be caught by CI, since no test covers it today.

## What changed vs the 14:40 phone-failure audit

The 14:40 audit found the SEARCH crash (thaw / `webView!!` / clean-start
signal). This is a DIFFERENT, NEW crash: the launch crash did not exist in
the old build at all — it was introduced by the Browser-home change
between the two builds (15:27 PKT decision → push ef8c6be2 → CI green →
rebuild 022d3cef). The audit's B-1 findings are untouched by this
diagnosis; they still apply once the app opens.
