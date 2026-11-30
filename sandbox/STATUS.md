# NeoDM Sandbox — STATUS

Last updated: **2026-11-26 ~11:10 PKT** (UTC+5)

## Bottom line — SANDBOX WORKS

- **Host build: ✅ BUILD SUCCESSFUL.** First full `assembleDebug` on
  this VM: 14m 2s, 320 tasks, APK 33 MB
  (`~/toolchain-scratch/sandbox/NeoDM-debug-host-build.apk`).
  Fresh copy with the harness repair round 2: **BUILD SUCCESSFUL in 20s**
  (310 tasks, all up-to-date — assembleDebug doesn't compile the harness).
- **Sandbox build: ✅ BUILD SUCCESSFUL in 53s** (320 tasks: 126 executed,
  149 from cache, 45 up-to-date) — the unshare+chroot container builds
  the real project. The original "Gradle cannot run on this VM" blocker
  is **fully beaten, on the host AND in the sandbox**.
- **Full local check: DONE (2026-11-26 ~11:20 PKT).**
  - All-modules unit tests: **✅ 25/25 pass** (12 classes, 0 failures).
  - Harness tests: **❌ 48/52 pass, 4 fail** (see "Bugs found" below).
  - `lintDebug`: **❌ BLOCKED by a real project bug** (ui-test-junit4
    has no version) — no lint ran.
- **Owner's local-first rule** ("Locally kro koi raasta nikaal kr"):
  local verification first, GitHub CI only as second check. **Nothing
  has been pushed to GitHub from this work.**

## Root cause of the original blocker (found 2026-11-26 ~09:10 PKT)

A TCP guard intercepts Java's **default dual-stack loopback sockets**:
a Java client connecting to 127.0.0.1 via an IPv4-mapped IPv6 socket gets
the guard's block message injected into the stream (sent byte 42, received
109 — the message starts "muse: Other TCP connections is turned off...").
Evidence: Java→127.0.0.1 default = 255/256 bytes wrong; Java→::1 = 0 diffs;
Java→127.0.0.1 with `-Djava.net.preferIPv4Stack=true` = 0 diffs; Python
loopback intact both ways. Fix: `-Djava.net.preferIPv4Stack=true` on every
JVM (client AND daemon — `org.gradle.jvmargs` alone is not enough;
`JAVA_TOOL_OPTIONS` carries it to the Gradle client JVM too).

## Working recipe (host, proven)

1. `-Djava.net.preferIPv4Stack=true` (Gradle daemon JVM + every JVM).
2. Proxy system properties (https.proxyHost/Port/User/Password, http.*).
3. Truststore = JDK cacerts + Hatch Egress CA.
4. `gradle --version` (8.14.3) works; minimal probe resolved a dependency
   from Maven Central ("deps resolved: 1 files — BUILD SUCCESSFUL in 11s").

## Hatch Egress CA rotates (found 2026-11-26 ~09:50 PKT)

- Truststore built ~09:10 held CA fingerprint
  `C0:6D:00:56:24:3A:76:0C:D4:AD:D6:01:73:F6:F5:B4:87:19:BF:59:69:79:89:21:42:3E:4D:9A:FD:96:D3:73`.
- The proxy now presents `F1:24:14:69:A9:2A:19:00:B5:4A:06:0D:A3:EC:3E:12:2C:19:16:C0:EA:9E:8A:45:E7:C9:32:D7:1C:78:C4:97`
  (bundle + cell-anchors files timestamped 2026-11-26 04:23:44 UTC).
- Effect: the wrapper download of Gradle 9.9.2 failed with
  `PKIX path validation failed: signature check failed` — Java found the
  OLD CA (same subject CN) and the new leaf's signature didn't match it.
- Fix: `sandbox/refresh-truststore.sh` rebuilds the truststore from the
  LIVE bundle (extracts the cert whose subject contains "Hatch") and runs
  before every build. Java HTTPS to github.com / dl.google.com /
  repo.maven.apache.org / services.gradle.org all return 200 after rebuild.
- The proxy PASSWORD also rotates (stale password found in an old
  gradle.properties); run-build.sh refreshes proxy props from live env.

## Container findings (2026-11-26)

- **systemd-nspawn: BLOCKED.** Fails mounting sysfs
  ("Operation not permitted") — sysfs can only be mounted from the init
  user namespace; this cell's root (even via sudo) lacks CAP_SYS_ADMIN
  there (caps: net_admin, net_raw, sys_ptrace, sys_boot only).
- **Manual sandbox: WORKS.** `unshare --user --map-root-user --mount
  --pid --fork` + bind mounts + `chroot` into an Ubuntu 24.04.3 base
  rootfs (tarball SHA256-verified, extracted with `--no-same-owner` —
  plain extraction fails on chown to unmapped uids; debootstrap also
  fails at base-files postinst chown). Rootfs:
  `~/toolchain-scratch/sandbox/rootfs/` (82 MB, no Java/curl/unzip
  inside — tools come from host bind mounts).
- **No /proc inside:** fresh proc mount = permission denied (cell policy),
  and binding host /proc fails (procfs is tied to its pid namespace).
  Consequences and fixes:
  - glibc cannot resolve `$ORIGIN` (reads /proc/self/exe), so the JDK
    fails to find libjli.so — fixed with `LD_LIBRARY_PATH=/opt/jdk17/lib`.
  - Gradle's daemon-dir creation calls `Files.getFileStore()`, which
    (per JDK 17 `LinuxFileStore.findMountEntry` bytecode, disassembled
    from the installed JDK) reads **`/proc/mounts`** — NOT
    `/proc/self/mountinfo` — parses it as **fstab format**, and matches
    mount points by walking up the path until the device changes.
    Feeding it mountinfo-format lines made every lookup fail with
    "Mount point not found", even for "/" itself (proven with a test
    program: `Files.getFileStore` failed for `/`, `/workspace`, and the
    gradle-home path; a synthetic 0:97 mountinfo entry did NOT help).
    Fix: the fake /proc provides `/proc/mounts` + `/proc/self/mounts`
    as copies of the host's real `/proc/mounts` (fstab format), and
    `/proc/self/mountinfo` as a copy of the host's mountinfo. After
    that, `Files.getFileStore` returns `overlay` for every sandbox path.
- **mknod blocked** -> device nodes come from bind-mounting host
  /dev/{null,zero,urandom,full,tty,random} onto placeholder files.
- **apt inside the container: BLOCKED.** apt drops privileges to the
  `_apt` user, which needs setgroups/setuid — denied in the userns
  (`setgroups 65534 failed`). So no unzip/curl can be installed inside;
  the Gradle wrapper uses its Java downloader (fine — the 9.9.2 dist is
  already cached in the shared gradle-home). run-build.sh tries apt
  best-effort and continues on failure.
- **Shared gradle-home needs the host daemon stopped first.** The
  sandbox shares GRADLE_USER_HOME with the host; a live host daemon
  holds the journal-cache lock (`caches/journal-1`) and the sandbox
  build fails with "Timeout waiting to lock journal cache". run-build.sh
  now runs `./gradlew --stop` on the host before entering the sandbox.
- Bind mounts that work: /etc/hosts, /etc/resolv.conf, JDK, Android SDK,
  truststore, gradle-home, project copy. tmpfs mount in a userns works;
  only proc/sysfs mounts and mknod are blocked.

## Scripts (in ~/workspace/project-neo/sandbox/)

- `setup.sh` — downloads/verifies/extracts the rootfs, builds truststore.
- `refresh-truststore.sh` — rebuilds truststore from the live Hatch CA.
- `run-build.sh [task...]` — syncs the project copy from
  ~/workspace/project-neo, refreshes truststore + proxy props, stops the
  host Gradle daemon, enters the sandbox, runs
  `./gradlew <task> --no-daemon --console=plain` (default assembleDebug).
  The truststore is bind-mounted to the SAME absolute path inside and
  outside the container, so one gradle.properties works in both worlds.

## Harness repair round 2 — in the fresh copy (verified by sync)

- `harness/.../H2OnlyServer.kt` now uses `SslProvider.JDK` with
  `SelectorFailureBehavior.FATAL_ALERT` + `SelectedListenerFailureBehavior.FATAL_ALERT`
  (OpenSSL provider rejects FATAL_ALERT — verified from real Netty
  4.2.17 source by the repair team); `HarnessServer.kt` wrapper
  messages fixed. Both files confirmed present in the synced copy
  (`~/toolchain-scratch/sandbox-test/harness/...`, mtimes 04:53 UTC).
- The repair is verified by `:harness:test` — the CI failures (33, all
  from the h2-only listener's SSL setup) are the key local proof.
- **Harness test result (local, sandbox, 2026-11-26 ~11:20 PKT): 48/52
  pass, 4 fail.** The round-2 repair FIXED the listener startup — the
  server (all 3 listeners, incl. h2-only) starts fine, which is why
  26/29 ScenarioContractTest tests pass; the CI failure mode (h2-only
  listener SSL setup) is gone. But 4 tests still fail, and one of them
  is the h2-only behaviour test itself — blocked by a TEST-client bug
  (OkHttp rejects a bare `[h2]` protocol list), so the h2-only
  handshake behaviour is still unproven locally. Details in "Bugs found".

## Bugs found (reported, NOT repaired — need the project team)

### 1. `lint` (and any androidTest resolution) fails: `ui-test-junit4` has no version
- `gradle/libs.versions.toml:38`: `compose-ui-test-junit4 = { group =
  "androidx.compose.ui", name = "ui-test-junit4" }` — no version.
- `app/build.gradle.kts:18`: `androidTestImplementation(libs.compose.ui.test.junit4)`.
- The Compose BOM (`compose-bom` 2026.04.01) constraint does not reach
  the androidTest configuration, so Gradle resolves an empty version:
  `Could not find androidx.compose.ui:ui-test-junit4:.` — this fails
  `:app:generateDebugAndroidTestLintModel` at configuration time, so
  `lintDebug`/`lint` cannot run at all. It does NOT affect assembleDebug
  or unit tests (they never resolve the androidTest classpath).
- CI also runs lint (`.github/workflows/ci.yml:61`), so CI will hit this
  too once it gets past the test steps. Likely fix (for the project
  team): give the catalog entry a version (e.g. `version.ref =
  "composeBom"`), or apply the BOM platform to the androidTest
  configuration, or drop the dependency (the scaffold has no
  instrumented tests yet).

### 2. Harness tests: 4 of 52 fail (local, sandbox, `:harness:test`)
48 pass (incl. all 18 RangeSupport, all 29 minus 3 ScenarioContract,
Extensibility, RequestLog, ScenariosDoc). The 4 failures:
- **ResumabilityTest — dropped-connection** (`ResumabilityTest.kt:88`):
  `java.lang.OutOfMemoryError: Java heap space` (HashMap.resize ←
  HashSet.add). The test verifies "no byte fetched twice" by adding
  EVERY byte offset of the 10 MiB file (~10.5M boxed Longs) to a
  HashSet — ~500 MB+, over the default 512 MB test heap. Test-design
  bug: track ranges/intervals, not individual bytes (or raise the test
  heap). Not a server bug — the server log entries were produced.
- **ScenarioContractTest — signed-url-expiry** (`ScenarioContractTest.kt:427`):
  `expected:<410> but was:<200>`. After the signed URL expires the
  server still returns 200 (serves the file) instead of 410 Gone.
  Expiry is not enforced (server bug) or the test's expiry timing is
  wrong — needs the harness team to confirm which.
- **ScenarioContractTest — h2-only listener** (`ScenarioContractTest.kt:500`):
  `IllegalArgumentException: protocols must contain h2_prior_knowledge
  or http/1.1: [h2]` at `OkHttpClient.Builder.protocols` ←
  `HarnessTestBase.tlsClient` (`HarnessTestBase.kt:92`). TEST bug: the
  test builds an OkHttp client with protocols `[HTTP_2]` only, which
  OkHttp rejects before connecting. The server's h2-only handshake
  behaviour is therefore still unproven — the test never connects.
  (The server side starts fine, so the round-2 SSL fix holds for
  startup; only this behaviour test is blocked.)
- **ScenarioContractTest — reset-connection** (`ScenarioContractTest.kt:162`):
  `expected the reset-connection body read to fail with a reset`. The
  client read the body without observing a reset. The RST simulation
  (SO_LINGER 0 reflective approach, S-2 spike, with plain-close
  fallback) is not delivering an observable reset — possibly the
  fallback ran, or the client read buffered data first. Needs the
  harness team to confirm.

## Current builds / checks (all on the freshly synced copy incl. repair round 2)

- **Host build: ✅ BUILD SUCCESSFUL in 20s** (310 tasks, all up-to-date).
- **Sandbox build: ✅ BUILD SUCCESSFUL in 53s** (320 tasks: 126
  executed, 149 from cache, 45 up-to-date).
- **All-modules unit tests: ✅ 25/25 pass** (12 classes, 0 failures;
  `testDebugUnitTest`, BUILD SUCCESSFUL in 1m 35s).
- **Harness tests: ❌ 48/52 pass, 4 fail** (`:harness:test`, 3m 21s).
  Details in "Bugs found".
- **`lintDebug`: ❌ BLOCKED** by the ui-test-junit4 no-version bug
  (configuration failure; no lint ran).

## Files / locations

- Project copy: `~/toolchain-scratch/sandbox-test/`
- Sandbox rootfs: `~/toolchain-scratch/sandbox/rootfs/`
- Truststore: `~/toolchain-scratch/sandbox/truststore/cacerts`
- Gradle home: `~/toolchain-scratch/sandbox/gradle-home`
- Host APK (first local build): `~/toolchain-scratch/sandbox/NeoDM-debug-host-build.apk` (33 MB)
- Env: `~/workspace/project-neo/ANDROID_ENV.sh`
- Verification scripts: `~/toolchain-scratch/verify-java/`,
  `~/toolchain-scratch/verify-gradle/`, `~/toolchain-scratch/sandbox-diag/`
  (LoopTest, HttpsTest, FSTest, DevTest + disassembled LinuxFileStore)

## Repair round — all 5 bugs FIXED (Project Repair Team, 2026-11-26 ~11:12 PKT)
Verified by main agent from the real JUnit XML reports + the fixed files.
Nothing pushed to GitHub (owner local-first rule).

- **`:harness:test` — 52/52 pass, 0 failures** (was 48/52), BUILD SUCCESSFUL.
- **`:app:lintDebug` — runs, 13 warnings / 0 errors**, BUILD SUCCESSFUL (was
  blocked at configuration). Warnings informational only (pinned-version
  notices, sandbox-copy ProxyPassword, Geist UnusedResources,
  MissingApplicationIcon scaffold gap, intentional cleartext config).
- **`testDebugUnitTest` all modules — 25/25 pass** (12 classes).
- Fixes: (1) `androidTestImplementation(platform(libs.compose.bom))` in
  `app/build.gradle.kts`; (2) ResumabilityTest interval tiling (O(1) memory,
  strictly stronger check); (3) signed-url-expiry test polls until
  `epochSecond > exp` (was a test-timing bug — server was correct); (4) h2-only:
  test client `[HTTP_2, HTTP_1_1]` + assert negotiated `HTTP_2`, H2StreamHandler
  → plain `ChannelDuplexHandler`, lowercase HTTP/2 headers — h2 handshake now
  PROVEN locally; (5) reset-connection: `ChannelAccess.kt` unwraps
  `RoutingCall → getPipelineCall() → getEngineCall()` + `setAccessible(true)`,
  RST path now runs (SO_LINGER 0). Files changed: 6 (see repair report).
- **Phase 0 is now FULLY GREEN locally.** Open items 1–2 above are CLOSED.

## Open items

1. ~~Harness 4 failures → harness/project team (see "Bugs found").~~ FIXED — see
   "Repair round" above (52/52, h2-only proven locally).
2. ~~`lintDebug` — blocked by the ui-test-junit4 no-version bug.~~ FIXED — lint
   runs, 0 errors.
3. nspawn remains impossible in this cell; the unshare/chroot sandbox is
   fully sufficient for builds and is now proven end-to-end.

## Incidents (kept from earlier notes)

- A detached `nohup debootstrap ... &` run was stopped when a runtime
  approval timed out (log showed tar failing mid-extraction). Foreground
  runs are used instead now.
- One exec call was interrupted by a service restart; its effects were
  re-checked before retrying (gradle --version re-run cleanly).
- plugins.gradle.org: curl 200 but Java TLS handshake timed out twice at
  30s — retesting; may not be needed if plugin markers resolve from
  Google Maven / Maven Central first.
