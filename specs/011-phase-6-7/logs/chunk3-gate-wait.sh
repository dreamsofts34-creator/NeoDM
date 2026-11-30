#!/bin/bash
# Chunk 3 gate (T027 6.2 + T033 6.3) — waits for Lane 7A's build to
# finish first (one Gradle build at a time on this cell), then runs
# the full quickstart §1 compile set via the lane-6 isolated script.
# Log: specs/011-phase-6-7/logs/chunk3-gate.log
cd ~/workspace/project-neo || exit 1
LOG="specs/011-phase-6-7/logs/chunk3-gate.log"
{
  echo "chunk3 gate watcher start utc: $(date -u +%FT%TZ)"
  while pgrep -f "run-build-lane7a.sh" >/dev/null 2>&1; do
    sleep 60
  done
  echo "lane7a build finished utc: $(date -u +%FT%TZ); free: $(free -m | awk '/^Mem:/ {print $7}') MB available"
  sandbox/run-build-lane6.sh :core-data:compileDebugUnitTestKotlin :core-engine:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :feature-downloads:compileDebugUnitTestKotlin :feature-browser:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :automation:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin assembleDebug
  echo "CHUNK3_GATE_EXIT:$?"
  echo "chunk3 gate end utc: $(date -u +%FT%TZ)"
} > "$LOG" 2>&1
