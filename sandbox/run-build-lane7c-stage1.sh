#!/usr/bin/env bash
# STAGE-1 VARIANT (2026-11-29): module-scoped compiles ONLY, at REDUCED
# heap (daemon 1024m / Kotlin daemon 512m) because host memory sits at
# 0.5–2 GB and the 2048m full-gate caps do not fit. Do NOT use this
# script for assembleDebug or the final pass — run-build-lane7c.sh
# (2048m/640m) is the full-gate script and must keep its caps.
# NeoDM sandbox — LANE-7C ISOLATED VARIANT of run-build.sh.
# Identical except: own GRADLE_USER_HOME (gradle-home-7c) + own project
# copy (sandbox-test-7c). Reason: five lanes share run-build.sh; every
# invocation runs ./gradlew --stop on the SHARED gradle-home, which kills
# the single-use daemons of other lanes' in-flight builds. Lane 4B lost
# five consecutive builds to daemon-stop this way (2026-11-28 ~00:30 PKT).
# This variant is kill-proof against other lanes: their --stop targets
# the shared home only. Truststore/rootfs/JDK/SDK mounts stay shared
# (read-mostly, idempotent refresh). First run needs a warm gradle-home
# copy (warm gradle-home-7c copied from gradle-home-7b); afterwards incremental.
# Same quoting trap as run-build.sh applies inside the chroot block.
# Usage: run-build-lane7c.sh [gradle-task...]   (default: assembleDebug)
#
# How it works (see README.md for the full story):
#   unshare --user --map-root-user --mount --pid --fork
#     + bind mounts (JDK, Android SDK, truststore, gradle-home, project copy)
#     + chroot into an Ubuntu 24.04.3 base rootfs
#   The container shares the host network namespace (the egress proxy is
#   only reachable from the host network), so this is FILESYSTEM isolation,
#   not network isolation. Java's loopback corruption is neutralised by
#   -Djava.net.preferIPv4Stack=true (the guard only corrupts Java's
#   default dual-stack loopback sockets) and by the refreshed truststore.
#
# Known cell limits this script works around:
#   * systemd-nspawn cannot run here (sysfs mount needs CAP_SYS_ADMIN in
#     the init user namespace; even sudo has the same limited caps).
#   * Fresh /proc cannot be mounted (permission denied) -> no /proc inside.
#     Consequence: glibc cannot resolve $ORIGIN (it reads /proc/self/exe),
#     so the JDK needs LD_LIBRARY_PATH=/opt/jdk17/lib to find libjli.so.
#   * mknod is blocked -> device nodes come from bind-mounting host /dev/*
#     onto placeholder files.
#   * The Hatch Egress CA rotates -> truststore + container CA bundle are
#     rebuilt from the live bundle on every run. The proxy password also
#     rotates -> gradle.properties proxy props are refreshed from live env.
set -euo pipefail

SB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRATCH="$HOME/toolchain-scratch/sandbox"
ROOTFS="$SCRATCH/rootfs"
COPY="$HOME/toolchain-scratch/sandbox-test-7c"
TS_PATH="$HOME/toolchain-scratch/sandbox/truststore/cacerts"
GH_PATH="$HOME/toolchain-scratch/sandbox/gradle-home-7c"
TASK="${*:-assembleDebug}"

[ -f "$ROOTFS/etc/os-release" ] || { echo "Run setup.sh first."; exit 1; }

# 1. Sync the project copy from the real tree (never build inside it).
rsync -a --delete \
  --exclude '.git' --exclude '.gradle' --exclude 'build' --exclude '**/build' \
  "$HOME/workspace/project-neo/" "$COPY/"

# 2. Refresh the truststore from the CURRENT Hatch CA (rotation-safe).
"$SB_DIR/refresh-truststore.sh"

# 3. Refresh proxy credentials in the copy's gradle.properties from live env.
python3 - "$COPY/gradle.properties" <<'PY'
import os, re, sys
p = sys.argv[1]
lines = open(p).read().split('\n')
m = re.match(r'https?://([^:]+):([^@]+)@([^:]+):(\d+)', os.environ.get('https_proxy', ''))
assert m, 'https_proxy env not set'
u, pw, h, pt = m.groups()
out = [l for l in lines if not l.startswith('systemProp.http.proxy') and not l.startswith('systemProp.https.proxy')]
for scheme in ('http', 'https'):
    out.append('systemProp.%s.proxyHost=%s' % (scheme, h))
    out.append('systemProp.%s.proxyPort=%s' % (scheme, pt))
    out.append('systemProp.%s.proxyUser=%s' % (scheme, u))
    out.append('systemProp.%s.proxyPassword=%s' % (scheme, pw))
# Truststore path must be the SAME inside and outside the container:
# the truststore dir is bind-mounted to this exact path in both worlds.
out.append('systemProp.https.nonProxyHosts=localhost|127.0.0.1')
out.append('systemProp.http.nonProxyHosts=localhost|127.0.0.1')
open(p, 'w').write('\n'.join(out))
print('proxy props refreshed from live env')
PY

# Ensure the sandbox jvmargs line is present (survives the rsync).
grep -q 'preferIPv4Stack=true' "$COPY/gradle.properties" || cat >> "$COPY/gradle.properties" <<EOF
# Lane-7C memory cap: the cell OOM-killed
# two -Xmx4g daemons while other lanes build concurrently. 2g daemon +
# 1g Kotlin daemon + --max-workers=1 below keeps one compile in flight.
# Run 12 (02:44 PKT) was OOM-killed a 4th time at core-data:ksp with
# those caps, so run 13 lowers further: 1536m daemon + 640m Kotlin
# daemon. If a daemon OOMs on heap (clean failure, not a cell kill),
# raise the daemon cap back — the cell kill is the worse outcome.
# Lane 7B (2026-11-29): daemon raised 1280m -> 2048m. D8 dex merge
# OOM'd twice at 1280m ("GC overhead limit exceeded" at
# :app:mergeExtDexDebug, gate attempts 1+2) — the app grew past
# what 1280m can dex (11 modules + MCP SDK + Ktor). 2048m is the
# script's own documented solo-build size ("2g daemon"); keep the
# Kotlin daemon at 640m (the OOM was in D8, not kotlinc). Lane 7C
# starts at 2048m on this lesson — do not lower it for assemble gates.
# Solo builds only — the pre-launch cell-quiet guard still applies.
org.gradle.jvmargs=-Xmx1024m -XX:+UseParallelGC -Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$TS_PATH
kotlin.daemon.jvm.options=-Xmx512m
EOF

# 4. Fresh CA bundle inside the container (rotation-safe) + mount-point dirs.
mkdir -p "$ROOTFS/etc/ssl/certs" "$ROOTFS/opt/jdk17" "$ROOTFS/opt/android-sdk" \
         "$ROOTFS/opt/truststore" "$ROOTFS/workspace" \
         "$ROOTFS$(dirname "$TS_PATH")" "$ROOTFS$GH_PATH" \
         "$ROOTFS/proc" "$ROOTFS/sys"
cp /run/hatch/egress-tls/ca-bundle.pem "$ROOTFS/etc/ssl/certs/ca-certificates.crt"
cp "$SCRATCH/truststore/bundle-hatch-ca.pem" "$ROOTFS/usr/local/share/ca-certificates/hatch-egress-ca.crt" 2>/dev/null || true

# 4b. Minimal FAKE /proc: the cell blocks mounting or bind-mounting the
# real /proc, but Gradle's daemon-dir creation calls Files.getFileStore(),
# which (per the JDK 17 LinuxFileStore bytecode — findMountEntry reads
# "/proc/mounts", NOT /proc/self/mountinfo) parses /proc/mounts in FSTAB
# format and matches mount points by walking up the path until the
# device changes. So the fake /proc must provide:
#   /proc/mounts and /proc/self/mounts — copies of the host's /proc/mounts
#       (fstab format: "device dir type options 0 0"). Feeding these
#       mountinfo-format lines made every lookup fail with
#       "Mount point not found", even for "/" itself.
#   /proc/self/mountinfo — copy of the host's mountinfo, for anything
#       that reads that format.
# (Do NOT fake /proc/self/exe: glibc $ORIGIN would resolve wrongly for
# non-JDK binaries; the JDK keeps using LD_LIBRARY_PATH instead.)
mkdir -p "$ROOTFS/proc/self"
cp /proc/self/mountinfo "$ROOTFS/proc/self/mountinfo"
cp /proc/mounts "$ROOTFS/proc/mounts"
cp /proc/mounts "$ROOTFS/proc/self/mounts"

# 4c. Stop any Gradle daemon running on the HOST that uses this gradle-home.
# The sandbox build shares GRADLE_USER_HOME with the host; a live host
# daemon holds the journal-cache lock (caches/journal-1) and the sandbox
# build would fail with "Timeout waiting to lock journal cache".
# --stop is graceful; the next host build restarts a daemon on demand.
(
  cd "$COPY"
  export JAVA_HOME="$HOME/.local/jdk17"
  export ANDROID_HOME="$HOME/Android/sdk"
  export GRADLE_USER_HOME="$GH_PATH"
  export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$TS_PATH"
  export GRADLE_OPTS="-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$TS_PATH"
  ./gradlew --stop --console=plain >/dev/null 2>&1 || true
)
echo "host Gradle daemon stopped (if any was running)"

# 5. Enter the sandbox and build.
unshare --user --map-root-user --mount --pid --fork bash -c '
set -e
R="'"$ROOTFS"'"
mount --bind /etc/hosts "$R/etc/hosts"
mount --bind /etc/resolv.conf "$R/etc/resolv.conf"
mount --bind /home/hatch/.local/jdk17 "$R/opt/jdk17"
mount --bind /home/hatch/Android/sdk "$R/opt/android-sdk"
mount --bind /home/hatch/toolchain-scratch/sandbox/truststore "$R/home/hatch/toolchain-scratch/sandbox/truststore"
mount --bind /home/hatch/toolchain-scratch/sandbox/gradle-home-7c "$R/home/hatch/toolchain-scratch/sandbox/gradle-home-7c"
mount --bind /home/hatch/toolchain-scratch/sandbox-test-7c "$R/workspace"
for d in null zero urandom full tty random; do touch "$R/dev/$d"; mount --bind "/dev/$d" "$R/dev/$d"; done

chroot "$R" /bin/bash -c "
export HOME=/root
export JAVA_HOME=/opt/jdk17
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk
export GRADLE_USER_HOME=/home/hatch/toolchain-scratch/sandbox/gradle-home-7c
export PATH=/opt/jdk17/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export LD_LIBRARY_PATH=/opt/jdk17/lib:/opt/android-sdk/build-tools/36.0.0/lib64
export JAVA_TOOL_OPTIONS=\"-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=/home/hatch/toolchain-scratch/sandbox/truststore/cacerts\"
export GRADLE_OPTS=\"-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=/home/hatch/toolchain-scratch/sandbox/truststore/cacerts\"
export http_proxy=\"$http_proxy\" https_proxy=\"$https_proxy\" HTTP_PROXY=\"$HTTP_PROXY\" HTTPS_PROXY=\"$HTTPS_PROXY\" no_proxy=\"$no_proxy\" NO_PROXY=\"$NO_PROXY\"
export SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt CURL_CA_BUNDLE=/etc/ssl/certs/ca-certificates.crt
export TERM=xterm

# Best-effort: install unzip/curl/ca-certificates inside the container so
# the Gradle wrapper can use curl. Non-fatal if it fails (wrapper falls
# back to its Java downloader, which uses JAVA_TOOL_OPTIONS).
if ! command -v unzip >/dev/null 2>&1; then
  (export DEBIAN_FRONTEND=noninteractive; apt-get update -qq && apt-get install -y -qq unzip curl ca-certificates >/tmp/apt.log 2>&1 && update-ca-certificates >/dev/null 2>&1) || echo \"apt install skipped/failed (see /tmp/apt.log inside container) — continuing with Java downloader\"
fi

cd /workspace
# --no-daemon: the sandbox Gradle client must not attach to a daemon
# started on the host (it would see the project at /workspace, which does
# not exist on the host). A fresh daemon inside the container is correct.
# NOTE: the task string is spliced in by the outer shell, so a multi-arg
# invocation works too. Do not simplify the gradlew line to an unquoted
# TASK variable: that would expand in the inner shell, where TASK is
# unset, and Gradle would run its help task instead of the build.
# Quoting rule for this whole block: no quote chars, no backticks, no
# dollar signs in comments here. They break the nested shell quoting.
./gradlew '"$TASK"' --no-daemon --console=plain --max-workers=1
"
'
echo "sandbox build exit: $?"
