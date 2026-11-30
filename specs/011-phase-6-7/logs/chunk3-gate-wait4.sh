#!/bin/bash
# Chunk 3 gate attempt 4 — waits for the cell to go quiet (7A attempt 4
# + the portal probe test are running; 7B is also queued), then runs
# the full quickstart §1 compile set solo via the lane-6 script.
# Log: specs/011-phase-6-7/logs/chunk3-gate-attempt4.log
cd ~/workspace/project-neo || exit 1
LOG="specs/011-phase-6-7/logs/chunk3-gate-attempt4.log"
{
  echo "chunk3 gate attempt4 watcher start utc: $(date -u +%FT%TZ)"
  while pgrep -f "run-build-lane7a.sh|run-build-probe.sh|run-build-lane7b.sh|run-build-lane7c.sh" >/dev/null 2>&1; do
    sleep 60
  done
  echo "cell quiet utc: $(date -u +%FT%TZ); free: $(free -m | awk '/^Mem:/ {print $7}') MB available"
  sandbox/run-build-lane6.sh :core-data:compileDebugUnitTestKotlin :core-engine:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :feature-downloads:compileDebugUnitTestKotlin :feature-browser:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :automation:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin assembleDebug
  echo "CHUNK3_GATE_ATTEMPT4_EXIT:$?"
  echo "chunk3 gate attempt4 end utc: $(date -u +%FT%TZ)"
} > "$LOG" 2>&1
