# NeoDM local build sandbox

A local sandbox on this VM where the NeoDM Android project can be built
and tested, so bugs get caught here instead of only through GitHub Actions
CI. It exists because Gradle **could not run on this VM at all** until the
two blockers below were diagnosed and worked around.

## Quick start

```sh
# One-time setup (downloads the Ubuntu base rootfs, builds the truststore)
~/workspace/project-neo/sandbox/setup.sh

# Build the project inside the sandbox (default task: assembleDebug)
~/workspace/project-neo/sandbox/run-build.sh

# Other tasks, e.g. the full local check:
~/workspace/project-neo/sandbox/run-build.sh :app:testDebugUnitTest
~/workspace/project-neo/sandbox/run-build.sh :harness:test
~/workspace/project-neo/sandbox/run-build.sh lintDebug
```

`run-build.sh` syncs a scratch copy of the project first
(`~/toolchain-scratch/sandbox-test/`) — **never builds inside
`~/workspace/project-neo`** and **never pushes anything to GitHub**.

## What the sandbox is

- An **Ubuntu 24.04.3 base rootfs** (`~/toolchain-scratch/sandbox/rootfs/`,
  tarball SHA256-verified) entered with
  `unshare --user --map-root-user --mount --pid --fork` + bind mounts +
  `chroot`. Host tools are bind-mounted in: JDK 17, Android SDK,
  truststore, Gradle home, and the project copy.
- It is **filesystem isolation, not network isolation**: the container
  shares the host network namespace, because the egress proxy is only
  reachable from the host network. Inside, the same JVM flags that make
  Gradle work on the host apply.

## What it is NOT

- **Not systemd-nspawn.** nspawn cannot run in this cell: it must mount
  a fresh sysfs, which needs CAP_SYS_ADMIN in the init user namespace;
  this cell's root (even via sudo) only has net_admin, net_raw,
  sys_ptrace, sys_boot. The unshare/chroot sandbox is the working
  substitute. If a future environment lifts the mount restriction, nspawn
  is the cleaner container — but it is not needed for builds.
- **Not a VM / not Docker.** No docker, podman, qemu, or /dev/kvm here.
- **Not a replacement for GitHub Actions CI.** CI is the independent
  second check; the sandbox is the fast local first check.

## Blocker 1 — Java loopback corruption (the "Gradle cannot run" bug)

A TCP guard intercepts Java's **default dual-stack loopback sockets**:
a Java client connecting to 127.0.0.1 via an IPv4-mapped IPv6 socket gets
the guard's block message ("muse: Other TCP connections is turned off...")
injected into the stream (test: sent byte 42, received 109). Python
loopback is clean; Java to `::1` is clean; Java with
`-Djava.net.preferIPv4Stack=true` is clean. So:

- **Every JVM gets `-Djava.net.preferIPv4Stack=true`** — the Gradle
  *daemon* JVM (via `org.gradle.jvmargs`) **and** the Gradle *client* JVM
  (via `JAVA_TOOL_OPTIONS`; `org.gradle.jvmargs` alone is not enough —
  a probe build failed "Could not receive a message from the daemon"
  until the client flag was added).
- This also fixes the Gradle daemon IPC (the daemon talks to the client
  over loopback) and the `NoSuchElementException` in
  `HttpURLConnection.doTunneling` for Java HTTPS through the proxy.

## Blocker 2 — TLS through the egress proxy (CA rotation)

The egress proxy MITMs TLS with a "Hatch Sandbox Egress CA". Java's
cacerts doesn't have it, so a truststore is built from the JDK cacerts +
the Hatch CA (`~/toolchain-scratch/sandbox/truststore/cacerts`,
password `changeit`).

**The Hatch CA rotates** (observed 2026-11-26: fingerprint changed from
`C0:6D:...` to `F1:24:...` within hours). A stale truststore makes every
Java HTTPS download fail with `PKIX path validation failed: signature
check failed` (Java finds the old CA with the same subject CN and the new
leaf's signature doesn't match). So `refresh-truststore.sh` rebuilds the
truststore from the **live** bundle (`/run/hatch/egress-tls/ca-bundle.pem`,
extracting the cert whose subject contains "Hatch") **before every build**,
and the container's CA bundle (`/etc/ssl/certs/ca-certificates.crt`) is
copied fresh on every run. The proxy **password also rotates**;
`run-build.sh` refreshes the proxy properties in the copy's
`gradle.properties` from the live environment on every run.

If a build fails mid-run with a PKIX/signature error, the CA probably
rotated during the build: just re-run — the truststore is rebuilt first.

## Cell limits the sandbox works around

| Limit | Workaround |
| --- | --- |
| Fresh `/proc` mount: permission denied; binding host `/proc` fails (procfs is tied to its pid namespace) | A minimal fake `/proc` is built fresh on every run: `/proc/self/mountinfo` (host copy) plus `/proc/mounts` and `/proc/self/mounts` (host `/proc/mounts` copies, **fstab format** — this matters: JDK `Files.getFileStore()` reads `/proc/mounts`, not mountinfo, and mountinfo-format lines make every lookup fail with "Mount point not found"). glibc still can't resolve `$ORIGIN` (reads `/proc/self/exe`, deliberately not faked), so the JDK needs `LD_LIBRARY_PATH=/opt/jdk17/lib` to find `libjli.so`. |
| `mknod` blocked | Device nodes come from bind-mounting host `/dev/{null,zero,urandom,full,tty,random}` onto placeholder files. |
| apt inside the container can't drop privileges (`setgroups` denied in the userns) | No unzip/curl installable inside; the Gradle wrapper uses its Java downloader (the 9.9.2 dist is already cached in the shared gradle-home). `run-build.sh` tries apt best-effort and continues on failure. |
| Shared Gradle home: a live host daemon holds the journal-cache lock (`caches/journal-1`) | `run-build.sh` runs `./gradlew --stop` on the host before entering the sandbox; the next host build restarts a daemon on demand. |
| `chown` to unmapped uids blocked | Rootfs tarball extracted with `tar --no-same-owner`; debootstrap fails at maintainer-script chowns, so a prebuilt rootfs is used instead. |
| No docker/podman/qemu/kvm | unshare + chroot (user namespaces are allowed). |
| `/tmp` is a 512 MB tmpfs | All scratch lives under `~/toolchain-scratch/`. |
| Gradle's default user home resolves to `/root/.gradle` | `GRADLE_USER_HOME` is set explicitly to `~/toolchain-scratch/sandbox/gradle-home`. |

## Layout

| Path | What |
| --- | --- |
| `~/workspace/project-neo/sandbox/setup.sh` | One-time setup (rootfs + truststore). Idempotent. |
| `~/workspace/project-neo/sandbox/refresh-truststore.sh` | Rebuild truststore from the live Hatch CA. |
| `~/workspace/project-neo/sandbox/run-build.sh` | Sync copy + refresh + build inside the sandbox. |
| `~/workspace/project-neo/sandbox/STATUS.md` | Milestone log (the hourly status job reads this). |
| `~/toolchain-scratch/sandbox/rootfs/` | Ubuntu 24.04.3 base rootfs (82 MB). |
| `~/toolchain-scratch/sandbox/truststore/cacerts` | Java truststore (rebuilt every run). |
| `~/toolchain-scratch/sandbox/gradle-home` | Gradle user home (wrapper dists, caches, daemon logs). |
| `~/toolchain-scratch/sandbox-test/` | Project copy used for sandbox/host builds. |
| `~/toolchain-scratch/verify-java/`, `~/toolchain-scratch/verify-gradle/` | The original blocker-verification scripts. |

## Troubleshooting

- `PKIX path validation failed: signature check failed` — CA rotated;
  re-run (truststore is rebuilt first). If it persists, check the live
  bundle fingerprint vs the truststore:
  `keytool -list -keystore ~/toolchain-scratch/sandbox/truststore/cacerts -storepass changeit -alias hatch-egress-ca`.
- `Could not receive a message from the daemon` — the Gradle client JVM
  is missing `-Djava.net.preferIPv4Stack=true`; check `JAVA_TOOL_OPTIONS`.
- `libjli.so: cannot open shared object file` inside the sandbox —
  `LD_LIBRARY_PATH=/opt/jdk17/lib` is missing (no `/proc` → no `$ORIGIN`).
- Proxy auth failures — password rotated; `run-build.sh` refreshes it
  from live env, but a build started before a rotation can fail mid-run;
  re-run.
- `Failed to mount sysfs` — that's nspawn; use `run-build.sh` (unshare +
  chroot), not nspawn.
- `Timeout waiting to lock journal cache` — a host Gradle daemon is
  still running and holds the lock; `run-build.sh` stops it first, but
  if you build on the host and then in the sandbox manually, run
  `./gradlew --stop` on the host first.
- `Could not find androidx.compose.ui:ui-test-junit4:.` when running
  `lint` — **project bug, not a sandbox bug**: the catalog entry
  `compose-ui-test-junit4` has no version and the Compose BOM constraint
  doesn't reach the androidTest configuration, so the androidTest
  classpath can't resolve. It blocks `lint` (and any instrumented-test
  run) but not `assembleDebug` or unit tests. Fix it in the project
  (give the entry a version, apply the BOM to androidTest, or drop the
  unused dependency), then re-run lint.

## Bugs found locally (reported, not repaired here)

- **lint blocked: `ui-test-junit4` has no version** (see Troubleshooting
  above). Found 2026-11-26 during the first full local check. CI runs
  lint too (`.github/workflows/ci.yml:61`), so CI will hit this once it
  gets past the test steps.
- **Harness tests: 4 of 52 fail** (`:harness:test`, local sandbox,
  2026-11-26; 48 pass). Details in `STATUS.md` ("Bugs found"):
  ResumabilityTest OOM (test tracks every byte offset in a HashSet);
  signed-url-expiry returns 200 instead of 410; h2-only test blocked
  by an OkHttp `[h2]`-only client validation error (test bug — the
  server's h2 listener starts fine); reset-connection read does not
  observe a reset. The round-2 SSL repair (SslProvider.JDK) fixed the
  h2-listener startup, but the h2 handshake behaviour is still unproven
  because the test client is broken.
