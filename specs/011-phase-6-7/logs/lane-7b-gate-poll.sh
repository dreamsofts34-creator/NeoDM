#!/bin/bash
# Lane 7B start-gate poll: waits until BOTH prerequisites exist:
#  (A) Lane 6 Chunk 1: PairedDeviceEntity + AuditLogEntity + mcp_enabled/ai_perm_* keys
#  (B) Lane 7A Chunk 6: :mcp module skeleton (settings include + McpModule) + registry seams
# Checks every 300 s, up to 36 iterations (~180 min). Exits 0 on GATE_SATISFIED, 1 on timeout.
cd ~/workspace/project-neo || exit 1
for i in $(seq 1 36); do
  A_OK=0; B_OK=0
  if [ -f core-data/src/main/java/com/dreamsofts/neodm/data/PairedDeviceEntity.kt ] \
     && [ -f core-data/src/main/java/com/dreamsofts/neodm/data/AuditLogEntity.kt ] \
     && grep -q "mcp_enabled" core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt 2>/dev/null \
     && grep -q "ai_perm_downloads" core-data/src/main/java/com/dreamsofts/neodm/data/EngineSettings.kt 2>/dev/null; then
    A_OK=1
  fi
  if [ -d mcp ] && grep -q 'include(":mcp")' settings.gradle.kts; then
    REG=$(find mcp -name '*Registry*.kt' 2>/dev/null | head -1)
    MOD=$(find mcp -name 'McpModule*.kt' 2>/dev/null | head -1)
    if [ -n "$REG" ] && [ -n "$MOD" ]; then B_OK=1; fi
  fi
  echo "iter=$i utc=$(date -u +%FT%TZ) chunk1=$A_OK chunk6=$B_OK"
  if [ "$A_OK" = 1 ] && [ "$B_OK" = 1 ]; then
    echo "GATE_SATISFIED iter=$i utc=$(date -u +%FT%TZ)"
    exit 0
  fi
  sleep 300
done
echo "GATE_TIMEOUT utc=$(date -u +%FT%TZ)"
exit 1
