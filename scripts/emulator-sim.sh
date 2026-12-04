#!/usr/bin/env bash
# NeoDM emulator SIM E2E test — stage 1 launch checks + stage 2 Maestro SIM flows.
#
# Runs on the GitHub Actions runner after reactivecircus/android-
# emulator-runner has booted the emulator (API 29, x86_64,
# google_apis). Stage 1 is plain adb (unchanged in intent);
# stage 2 runs the scripted Maestro SIM flows in .maestro-sim/.
# Manual dispatch ONLY (workflow_dispatch) — the owner's minutes
# rule (2026-12-04 09:27 PKT): E2E no longer auto-runs on push.
# CROSS-FLOW STATE NOTE: sim flow S15 launches with
# clearState: false and asserts state created by earlier sim flows
# (see .maestro-sim/config.yaml) — so the loop below MUST run the
# flows in FLOWS order and MUST NOT clear state between flows;
# Maestro launchApp clearState is per-flow, so the order is what
# preserves the fixture. The normal and hard suites are untouched.
#
# WEBVIEW VERSION (Lane B recommendation, sim run 1): stage 1 also
# prints the emulator's WebView provider version (`adb shell
# dumpsys webviewupdate`, best-effort, saved to
# emulator-sim/webview-version.txt). The phone tab-load crash was
# reported on WebView 157 / API 31 and no E2E run has ever recorded
# which WebView the emulator actually runs — this step closes that
# question permanently. It MUST NOT fail the job if dumpsys errors.
#
# OWNER RULE (2026-12-03 17:50 PKT) — NEVER fix-one-bug-and-retest:
# this job NEVER fails fast. Every stage and every flow runs even if
# an earlier one failed, each result is recorded, and ONE aggregated
# verdict is printed at the end, so the parent gets one complete bug
# list per run and fixes ALL of them in one batch before rebuilding
# and re-testing. The only early exits are preconditions that make ALL
# testing impossible (no APK built, emulator never booted): with no
# APK or no device, no stage or flow could run at all.
#
# Maestro runs each flow as its own `maestro test <file>` invocation
# (not one `maestro test <dir>` call): the upstream CLI has NO
# --continue-on-failure flag — that flag exists only in third-party
# wrappers (Maestro Deck, Grantiva); upstream continues across flows
# only via a .maestro-sim/config.yaml executionOrder block. One
# invocation per flow, exit code captured, loop continues — so the
# no-fail-fast guarantee holds for ANY Maestro version, with no flag
# and no config file to depend on.
#
# Stage 1 checks (v1, kept):
#   1. The debug APK installs.
#   2. MainActivity launches (am start -W).
#   3. The app process is alive after a settle period.
#   4. Logcat has NO "FATAL EXCEPTION" for our package (any crash —
#      including the 2026-12-03 NavHost "browser" start-destination
#      IllegalArgumentException — fails the stage, not the run).
#   5. A screenshot of the launched app is captured.
#
# Stage 2 checks (SIM, Maestro — 15 sim flows: the full-app
# simulated round the owner ordered 2026-12-04 12:19 PKT after the
# hard suite missed too much — multithreading (never exercised in
# E2E), the phone tab-load crash (never reproduced in E2E),
# downloads problems (pause-stuck), full-app UI/UX):
#   S01-segmented-pause-resume (100 MiB pause/resume mid-flight),
#   S02-concurrent-downloads (pause-all / resume-all, all complete),
#   S03-pause-kill-relaunch-resume (resume-after-kill),
#   S04-cancel-readd-duplicate-retry,
#   S05-queue-scheduler-live (middle pause, live counts, toggle),
#   S06-tab-churn-alive (rapid open/close, load while loading),
#   S07-search-navigate-immediately,
#   S08-background-kill-during-load (tab must survive),
#   S09-many-tabs-back-forward (5 tabs, non-monotonic switching),
#   S10-sniffer-grabber-hard,
#   S11-bookmarks-history-hard, S12-settings-hard,
#   S13-queues-scheduler-hard, S14-storage-downloads-manage-hard
#   (real file, detail, remove + re-add — creates S15's fixture),
#   S15-help-diagnostics-return-later (cross-flow persistence, NO
#   clearState — depends on S14's pdf.pdf + S11's bookmarks).
# Each flow gets: its own JUnit report, its own logcat slice, its own
# post-flow screenshot, and a FATAL EXCEPTION re-check (a crash after
# Maestro's last assertion still fails the flow).
#
# Exit code: 0 + "SIM E2E PASS" on success, 1 + "SIM E2E FAIL: <n>
# failure(s): <stage/flow list>" on any failure, so the workflow
# fails loudly — but only after everything ran.
#
# Artifacts (always written, uploaded by the workflow on success AND
# failure): emulator-sim/launch.png, emulator-sim/logcat.txt
# (FULL cumulative logcat for the whole run), emulator-sim/results.txt
# (one line per stage/flow), emulator-sim/logcat-<flow>.txt (per-flow
# slices), emulator-sim/screenshot-after-<flow>.png,
# emulator-sim/maestro/ (JUnit reports, Maestro screenshots,
# commands.json, logs).
#
# Debugging: logcat is cleared before stage 1 and before EVERY flow,
# dumped after stage 1 and after EVERY flow, and appended to the
# cumulative logcat.txt — so the full logcat exists even if a flow
# fails, and each failure has its own slice. The dump lives INSIDE
# this script (not a separate workflow step): the emulator only exists
# while this step runs, so a later step could not reach adb at all.
# The workflow's upload step adds if: always() on top.

set -u
set -o pipefail

PACKAGE="com.dreamsofts.neodm"
ACTIVITY="$PACKAGE/.MainActivity"
APK="app/build/outputs/apk/debug/app-debug.apk"
OUT_DIR="emulator-sim"
MAESTRO_DIR=".maestro-sim"
MAESTRO_OUT="$OUT_DIR/maestro"
# ARM translation (our APK is ARM-only) makes first launch slow:
# give the app this long to settle after am start returns.
SETTLE_SECONDS=20
# One hung flow must not eat the whole job budget: 10 min each, then
# the loop moves on to the next flow (recorded as a timeout failure).
FLOW_TIMEOUT_SECONDS=600
FLOWS="S01-segmented-pause-resume S02-concurrent-downloads S03-pause-kill-relaunch-resume S04-cancel-readd-duplicate-retry S05-queue-scheduler-live S06-tab-churn-alive S07-search-navigate-immediately S08-background-kill-during-load S09-many-tabs-back-forward S10-sniffer-grabber-hard S11-bookmarks-history-hard S12-settings-hard S13-queues-scheduler-hard S14-storage-downloads-manage-hard S15-help-diagnostics-return-later"

mkdir -p "$OUT_DIR" "$MAESTRO_OUT"
# Always exist, even on the early-exit paths below, so the workflow's
# if: always() artifact upload always has something to upload.
: > "$OUT_DIR/logcat.txt"
: > "$OUT_DIR/results.txt"

FAILURES=""
FAIL_COUNT=0

record() {
    # record <stage> <PASS|FAIL|SKIP> <reason>
    local stage="$1" status="$2" reason="$3"
    echo "$stage: $status — $reason" >> "$OUT_DIR/results.txt"
    echo "[$stage] $status: $reason"
    if [ "$status" = "FAIL" ]; then
        FAIL_COUNT=$((FAIL_COUNT + 1))
        if [ -n "$FAILURES" ]; then
            FAILURES="$FAILURES, $stage"
        else
            FAILURES="$stage"
        fi
    fi
}

# Early exit ONLY when no testing is possible at all (no APK / no
# device). Anything else is recorded and the run continues.
early_exit() {
    echo "SIM E2E FAIL: $1"
    echo "EARLY EXIT: $1" >> "$OUT_DIR/results.txt"
    exit 1
}

dump_logcat() {
    # dump_logcat <file> — best effort; never fails the script.
    adb logcat -d > "$1" 2>/dev/null || true
}

clear_logcat() {
    # Best effort: on some images clearing needs privileges the shell
    # user lacks; a failed clear only means a slice holds more history,
    # never a false failure.
    adb logcat -c 2>/dev/null || true
}

crash_in() {
    # crash_in <logcat-file>: 0 if a FATAL EXCEPTION for our package
    # is in the file, 1 otherwise. The "Process: <package>" line sits
    # one line below "FATAL EXCEPTION", hence the -A3 window.
    if grep -A3 "FATAL EXCEPTION" "$1" 2>/dev/null | grep -q "$PACKAGE"; then
        echo "--- crashing logcat lines ($1) ---"
        grep -B2 -A12 "FATAL EXCEPTION" "$1" | head -40
        return 0
    fi
    return 1
}

echo "== NeoDM emulator SIM E2E test =="

# ---------- Preconditions (early exit: nothing could run) ----------
if [ ! -f "$APK" ]; then
    early_exit "debug APK not found at $APK"
fi
echo "APK: $APK ($(du -h "$APK" | cut -f1))"

echo "Waiting for device..."
adb wait-for-device
BOOT_OK=""
for _ in $(seq 1 24); do
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
        BOOT_OK="1"
        break
    fi
    sleep 5
done
if [ -z "$BOOT_OK" ]; then
    early_exit "emulator did not finish booting in 120s"
fi
echo "Emulator booted: $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r'))"

# WebView provider version (Lane B recommendation, sim run 1):
# the phone tab-load crash was reported on WebView 157 / API 31
# and no E2E run has ever recorded which WebView the emulator
# runs. Best-effort ONLY — a dumpsys failure here must never fail
# the job, so every command in this block is guarded. The full
# output is saved to emulator-sim/webview-version.txt (uploaded
# with the artifacts) and the provider/version lines are echoed.
echo "WebView provider version (best-effort)..."
adb shell dumpsys webviewupdate > "$OUT_DIR/webview-version.txt" 2>/dev/null || true
grep -i -E "webview|current.*package|version" "$OUT_DIR/webview-version.txt" 2>/dev/null | head -20 || true
echo "(full dumpsys webviewupdate saved to $OUT_DIR/webview-version.txt)"

# ---------- Stage 1: launch (v1 checks, non-fatal) ----------
STAGE1_FAIL=""

echo "Installing $APK ..."
if adb install -r -g "$APK"; then
    echo "Install OK"
else
    STAGE1_FAIL="adb install failed"
    echo "WARN: install failed — stage 2 flows will still run (they fail at launchApp) and be reported"
fi

# Clear logcat so the stage-1 crash check only sees this launch.
clear_logcat

echo "Launching $ACTIVITY ..."
adb shell am start -W -n "$ACTIVITY"
echo "(am start exit code: $?)"

# Settle — first launch includes dexopt + WebView init, slow under
# ARM translation.
echo "Settling ${SETTLE_SECONDS}s ..."
sleep "$SETTLE_SECONDS"

if [ -z "$STAGE1_FAIL" ]; then
    if ! adb shell pidof "$PACKAGE" > /dev/null 2>&1; then
        STAGE1_FAIL="app process $PACKAGE is not running after launch"
    else
        echo "App process alive: pid $(adb shell pidof "$PACKAGE" | tr -d '\r')"
    fi
fi

dump_logcat "$OUT_DIR/logcat-stage1.txt"
cat "$OUT_DIR/logcat-stage1.txt" >> "$OUT_DIR/logcat.txt"
clear_logcat

if [ -z "$STAGE1_FAIL" ] && crash_in "$OUT_DIR/logcat-stage1.txt"; then
    STAGE1_FAIL="FATAL EXCEPTION for $PACKAGE in logcat (see emulator-sim/logcat-stage1.txt)"
fi

# Screenshot (always attempted — proof of what launch looked like).
if ! adb exec-out screencap -p > "$OUT_DIR/launch.png" 2>/dev/null; then
    [ -n "$STAGE1_FAIL" ] || STAGE1_FAIL="screencap failed"
    echo "WARN: screencap failed"
else
    echo "Screenshot: $OUT_DIR/launch.png ($(du -h "$OUT_DIR/launch.png" | cut -f1))"
fi

# Soft check only (warn, never fail): is our activity the
# foreground one? A system dialog on top can legitimately hide it.
TOP="$(adb shell dumpsys activity activities 2>/dev/null | grep -m1 -i "topResumedActivity" || true)"
echo "Foreground activity: $TOP"
case "$TOP" in
    *"$PACKAGE"*) echo "App is in the foreground" ;;
    *) echo "WARN: app is not the foreground activity (soft check only)" ;;
esac

if [ -n "$STAGE1_FAIL" ]; then
    record "stage1-launch" "FAIL" "$STAGE1_FAIL"
else
    record "stage1-launch" "PASS" "launched, process alive, no crash, screenshot captured"
fi

# ---------- Stage 2: Maestro flows (each run, each recorded) ----------
if ! command -v maestro > /dev/null 2>&1; then
    echo "WARN: maestro CLI not found on PATH — all flows recorded as SKIP"
    for flow in $FLOWS; do
        record "sim-flow-$flow" "SKIP" "maestro CLI not installed (workflow install step failed?)"
    done
else
    echo "Maestro: $(maestro --version 2>&1 | head -1)"
    for flow in $FLOWS; do
        FLOW_FILE="$MAESTRO_DIR/$flow.yaml"
        if [ ! -f "$FLOW_FILE" ]; then
            record "sim-flow-$flow" "FAIL" "flow file missing: $FLOW_FILE"
            continue
        fi
        echo "== Flow: $flow =="
        clear_logcat
        FLOW_FAIL=""
        # One invocation per flow (see header: no --continue-on-failure
        # flag exists upstream). `timeout` bounds a hung flow; the loop
        # always continues to the next flow. Output is teed to the
        # console AND a per-flow log; PIPESTATUS[0] is maestro's exit.
        timeout "$FLOW_TIMEOUT_SECONDS" maestro test \
            --format junit \
            --output "$MAESTRO_OUT/$flow.xml" \
            --test-output-dir "$MAESTRO_OUT" \
            "$FLOW_FILE" 2>&1 | tee "$MAESTRO_OUT/$flow.console.log"
        MAESTRO_STATUS="${PIPESTATUS[0]}"
        if [ "$MAESTRO_STATUS" -eq 124 ]; then
            FLOW_FAIL="flow timed out after ${FLOW_TIMEOUT_SECONDS}s"
        elif [ "$MAESTRO_STATUS" -ne 0 ]; then
            FLOW_FAIL="maestro test exited $MAESTRO_STATUS (see emulator-sim/maestro/$flow.console.log)"
        fi
        dump_logcat "$OUT_DIR/logcat-$flow.txt"
        cat "$OUT_DIR/logcat-$flow.txt" >> "$OUT_DIR/logcat.txt"
        clear_logcat
        # Belt and braces: a crash after Maestro's last assertion
        # would otherwise pass the flow.
        if crash_in "$OUT_DIR/logcat-$flow.txt"; then
            [ -n "$FLOW_FAIL" ] || FLOW_FAIL="FATAL EXCEPTION for $PACKAGE during flow (see emulator-sim/logcat-$flow.txt)"
            echo "WARN: crash found in $flow logcat slice"
        fi
        if ! adb exec-out screencap -p > "$OUT_DIR/screenshot-after-$flow.png" 2>/dev/null; then
            echo "WARN: post-flow screencap failed for $flow"
        fi
        if [ -n "$FLOW_FAIL" ]; then
            record "sim-flow-$flow" "FAIL" "$FLOW_FAIL"
        else
            record "sim-flow-$flow" "PASS" "maestro test exited 0, no crash in logcat slice"
        fi
    done
fi

# ---------- Final capture + aggregated verdict ----------
# Anything the app did after the last flow's dump (e.g. a late crash)
# lands here, appended to the cumulative logcat.
adb logcat -d >> "$OUT_DIR/logcat.txt" 2>/dev/null || true

echo "== SIM E2E SUMMARY =="
cat "$OUT_DIR/results.txt"
if [ "$FAIL_COUNT" -eq 0 ]; then
    echo "SIM E2E PASS: stage 1 + all 15 Maestro SIM flows passed, no crash"
    exit 0
fi
echo "SIM E2E FAIL: $FAIL_COUNT failure(s): $FAILURES"
echo "Fix ALL of them in one batch before rebuilding and re-testing (owner rule 2026-12-03)."
exit 1
