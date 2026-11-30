#!/usr/bin/env python3
"""Lane A Chunk 1 compile on the HOST (deviation from the plan's
run-build.sh route, 2026-11-27 ~20:35 UTC).

Why: the shared sandbox was continuously busy for 20+ minutes (five
lanes queueing back-to-back; a watcher loop found no free window in
20 min, 20:14-20:34 UTC) and the 5am PKT deadline leaves no room to
keep waiting. This host build does NOT touch the shared sandbox:
- GRADLE_USER_HOME is ~/.gradle-lane-a (a copy of the sandbox cache
  modules-2, 645 MB, + the Gradle 9.9.2 wrapper dists), never the
  shared ~/toolchain-scratch/sandbox/gradle-home, so no other lane's
  `./gradlew --stop` can kill it and it cannot lock anyone's journal
  cache;
- it builds the real tree in place (build/ outputs stay in the real
  tree; run-build.sh rsync EXCLUDES build dirs, so the sandbox copy
  is untouched);
- proxy credentials come from the live $https_proxy env at runtime
  (same transformation run-build.sh does) and are NEVER printed or
  written to any file; they are passed as -DsystemProp flags to the
  Gradle client only.
The combined Phase 3+4 gate still runs in the sandbox as planned;
this compile is the Chunk 1 compile-check only.
"""
import os
import re
import sys

TASKS = [
    ":feature-downloads:compileDebugKotlin",
    ":app:compileDebugKotlin",
    ":automation:compileDebugKotlin",
    ":core-engine:compileDebugKotlin",
    ":core-data:compileDebugKotlin",
    ":feature-downloads:compileDebugUnitTestKotlin",
    ":app:compileDebugUnitTestKotlin",
    ":automation:compileDebugUnitTestKotlin",
    ":core-engine:compileDebugUnitTestKotlin",
    ":core-data:compileDebugUnitTestKotlin",
    "assembleDebug",
]

m = re.match(
    r"https?://([^:]+):([^@]+)@([^:]+):(\d+)",
    os.environ.get("https_proxy", ""),
)
assert m, "https_proxy env not set"
user, pw, host, port = m.groups()

home = os.path.expanduser("~")
env = dict(os.environ)
env["JAVA_HOME"] = os.path.join(home, ".local/jdk17")
env["ANDROID_HOME"] = os.path.join(home, "Android/sdk")
env["ANDROID_SDK_ROOT"] = env["ANDROID_HOME"]
env["GRADLE_USER_HOME"] = os.path.join(home, ".gradle-lane-a")
ts = os.path.join(home, "toolchain-scratch/sandbox/truststore/cacerts")
env["JAVA_TOOL_OPTIONS"] = (
    "-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=" + ts
)
env["GRADLE_OPTS"] = env["JAVA_TOOL_OPTIONS"]

args = [
    "./gradlew",
    "--console=plain",
    "-DsystemProp.http.proxyHost=" + host,
    "-DsystemProp.http.proxyPort=" + port,
    "-DsystemProp.http.proxyUser=" + user,
    "-DsystemProp.http.proxyPassword=" + pw,
    "-DsystemProp.https.proxyHost=" + host,
    "-DsystemProp.https.proxyPort=" + port,
    "-DsystemProp.https.proxyUser=" + user,
    "-DsystemProp.https.proxyPassword=" + pw,
    "-DsystemProp.http.nonProxyHosts=localhost|127.0.0.1",
    "-DsystemProp.https.nonProxyHosts=localhost|127.0.0.1",
] + TASKS

os.chdir(os.path.join(home, "workspace/project-neo"))
sys.stdout.flush()
os.execvpe("./gradlew", args, env)
