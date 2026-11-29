#!/bin/bash
# Chunk 3 assembleDebug re-run — the first attempt reached
# :app:packageDebug and died when the OOM killer took the Gradle
# daemon (three builds live at once: mine + 7B + probe). Waits for a
# quiet cell, then runs assembleDebug-only solo.
# Log: specs/011-phase-6-7/logs/chunk3-assemble2.log
cd ~/workspace/project-neo || exit 1
LOG="specs/011-phase-6-7/logs/chunk3-assemble2.log"
{
  echo "chunk3 assemble2 watcher start utc: $(date -u +%FT%TZ)"
  while pgrep -f "run-build-lane7a.sh|run-build-lane7b.sh|run-build-lane7c.sh|run-build-probe.sh" >/dev/null 2>&1; do
    sleep 60
  done
  echo "cell quiet utc: $(date -u +%FT%TZ); free: $(free -m | awk '/^Mem:/ {print $7}') MB available"
  sandbox/run-build-lane6.sh assembleDebug
  echo "CHUNK3_ASSEMBLE2_EXIT:$?"
  echo "chunk3 assemble2 end utc: $(date -u +%FT%TZ)"
} > "$LOG" 2>&1
