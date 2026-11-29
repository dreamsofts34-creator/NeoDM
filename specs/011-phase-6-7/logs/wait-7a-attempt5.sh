#!/bin/bash
# Wait for Lane 7A's build (run-build-lane7a.sh) to exit, then report
# its result. Written as a file so pgrep -f cannot match this watcher
# itself (the pattern lives in the file, not in this process's cmdline).
for i in $(seq 1 60); do
    pgrep -f "run-build-lane7a" >/dev/null || break
    sleep 30
done
echo "7A build gone after $((i * 30))s (or 30 min timeout)"
grep -E "BUILD (FAILED|SUCCESSFUL)|^e: " ~/workspace/project-neo/specs/011-phase-6-7/logs/compile-7-1-attempt5.log | tail -5
tail -4 ~/workspace/project-neo/specs/011-phase-6-7/logs/compile-7-1-attempt5.log
