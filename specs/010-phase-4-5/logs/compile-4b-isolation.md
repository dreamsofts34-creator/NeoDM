# Lane 4B — isolated build + HistoryPerfTest fix (2026-11-28 ~00:40 PKT)

## Why an isolated build script exists

`sandbox/run-build-4b.sh` is a copy of `sandbox/run-build.sh` with exactly
two paths changed: `GRADLE_USER_HOME` → `gradle-home-4b` and the project
copy → `sandbox-test-4b` (mount lines + inner `GRADLE_USER_HOME` export
updated to match). Truststore / rootfs / JDK / SDK mounts stay shared.

Reason: five lanes share `run-build.sh`. Every invocation runs
`./gradlew --stop` on the SHARED gradle-home (step 4c), which stops the
single-use daemons of other lanes' in-flight sandbox builds. Lane 4B lost
five consecutive builds to `Gradle build daemon has been stopped: stop
command received` (2026-11-28 ~00:30 PKT), the last one killed at
`:core-runtime:compileDebugKotlin` — before `:feature-browser` compile even
started, so no compile evidence existed for any lane-4B code.

The variant is kill-proof against other lanes: their `--stop` targets the
shared home only. Other lanes are unaffected (the variant touches only
`-4b` paths). The same AGENTS.md quoting trap applies to the variant.

Warm-up: `gradle-home-4b` was seeded by rsync from the shared home
(excluding `daemon/`, `caches/journal-1`, `workers/`, `notifications/`,
`kotlin-profile/`), so dependency resolution stays warm; transforms and
the daemon registry regenerate on first use.

## HistoryPerfTest.kt — `SQLiteStatement.reset()` removed (T064)

The seed loop used `stmt.reset()` on my recollection that the
`androidx.sqlite.SQLiteStatement` interface declares it. Verification
failed: the resolved `sqlite-jvm` 2.6.2 artifact is POM/module-only in the
local cache (no jar), and the `sqlite-bundled-jvm` jar holds only the 13
`driver/bundled/*` classes — `reset()` could not be confirmed from any
artifact on disk. Only `prepare`/`step`/`bind*` are proven, by
`JvmRoomBridge` (core-data test sources), which uses them.

Fix: the seed loop now re-prepares the INSERT per row (50k prepares inside
one transaction on `:memory:` — still fast; latency is printed, never
asserted). No `reset()` call remains. The isolated compile is the arbiter
for the rest of the file.

## Compile attempts (shared script, all daemon-stop kills)

1. `:feature-browser` main+test — daemon-stop.
2. Retry after 180 s — exec interrupted (service restart).
3. Re-run — daemon-stop.
4. `:feature-browser` + `:app` main+test — daemon-stop.
5. Backgrounded `proc_13217d5aa944` — daemon-stop at 235 s.
6. Full set + `assembleDebug` `proc_f2ac572c7052` — daemon-stop at 341 s
   (killed during `:core-runtime:compileDebugKotlin`).

None of the six produced a compile result for lane-4B code (good or bad).
The isolated variant run is the first real compile attempt.

## First isolated run (2026-11-28 ~00:50 PKT) — OOM kill + 1 real error

`build-4b-first.log`: the build ran 11 min 24 s, reached
`:app:mergeExtDexDebug`, then the cell OOM-killed the Gradle daemon
(-Xmx4g in a 6 GB cell shared with the other lanes' builds). Not a code
failure. Retry is compile-only (no `assembleDebug` — dexing/merging is
the memory hog; the combined gate does the full assemble later).

Real error found before the kill (the only `e:` line in the log):
`MediaScenarios.kt:5:37 Unresolved reference 'Scenario'`. Cause: the file
imports `com.dreamsofts.neodm.harness.Scenario`, but `Scenario` lives in
`com.dreamsofts.neodm.harness.scenarios` — the file's own package, so no
import is needed at all. This was lane 4A's latent error in T035, never
caught because no harness compile completed after T035 landed (every
shared build died at daemon-stop first). Fix: import deleted.
No other `e:` lines — all other imports in the file resolve.

## Third run (2026-11-28 ~01:00 PKT) — config failure, not mine

`build-4b-third.log`: BUILD FAILED in 53 s at configuration time:
`Reserved version catalog alias name: 'material3-window-size-class'`.
Another lane added that alias to `gradle/libs.versions.toml` at 19:59 UTC
(00:59 PKT); Gradle 9.9.2 reserves any alias containing the `class`
segment, so the WHOLE tree stopped configuring — every lane's build was
blocked, not just 4B's. The alias was UNUSED (no build file referenced
it). Lane-4B fix (documented in the TOML comment): renamed the alias to
`material3-window-size`; Maven artifact name + version key unchanged
(`material3-window-size-class`). The owning lane must use
`libs.material3.window.size` when it wires the dependency in.

## Fourth run (2026-11-28 ~01:05 PKT) — version key also reserved

`build-4b-fourth.log`: BUILD FAILED in 56 s — `GeneratedClassCompilationException`:
`Material3WindowSizeVersionAccessors.getClass()` cannot override final
`Object.getClass()`. The VERSION KEY `material3-window-size-class` also
generates accessors. Fix: renamed the version key to
`material3-window-size` too (and its `version.ref`); only the Maven
artifact name stays `material3-window-size-class`. TOML comment updated.

## Fifth run (2026-11-28 ~01:11 PKT) — Phase 3 lane's build file

`build-4b-fifth.log`: BUILD FAILED in 7m 42s, 10 script errors in
`feature-downloads/build.gradle.kts` (edited by the Phase 3 lane at
19:59 UTC). Root cause is ONE line — line 30
`implementation(libs.material3.window.size.class)`: `.class` cannot
follow a dot in Kotlin, so the parser broke at line 30 and all 9 later
errors (lines 31–40, incl. `testImplementation(libs.compose.ui.test.manifest)`)
are cascade noise. Fix: line 30 → `libs.material3.window.size`
(the renamed alias). The `ui-test-manifest` line itself is fine.

## Sixth run (2026-11-28 ~01:21 PKT) — Phase 3 lane's FtsDao

`build-4b-sixth.log`: BUILD FAILED in 6m 47s —
`:core-data:compileDebugKotlin` FAILED, `FtsDao.kt:79` VAL_REASSIGNMENT:
`args += statuses.map { it.name }` on `val args = mutableListOf<Any>()`
resolved to `plus` (returns `List<Any>`) instead of `plusAssign`, so the
compiler tried to reassign the val (and the type mismatched
`List<Any>` vs `MutableList<Any>`). Fix: one line →
`args.addAll(statuses.map { it.name })`. (FtsDao.kt is Phase 3.10 T071,
edited by the Phase 3 lane at 20:11 UTC; core-data is upstream of every
module, so this blocked all lanes too.)

## Seventh run (2026-11-28 ~01:32 PKT) — Phase 3.14 integration, mid-flight

`build-4b-seventh.log`: BUILD FAILED in 6m 57s —
`:core-engine:compileDebugKotlin` FAILED with a cluster of errors from
the Phase 3.14 (T097/T100) integration the Phase 3 lane was landing
live (files edited 20:15–20:21 UTC, build rsync 20:25 UTC). All five
fixes are mechanical, intent-preserving, no design invented:
1. `DownloadEngine.kt`: missing `import com.dreamsofts.neodm.network.ProbeResult`
   (FR-3.1-03 probe method references it; also fixes the EngineImpl
   override error at :1852).
2. `EngineModule.kt`: missing imports for `HeaderProfiles` +
   `MirrorProviderImpl` (both in `com.dreamsofts.neodm.engine`; the
   module is in `.engine.di`). The 12 cascade errors (unknown `download`
   type, uninferred `runCatching`, suspend-in-non-suspend) all follow
   from these two missing imports — both lambdas ARE suspend contexts
   (`MirrorProviderImpl.headersFor` is `suspend`, `SiteRuleProvider.ruleFor`
   is `suspend`), so no signature change was needed.
3. `SiteRuleEvaluator.kt:46`: filter lambda used undefined `rule` →
   `it.host`.
4. `Transport.kt`: the T097 interface change added `headers` to
   `openRange`/`openStream`; both FTP adapters still overrode the old
   4-/2-param signatures ("overrides nothing"). Added
   `headers: Map<String, String> = emptyMap()` to both overrides in
   both adapters; FTP has no header concept, so it is accepted and not
   forwarded to the delegate (whose signatures have no headers param).

## Eighth run (2026-11-28 ~01:50 PKT) — Phase 3.14 DoH, + 25 min

`build-4b-eighth.log`: BUILD FAILED in 25m 30s (cell heavily loaded) —
`:core-network:compileDebugKotlin` FAILED, `DohResolver.kt:102`
EXPOSED_FUNCTION_RETURN_TYPE: `internal fun parseAnswer` returns
`DohAnswer`, which was declared `private data class`. Fix: one word —
`private` → `internal` on `DohAnswer` (keeps it module-private; the
`internal` on parseAnswer is deliberate for tests). NOTE: this run died
before `:core-engine:compileDebugKotlin`, so the five run-7 fixes are
STILL unverified by execution.

## Tenth run (2026-11-28 ~02:11 PKT) — my Transport defaults were wrong

`build-4b-tenth.log`: BUILD FAILED in 12m 59s — `:core-engine:compileDebugKotlin`
FAILED with 4 errors, all mine: `DEFAULT_VALUE_NOT_ALLOWED_IN_OVERRIDE`
(Transport.kt:124/130/147/153). Kotlin forbids default values on
overriding functions. Fix: removed `= emptyMap()` from the four adapter
overrides (param kept, no default). NOTE: the first `sed` also stripped
the defaults from the INTERFACE (lines 55/68) — restored immediately,
since the KDoc relies on them ("Default empty keeps every existing
caller compiling"). `HttpTransport` already had the headers param
(no default) and applies it — the adapters now match its pattern.
Verified: only three `Transport` implementors exist in main sources.
Also verified in this run: `:core-network:compileDebugKotlin` PASSED
(Doh fix works) and no other run-7 fix errored — the Transport defaults
were the only core-engine failure.

## Eleventh run (2026-11-28 ~02:26 PKT) — third OOM kill

`build-4b-eleventh.log`: daemon disappeared (OOM kill) during
`:build-logic:compilePluginsBlocks`, 9m 49s in. The TOML had changed
again at 21:18 UTC (another lane removed the `version.ref` from the
`material3-window-size` entry — BOM-managed, benign; config cache
invalidated, build-logic recompiled). Cell had 3 other lanes' daemons
live (~3.8 GB Java RSS). Mitigation for run 12: check `free`/`ps`
first and launch only into a quiet window; the -Xmx2g cap + 1 worker
already hold my own footprint down.

## Twelfth run (2026-11-28 ~02:44 PKT) — fourth OOM kill

`build-4b-twelfth.log`: OOM kill at 19m during `:core-data:kspDebugKotlin`.
Run 13 lowered the caps: daemon -Xmx1536m, Kotlin daemon -Xmx640m
(edited in run-build-4b.sh).

## Thirteenth run (2026-11-28 ~03:04 PKT) — fifth OOM kill

`build-4b-thirteenth.log`: OOM kill at 11m 47s, just after
`:core-data:compileDebugKotlin` warnings (Tink deprecations, pre-existing).
Note in its log: config cache invalidated because
`automation/build.gradle.kts` changed (another lane). Core-data compile
state survived into run 14 as UP-TO-DATE.

## Fourteenth run (2026-11-28 ~03:16 PKT) — sixth OOM kill

`build-4b-fourteenth.log`: OOM kill at 17m 04s during
`:core-engine:compileDebugKotlin` (kotlinc on the biggest module).
Verified in this run: `:core-data:compileDebugKotlin` UP-TO-DATE,
`:core-network:compileDebugKotlin` PASSED (only warnings). Core-engine
KSP completed; only kotlinc + feature-browser remain. Config cache
invalidated again — `feature-downloads/build.gradle.kts` changed at
22:11 UTC (my line-44 fix intact; the lane's edit is elsewhere).
Next run lowers the daemon to -Xmx1280m (engine KSP is done, so the
daemon no longer needs the KSP headroom); Kotlin daemon stays 640m.

## Memory caps (run-build-4b.sh, from run 3)

- Appended `org.gradle.jvmargs` lowered `-Xmx4g` → `-Xmx2g` (+
  `kotlin.daemon.jvm.options=-Xmx1g`); the real tree's `-Xmx4g` line
  stays, the appended line wins (last occurrence).
- Gradle invoked with `--max-workers=1` (one compile in flight).
- Task lists split per module (feature-browser first, then app) so each
  invocation is a smaller graph. `assembleDebug` dropped from 4B runs —
  the combined gate does the full assemble later.

## Fifteenth run (2026-11-28 ~03:34 PKT) — seventh OOM kill

`build-4b-fifteenth.log`: OOM kill at 13m 29s, just after build-logic
(configuration / early tasks). Daemon cap was 1280m by then.

## Sixteenth run (2026-11-28 ~03:48 PKT) — killed by a runtime restart

`build-4b-sixteenth.log`: interrupted mid-task (last line
`:core-data:compileDebugKotlin`, no Java processes left, no EXIT).
Outcome unknown; re-ran as run 17.

## Seventeenth run (2026-11-28 ~04:05 PKT) — FIRST BUILD TO REACH MY CODE

`build-4b-seventeenth.log`: BUILD FAILED in 14m 32s at
`:feature-browser:compileDebugKotlin` — but core-engine PASSED (the
five run-7 fixes verified) and the failure was 14 REAL errors in
lane-4B/4A code, all fixed for run 18:
- `Tabs.kt` / `TabSwitcher.kt`: `TabState`/`TabInfo` implement
  `SuspendableTab` but declared `id`/`pinned`/`suspended`/`lastActiveAt`
  without `override` → added `override` x4 in each.
- `BrowserChrome.kt:148`: `PullToRefreshBox` content is a `BoxScope`
  receiver; wrapper param changed to `@Composable BoxScope.() -> Unit`.
- `LinkRefreshFlow.kt:69-70`: `Flow.onFirst` does not exist → replaced
  with `merge(...).first()` (first-event-wins, same bounded session).
- `BrowserProcess.kt:52`: `IBrowserService` unresolved — NO
  `compileDebugAidl` task existed in the graph. Root cause: in AGP
  9.5.3 AIDL is OPT-IN (`buildFeatures.aidl`, default off — contrary
  to 4A's assumption). Fix: `buildFeatures { aidl = true }` in
  feature-browser/build.gradle.kts.

## Eighteenth run (2026-11-28 ~04:30 PKT) — AIDL task appears, new failure

`build-4b-eighteenth.log`: BUILD FAILED in 8m 03s at
`:feature-browser:compileDebugAidl`: `/opt/android-sdk/build-tools/36.0.0/aidl:
error while loading shared libraries: libc++.so: cannot open shared
object file`. Root cause: the sandbox has no /proc, so glibc cannot
resolve the aidl binary's `$ORIGIN`-relative lib dir (same family as
the JDK's libjli.so issue). Fix: appended
`:/opt/android-sdk/build-tools/36.0.0/lib64` to `LD_LIBRARY_PATH` in
the chroot export of BOTH `sandbox/run-build.sh` (shared — every lane
compiling feature-browser needs it) and `run-build-4b.sh`.

## Nineteenth run (2026-11-28 ~04:37 PKT) — MAIN COMPILE GREEN, test fails

`build-4b-nineteenth.log`: BUILD FAILED in 3m 27s — but
`:feature-browser:compileDebugKotlin` PASSED (all main-source fixes
verified, AIDL generated). Only `:feature-browser:compileDebugUnitTestKotlin`
failed: `LinkRefreshFlowTest.kt` constructed `DownloadEntity` without
required `partPath`/`createdAt`/`updatedAt`, and `CapturedDownload`
without its 4 nullable params. Fixes: test passes the three entity
fields; `CapturedDownload`'s four nullable params gained `= null`
defaults ("unknown").

## Twentieth run (2026-11-28 ~04:41 PKT) — feature-browser FULLY GREEN, :app KSP blocks

`build-4b-twentieth.log`: BUILD FAILED in 11m 47s — but
`:feature-browser:compileDebugKotlin` AND
`:feature-browser:compileDebugUnitTestKotlin` BOTH PASSED.
The failure is `:app:kspDebugKotlin`: Hilt KSP cannot resolve `Dns`
in `AppModule.provideDns` (Phase 3.14 T105, DoH). Evidence checked
2026-11-28 ~04:55 PKT: `import okhttp3.Dns` IS present (line 43);
`:app` DOES declare `implementation(platform(libs.okhttp.bom))` +
`implementation(libs.okhttp)` (with a comment saying exactly this is
needed); `okhttp3/Dns.class` IS in the resolved `okhttp-jvm-5.4.0.jar`;
no shadowing `Dns` declaration exists; single AppModule.kt. Root cause
NOT found before the 5am deadline — needs a dedicated KSP-classpath
diagnosis (run 21). Feature-browser is green; only :app (T052/T054/
T074 + story compile checks T055/T075) is blocked.
