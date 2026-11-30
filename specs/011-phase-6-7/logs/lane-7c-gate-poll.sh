#!/bin/bash
# Lane 7C start-gate poll: waits until Lane 7B's Chunk 7 permission gate exists.
# Gate = PermissionGate.kt + AuditLogger.kt in :mcp AND tasks T071+T073 ticked
# (7B ticks only after compile green) AND a Chunk 7 compile log present.
# Checks every 300 s, up to 30 iterations (~150 min). Exits 0 on GATE_SATISFIED, 1 on timeout.
cd ~/workspace/project-neo || exit 1
for i in $(seq 1 30); do
  GATE=$(find mcp -name 'PermissionGate.kt' 2>/dev/null | head -1)
  AUDIT=$(find mcp -name 'AuditLogger.kt' 2>/dev/null | head -1)
  T071=$(grep -c '^- \[x\] T071 ' specs/011-phase-6-7/tasks.md 2>/dev/null)
  T073=$(grep -c '^- \[x\] T073 ' specs/011-phase-6-7/tasks.md 2>/dev/null)
  LOG=$(ls specs/011-phase-6-7/logs/compile-7-*.md 2>/dev/null | head -1)
  if [ -n "$GATE" ] && [ -n "$AUDIT" ] && [ "$T071" = "1" ] && [ "$T073" = "1" ] && [ -n "$LOG" ]; then
    echo "GATE_SATISFIED iter=$i utc=$(date -u +%FT%TZ) gate=$GATE audit=$AUDIT log=$LOG"
    exit 0
  fi
  echo "iter=$i utc=$(date -u +%FT%TZ) gate=$([ -n "$GATE" ] && echo yes || echo no) audit=$([ -n "$AUDIT" ] && echo yes || echo no) T071=$T071 T073=$T073 log=$([ -n "$LOG" ] && echo yes || echo no)"
  sleep 300
done
echo "GATE_TIMEOUT utc=$(date -u +%FT%TZ)"
exit 1
