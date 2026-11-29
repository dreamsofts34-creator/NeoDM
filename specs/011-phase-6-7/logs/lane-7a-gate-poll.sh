#!/bin/bash
# Lane 7A start-gate poll: waits until Lane 6's Chunk 1 (Foundational, T009-T016)
# is compile-green: MIGRATION_4_5 in the tree + schema 5.json + a Chunk 1 compile
# log containing BUILD SUCCESSFUL. Checks every 300 s, up to 36 iterations (~180 min).
# Exits 0 on GATE_SATISFIED, 1 on timeout.
cd ~/workspace/project-neo || exit 1
for i in $(seq 1 36); do
  if grep -rq "MIGRATION_4_5" core-data/src/main/java/com/dreamsofts/neodm/data/ 2>/dev/null \
     && [ -f core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/5.json ]; then
    LOG=$(grep -l "BUILD SUCCESSFUL" specs/011-phase-6-7/logs/compile-6*.md specs/011-phase-6-7/logs/compile-foundational*.md 2>/dev/null | head -1)
    if [ -n "$LOG" ]; then
      echo "GATE_SATISFIED iter=$i utc=$(date -u +%FT%TZ) log=$LOG"
      exit 0
    fi
    echo "iter=$i partial: migration+5.json present, no Chunk 1 compile log yet utc=$(date -u +%FT%TZ)"
  fi
  sleep 300
done
echo "GATE_TIMEOUT utc=$(date -u +%FT%TZ) migration=$([ -d core-data/src/main/java/com/dreamsofts/neodm/data ] && grep -rq MIGRATION_4_5 core-data/src/main/java/com/dreamsofts/neodm/data/ 2>/dev/null && echo yes || echo no)"
exit 1
