#!/bin/bash
# Parent verification gate for Lane G1 (VS Engine HLS resolve fix, 2026-12-11):
#  redirect loop + in-page fallback in fetchText | DOM referer/UA fix |
#  reason-carrying resolver errors | host diagnostics logging
# Delta-only: runs the tests covering what changed, then :app:assembleDebug.
# Counts are read from JUnit XML afterwards (never regex on stdout).
source ~/workspace/project-neo/ANDROID_ENV.sh
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
export TMPDIR=/home/hatch/workspace/tmp
cd ~/workspace/project-neo
G="-Dorg.gradle.jvmargs=-Xmx2048m"
run() { echo "===== $* ====="; ./gradlew "$@" $G 2>&1 | tail -4; echo "EXIT:$?"; }
run :vs-engine:testDebugUnitTest
run :app:testDebugUnitTest --tests "*VsDownloadMappingTest*" --tests "*VsPickerStateTest*"
run :app:assembleDebug
echo "===== GATE DONE ====="
