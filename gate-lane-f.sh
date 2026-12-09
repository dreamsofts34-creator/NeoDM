#!/bin/bash
# Parent verification gate for Lane F (VS Engine wiring, 2026-12-09):
#  vs-engine API gap fix | fulguris-core WebPageClient hook | app host/picker/mapping
# Delta-only: runs the tests covering what changed, then :app:assembleDebug.
# Counts are read from JUnit XML afterwards (never regex on stdout).
source ~/workspace/project-neo/ANDROID_ENV.sh
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
export TMPDIR=/home/hatch/workspace/tmp
cd ~/workspace/project-neo
G="-Dorg.gradle.jvmargs=-Xmx2048m"
run() { echo "===== $* ====="; ./gradlew "$@" $G 2>&1 | tail -4; echo "EXIT:$?"; }
run :vs-engine:testDebugUnitTest
run :core-engine:testDebugUnitTest --tests "com.dreamsofts.neodm.engine.RetryHarnessTest"
run :fulguris-core:testDebugUnitTest --tests "*RequestPipelineTest*" --tests "*JsBridgeTest*" --tests "*DocumentStartScriptsTest*" --tests "*ServiceWorkerPipelineStepTest*" --tests "*TabFailureHandlingTest*" --tests "*FulgurisDownloadListenerTest*"
run :feature-browser:testDebugUnitTest --tests "*BrowserPrefsSiteSettingsTest*" --tests "*SiteSettingsDefaultsTest*" --tests "*SiteSettingsMigrationTest*"
run :app:testDebugUnitTest --tests "*VsDownloadMappingTest*" --tests "*VsPickerStateTest*" --tests "*BrowserChromeUiTest*" --tests "*OmniboxLayoutTest*" --tests "*OmniboxLockSweepTest*" --tests "*OmniboxSuggestGateTest*" --tests "*FulgurisBrowserHandoffTest*" --tests "*NeoStateDownloadEditorTest*" --tests "*NeoStateBrowserTest*" --tests "*AdBlockerTest*"
run :app:assembleDebug
echo "===== GATE DONE ====="
