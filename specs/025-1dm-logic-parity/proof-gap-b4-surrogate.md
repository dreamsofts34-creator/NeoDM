# Proof — B4 surrogate/redirect factory wiring (NeoDM Spec 025, re-audit R-1)

Lane: B4 surrogate factory (re-audit P2). Date: 2026-12-03. No push, no
CI, no SSH/VPS (per brief). Clean-room: 1DM's logic reimplemented in
NeoDM's own code; no 1DM code/strings/assets copied — the surrogate
content is NeoDM's own catalog content (see §Why mirrored, below).

## Root cause

The FINAL re-audit (`proof-reaudit-browser-core.md` §R-1) decoded the
§2 step-3 static `i.m70` check: it is the ad-blocker's
SURROGATE/redirect-resource factory — well-known tracker/ad script
filenames map to neutered placeholder responses. The pipeline seam
existed (`staticUrlResponse`, `RequestPipeline.kt:84`, consulted at
steps 3/5) but had ZERO production producers: in production the param
was always its `{ null }` default. A seam with no producer changes no
behaviour, so the row stayed open. User-visible effect (re-audit):
a first-party/self-hosted copy of a known ad/tracker script loads and
runs instead of being answered with a stub; a list-blocked script gets
an empty `text/plain` response instead of a JS stub, so a page that
depends on the script's globals throws where 1DM's stub would have
defined them. Mitigated by the seeded domain blocks
(`||doubleclick.net^`, `||google-analytics.com^`,
`||googletagmanager.com^` in `neodm-filters.txt`) — hence P2.

## Fix

One map + one wiring lambda + tests. No parallel path, no
`RequestPipeline.kt` change (the seam needed nothing), no host /
interface / adapter change.

- **New map** — `fulguris-core/.../adblock/SurrogateResponses.kt`
  (`object SurrogateResponses`): the 30 decoded filenames →
  the catalog surrogate each one mirrors, with the response built in
  the same shape as the engine's `$redirect=` answers (200 + the
  surrogate MIME + `Access-Control-Allow-Origin: *`, so a fetch/XHR
  load can read the stub cross-origin). Matching is the URL's last
  path segment, exact, case-insensitive, query/fragment stripped —
  never a substring (`my-google-analytics_analytics.js` is NOT
  stubbed). Anything else returns null and passes through untouched.
- **One wiring lambda** — `WebPageClient.kt` init (pipeline
  construction, after step 1's `swProbe`, in step order):
  `staticUrlResponse = { url -> SurrogateResponses.responseFor(url) }`.
  The pipeline consults it at step 3 and again at step 5 (after
  localhost remapping), exactly where 1DM calls `i.m70` twice.
- **Unconditional by design**: step 3 runs BEFORE the step-8
  ad-block gate, as in 1DM — a known tracker filename is stubbed
  even on a page whose ad-blocking is off, because the check is
  about the FILENAME, not about a list rule for the page.

### Filename → surrogate mapping (30 decoded names)

| Filenames | Surrogate (catalog name) |
|---|---|
| `google-analytics_analytics.js`, `google-analytics_cx_api.js`, `google-analytics_inpage_linkid.js` | `google-analytics` stub (defines `window.ga`, `_gaq`, `GoogleAnalyticsObject`) |
| `googletagmanager_gtm.js` | `googletagmanager-gtm` stub (`dataLayer`, `gtag`) |
| `noeval.js`, `noeval-silent.js` | `noeval` stub (`window.eval`) |
| `nobab.js` | `nobab` stub (`window.bab`) |
| `nofab.js` | `nofab` stub (`FuckAdBlock`/`BlockAdBlock`) |
| `popads.js`, `popads-dummy.js` | `popads` stub (`window.PopAds`) |
| `chartbeat.js` | `chartbeat` stub (`_sf_async_config`) |
| `outbrain-widget.js` | `outbrain` stub (`window.OUTBRAIN`) |
| `addthis_widget.js` | `addthis` stub (`window.addthis`) |
| `scorecardresearch_beacon.js` | `scorecardresearch` stub (`window.COMSCORE`) |
| `amazon_apstag.js`, `amazon_ads.js` | `amazon-apstag` stub (`window.apstag`) |
| `doubleclick_instream_ad_status.js` | `doubleclick` stub (`window.googletag`) |
| `hd-main.js`, `monkeybroker.js`, `ampproject_v0.js`, `ligatus_angular-tag.js`, `html-load.js`, `google-ima.js` | `noopjs` (empty `application/javascript`) |
| `1x1.gif` | `noop-1x1.gif` (`image/gif`, 43 bytes) |
| `2x2.png` | `2x2.png` (`image/png`) |
| `32x32.png` | `32x32.png` (`image/png`) |
| `noop-0.1s.mp3`, `noop-0.5s.mp3` | empty `audio/mp3` |
| `noop-1s.mp4` | empty `video/mp4` |
| `click2load.html` | `click2load` (`text/html` placeholder page) |

Judgment calls (the dex evidence lists filenames, NOT which
placeholder each maps to — the pairing is a best-effort
reconstruction, recorded in the factory KDoc):
- `amazon_ads.js` → the `amazon-apstag` stub (the catalog's only
  Amazon stub — it defines the `apstag` global the page expects).
- The six `noopjs` rows have no matching catalog stub, so the quiet
  neuter is an empty script, not an error. `html-load.js` → empty JS
  (it is requested as a script; a `text/html` answer would only
  produce a MIME-type console error).
- `noeval-silent.js` → `noeval`, `popads-dummy.js` → `popads`,
  the two extra `google-analytics_*` names → `google-analytics`
  (same family, same globals).
- The dex list ends with "…" — more filenames may exist in 1DM than
  the 30 mapped here; only the evidenced ones are mapped.

### Why the content is mirrored instead of read from the catalog

`:fulguris-core` cannot depend on `:feature-browser` — the edge runs
the other way (`:feature-browser` → `:fulguris-core`), so an edge
back would be a module cycle; and the host (the only module that
sees both sides) is out of scope for this lane, which also rules out
the interface/adapter route (a new `NetworkAdBlock` method +
`FilterEngineAdBlock` param would be dead code without host wiring
— the same "seam with no producer" state this fix exists to end).
Every factory entry therefore names the catalog resource it mirrors
(`catalogName`) and carries the SAME bytes / MIME — no new surrogate
content is invented here. Verified by script (not by eye): all 12
stub JS constants are verbatim copies of the catalog's scriptlets,
the GIF/PNG byte arrays and `CLICK2LOAD_HTML` are byte-identical,
and all 20 distinct catalog names referenced exist in
`ScriptletCatalog.kt`. If the catalog ever changes a stub, this
map's copy must change with it (grep for the catalog name); a future
lane that can reach the catalog from the core should delegate instead
of mirroring. The codebase already duplicates the same way for
`noopframe` / `corsEmptyResponse` (`RequestPipeline` vs
`AdBlockDecisionMapping`), so this follows the established pattern.

## Files changed (production)

| File | Change |
|---|---|
| `fulguris-core/.../adblock/SurrogateResponses.kt` (new) | The factory: 30-filename map + `responseFor(url)` + `filenameOf` + `catalogNameFor` |
| `fulguris-core/.../view/WebPageClient.kt` | One wiring lambda only (+ import): `staticUrlResponse = { url -> SurrogateResponses.responseFor(url) }` in the pipeline construction. The crash-hardening lane's fail-open guard code in the same file was NOT touched. |

Not changed, deliberately: `RequestPipeline.kt` (seam needed nothing),
`NetworkAdBlock.kt` / `FilterEngineAdBlock.kt` / `FulgurisBrowserHost.kt`
(host wiring is out of scope — see §Why mirrored), `EngineImpl.kt`,
`MainActivity.kt`, `TabsManager.kt`.

## Files changed (tests)

- `SurrogateResponsesTest` (new, 11 tests): all 30 filenames resolve
  (200 + CORS header); analytics stubs define their globals;
  defuser stubs define theirs; stub-less scripts answer empty JS;
  image surrogates carry the catalog bytes (GIF magic, PNG magic);
  media surrogates are empty with the right MIME; click2load answers
  with the placeholder page; query/fragment/case do not hide a known
  filename; normal URLs pass through (incl. substring and
  `.bak` non-matches); `filenameOf` / `catalogNameFor` units.
- `RequestPipelineTest` (+2 step-3 tests): a known tracker filename
  is answered at step 3 before the engine is consulted (engine sees
  zero calls, resource list stays empty); a normal URL passes through
  the factory untouched (engine consulted, resource recorded).

No test was weakened, deleted or skipped.

## Test runs (scoped, delta-only; shared 2048m daemon)

Shared daemon flags: `-Dorg.gradle.jvmargs="-Xmx2048m"
-Djava.io.tmpdir=/home/hatch/workspace/tmp`,
`JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"`. Counts parsed
from JUnit XML with ElementTree; XML freshness verified by mtime.
Logs: `~/workspace/tmp/lane-b4.log`, `lane-b4-run2.log`,
`lane-b4-run3.log`, `lane-b4-run4.log`, `lane-b4-run5.log`.

| Run | Result | Counts (tests / failures / skipped) |
|---|---|---|
| run4 attempt 2 — `:fulguris-core:testDebugUnitTest` (2 classes) | BUILD FAILED (1 test failure) | 73 / 1 / 0 — the failure was MY test bug, not production code: the analytics-stub test read `response.data` twice and the one-shot stream was exhausted on the second read (`SurrogateResponsesTest.kt:47`). Fixed in the same batch: each body is now read once into a local and asserted on (no test weakened — same assertions, one read). |
| run5 attempt 3 — `:fulguris-core:testDebugUnitTest` (2 classes), green | BUILD SUCCESSFUL in 1m 54s | **73 / 0 / 0** — SurrogateResponsesTest 11, RequestPipelineTest 62 (XMLs 4s old at count time; both new step-3 tests present and green) |

Note on the RequestPipelineTest total: it was 51 at the
F-BROWSER-SETTINGS proof; other lanes have added tests since (the
step-9 row now cites 60/0 from the browser-leftovers lane) — 60 + my
2 = 62. My 2 new tests are named in the XML and green.

## Interference log (why this took 6 run-files, not 1)

- run1 (5 attempts): attempt 1 journal-1 lock timeout; attempts 2–5
  failed `:fulguris-core:compileDebugKotlin` with 2 return-type
  errors in the PARALLEL crash-hardening lane's in-flight guard code
  (`WebPageClient.kt:499` `onLoadResource` returning `Any` vs `Unit`;
  `WebPageChromeClient.kt:438` `getVideoLoadingProgressView` returning
  `View?` vs `View`) — regions I must not touch. The lane was
  mid-edit (call sites landed, fixes not yet); its files changed
  again at 02:34:43 UTC.
- run2/run3: waited for the lane's files to settle, then hit
  journal-1 lock timeouts (owner PID 3245, then 18684) — other lanes
  building at the same time.
- run4 (6 attempts): attempts 1, 3, 4, 5, 6 journal-1 lock timeouts;
  attempt 2 ran the tests (73/1 — my test bug above).
- run5: attempts 1–2 journal-1 lock timeouts; attempt 3 GREEN.
- The compiler evidence throughout: kotlinc never reported an error
  in any of my files — the only errors were the lane's 2 guard-code
  return types, since fixed by that lane (MEMORY.md 07:50–07:53 PKT:
  crash-hardening DONE).

## Open items / follow-ups (not mine to decide)

- `RequestPipeline.kt`'s `staticUrlResponse` KDoc still says "(null
  until decoded, §28.2)" — stale now that the check is decoded and
  has a producer. One-line KDoc cleanup on the next touch of that
  file (deliberately left alone here: the seam needed no change).
- The factory mirrors catalog content by value (see §Why mirrored).
  If a future lane adds a core-visible seam to the catalog, delegate
  instead of mirroring; until then, grep for the catalog name on any
  catalog stub change.
- No `WebPageClient` harness exists (same caveat as A10/A1): the
  wiring lambda itself is covered only indirectly — the pipeline
  tests above wire the real factory as `staticUrlResponse` and prove
  the step-3 behaviour end to end. A tab-level test would need the
  same harness as A10.
- The dex list's trailing "…" means 1DM may map more filenames than
  the 30 evidenced here; a future dex pass that enumerates the rest
  can extend the map without touching the wiring.
