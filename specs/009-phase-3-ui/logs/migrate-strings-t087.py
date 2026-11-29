#!/usr/bin/env python3
"""T087 strings migration: move lane-C screens' user-visible copy into strings.xml.

Pure literals map by literal -> resource. Interpolated snippets are
replaced by exact source match. Constants objects (SettingsLabels,
SchedulerScreenCopy.HONEST_COPY, OemBatteryGuide.HONEST_LIMIT) are
replaced at their use sites and then removed. Run from the project root.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent.parent  # project-neo/
STRINGS_XML = ROOT / "app/src/main/res/values/strings.xml"

# literal -> (resource name, xml value)
PURE = {
    "Add": ("common_add", "Add"),
    "Allow notifications": ("onboarding_allow_notifications", "Allow notifications"),
    "Cancel": ("common_cancel", "Cancel"),
    "Checksum (MD5 / SHA-1 / SHA-256)": ("options_checksum_label", "Checksum (MD5 / SHA-1 / SHA-256)"),
    "Checksum": ("options_checksum_desc", "Checksum"),
    "Clear": ("common_clear", "Clear"),
    "Cookie reference": ("options_cookie_label", "Cookie reference"),
    "Could not load image.": ("preview_image_failed", "Could not load image."),
    "Crash reporting": ("onboarding_crash_reporting", "Crash reporting"),
    "Credential reference": ("settings_credential_ref", "Credential reference"),
    "Delete": ("common_delete", "Delete"),
    "Delete files": ("bulk_delete_files", "Delete files"),
    "Diagnostics": ("diagnostics_title", "Diagnostics"),
    "Dismiss": ("common_dismiss", "Dismiss"),
    "Empty archive": ("preview_empty_archive", "Empty archive"),
    "Export diagnostics": ("diagnostics_export", "Export diagnostics"),
    "Extract": ("postprocess_extract", "Extract"),
    "File name": ("options_filename_label", "File name"),
    "Files and records": ("storage_delete_files_records", "Files and records"),
    "Files only": ("storage_delete_files_only", "Files only"),
    "Files will be kept unless you choose to delete them.": ("bulk_keep_files_note", "Files will be kept unless you choose to delete them."),
    "Folder": ("options_folder_label", "Folder"),
    "HTTP": ("settings_proxy_http", "HTTP"),
    "Help: downloads stop": ("help_title", "Help: downloads stop"),
    "Host": ("settings_proxy_host", "Host"),
    "Hours": ("scheduler_hours_label", "Hours"),
    "KiB/s, empty means unlimited": ("settings_speed_hint", "KiB/s, empty means unlimited"),
    "Links": ("batch_links_desc", "Links"),
    "Links, one per line": ("batch_links_label", "Links, one per line"),
    "Load more": ("common_load_more", "Load more"),
    "MB per period": ("scheduler_mb_label", "MB per period"),
    "Neo Intelligence Algorithm": ("onboarding_nia_desc", "Neo Intelligence Algorithm"),
    "Neo Intelligence Algorithm (NIA)": ("onboarding_nia", "Neo Intelligence Algorithm (NIA)"),
    "NeoDM is locked": ("applock_locked_title", "NeoDM is locked"),
    "No preview for this file type.": ("preview_no_preview", "No preview for this file type."),
    "Only completed downloads older than 30 days are listed.": ("storage_autodelete_note", "Only completed downloads older than 30 days are listed."),
    "Open battery settings": ("help_open_battery", "Open battery settings"),
    "Open with": ("postprocess_open_with", "Open with"),
    "Options": ("options_title", "Options"),
    "Password": ("postprocess_password_label", "Password"),
    "Pause all": ("bulk_pause_all", "Pause all"),
    "Playing from the start while the rest downloads.": ("preview_playing_prefix", "Playing from the start while the rest downloads."),
    "Port": ("settings_proxy_port", "Port"),
    "Preparing preview…": ("preview_preparing", "Preparing preview…"),
    "Preview": ("preview_desc", "Preview"),
    "Privacy": ("onboarding_privacy", "Privacy"),
    "Privacy policy": ("onboarding_privacy_policy", "Privacy policy"),
    "Probe": ("batch_probe", "Probe"),
    "RAR archives are not supported.": ("postprocess_rar_unsupported", "RAR archives are not supported."),
    "Ready": ("postprocess_ready", "Ready"),
    "Referer": ("options_referer_label", "Referer"),
    "Remove": ("common_remove", "Remove"),
    "Remove all": ("bulk_remove_all", "Remove all"),
    "SOCKS": ("settings_proxy_socks", "SOCKS"),
    "Search history": ("history_search_hint", "Search history"),
    "Seek": ("preview_seek", "Seek"),
    "Sequential": ("options_sequential_desc", "Sequential"),
    "Sequential (preview-friendly)": ("options_sequential", "Sequential (preview-friendly)"),
    "Skip": ("common_skip", "Skip"),
    "Slower: segments fill in order, so a slow start delays the rest.": ("options_sequential_note", "Slower: segments fill in order, so a slow start delays the rest."),
    "Start": ("scheduler_start_label", "Start"),
    "Start all": ("bulk_start_all", "Start all"),
    "Stay informed": ("onboarding_stay_informed", "Stay informed"),
    "Stop": ("scheduler_stop_label", "Stop"),
    "Storage": ("storage_title", "Storage"),
    "This archive needs a password.": ("postprocess_password_needed", "This archive needs a password."),
    "Try again": ("postprocess_try_again", "Try again"),
    "Unlock": ("applock_unlock", "Unlock"),
    "Unlock with your fingerprint or device PIN to continue.": ("applock_locked_body", "Unlock with your fingerprint or device PIN to continue."),
    "User-Agent": ("options_user_agent_label", "User-Agent"),
    "Verify checksum": ("postprocess_verify", "Verify checksum"),
    "Welcome to NeoDM": ("onboarding_welcome", "Welcome to NeoDM"),
    "Biggest files": ("storage_biggest", "Biggest files"),
    "Auto-delete old files": ("storage_autodelete_desc", "Auto-delete old files"),
    "Applies 1 minute after you step away. Caps return when you're back.": ("settings_away_note", "Applies 1 minute after you step away. Caps return when you're back."),
    "Data cap": ("scheduler_data_cap", "Data cap"),
    "Window start time": ("scheduler_start_desc", "Window start time"),
    "Window stop time": ("scheduler_stop_desc", "Window stop time"),
}

# exact source snippet -> replacement (interpolated / concatenated copy)
SNIPPETS = [
    ('Text("Add $good")', 'Text(stringResource(R.string.batch_add_n, good))'),
    ('Text("Auto-delete old files (${candidates.size})")', 'Text(stringResource(R.string.storage_autodelete_n, candidates.size))'),
    ('Text("Delete ${candidates.size} old files?")', 'Text(stringResource(R.string.storage_delete_confirm_n, candidates.size))'),
    ('Text("Remove $count downloads?")', 'Text(stringResource(R.string.bulk_remove_confirm_n, count))'),
    ('text = "${result.url} — ${result.reason ?: "PROBE_FAILED"}"', 'text = stringResource(R.string.batch_probe_failed_n, result.url, result.reason ?: "PROBE_FAILED")'),
    ('text = "Probed $probed of $total"', 'text = stringResource(R.string.batch_probed_n, probed, total)'),
    ('text = "Downloads use ${formatSize(totalBytes)}"', 'text = stringResource(R.string.storage_total_n, formatSize(totalBytes))'),
    ('text = "${item.fileName} — ${formatSize(item.sizeBytes)}"', 'text = stringResource(R.string.storage_file_row_n, item.fileName, formatSize(item.sizeBytes))'),
    ('text = "${duplicates.size} duplicate groups (same name and size)"', 'text = stringResource(R.string.storage_duplicates_n, duplicates.size)'),
    ('text = "${index + 1}. $step"', 'text = stringResource(R.string.help_step_n, index + 1, step)'),
    ('text = "${positionMs / 1000}s / ${durationMs / 1000}s"', 'text = stringResource(R.string.preview_time_n, positionMs / 1000, durationMs / 1000)'),
    ('text = "$count selected"', 'text = stringResource(R.string.bulk_selected_n, count)'),
    ('text = "Extracting… ${state.extractedBytes / 1024} KiB of ${state.totalBytes / 1024} KiB"', 'text = stringResource(R.string.postprocess_extracting_n, state.extractedBytes / 1024, state.totalBytes / 1024)'),
    ('text = "Extracted ${state.extractedFiles.size} files."', 'text = stringResource(R.string.postprocess_extracted_n, state.extractedFiles.size)'),
    ('text = if (zipEntries.isEmpty()) "Empty archive" else "${zipEntries.size} files"', 'text = if (zipEntries.isEmpty()) stringResource(R.string.preview_empty_archive) else stringResource(R.string.preview_files_n, zipEntries.size)'),
    ('contentDescription = "Status: ${status?.name}"', 'contentDescription = stringResource(R.string.history_status_desc, status?.name)'),
    ('contentDescription = "File type $extension"', 'contentDescription = stringResource(R.string.history_type_desc, extension)'),
    ('contentDescription = "Day $label"', 'contentDescription = stringResource(R.string.scheduler_day_desc, label)'),
    ('contentDescription = "Schedule ${schedule.queueName}"', 'contentDescription = stringResource(R.string.scheduler_schedule_desc, schedule.queueName)'),
    ('contentDescription = "Extracting, $percent percent"', 'contentDescription = stringResource(R.string.postprocess_extracting_desc, percent)'),
    ('"NeoDM downloads files you ask for. You are responsible " +\n                        "for what you download and for respecting copyright."',
     'stringResource(R.string.onboarding_welcome_body)'),
    ('"NeoDM shows download progress and completion in " +\n                        "notifications. Allow notifications to see them."',
     'stringResource(R.string.onboarding_notifications_body)'),
    # Constants objects -> resources (use sites).
    ('SettingsLabels.SPEED_LIMIT', 'stringResource(R.string.settings_speed_limit)'),
    ('SettingsLabels.FULL_SPEED_WHEN_AWAY', 'stringResource(R.string.settings_full_speed_when_away)'),
    ('SettingsLabels.PROXY', 'stringResource(R.string.settings_proxy)'),
    ('SettingsLabels.PROXY_KIND', 'stringResource(R.string.settings_proxy_kind)'),
    ('SettingsLabels.WIFI_ONLY', 'stringResource(R.string.settings_wifi_only)'),
    ('SettingsLabels.ALLOW_METERED', 'stringResource(R.string.settings_allow_metered)'),
    ('SettingsLabels.CHARGING_ONLY', 'stringResource(R.string.settings_charging_only)'),
    ('SettingsLabels.MANY_CONNECTIONS', 'stringResource(R.string.settings_many_connections)'),
    ('SettingsLabels.THEME', 'stringResource(R.string.settings_theme)'),
    ('SettingsLabels.PRIVACY', 'stringResource(R.string.settings_privacy)'),
    ('SettingsLabels.APP_LOCK', 'stringResource(R.string.settings_app_lock)'),
    ('SettingsLabels.HIDE_FILENAMES', 'stringResource(R.string.settings_hide_filenames)'),
    ('SchedulerScreenCopy.HONEST_COPY', 'stringResource(R.string.scheduler_honest_copy)'),
    ('OemBatteryGuide.HONEST_LIMIT', 'stringResource(R.string.help_honest_limit)'),
]

# New strings.xml entries (resource name -> xml value; % formats included).
NEW_STRINGS = {
    "batch_add_n": "Add %1$d",
    "storage_autodelete_n": "Auto-delete old files (%1$d)",
    "storage_delete_confirm_n": "Delete %1$d old files?",
    "bulk_remove_confirm_n": "Remove %1$d downloads?",
    "batch_probe_failed_n": "%1$s — %2$s",
    "batch_probed_n": "Probed %1$d of %2$d",
    "storage_total_n": "Downloads use %1$s",
    "storage_file_row_n": "%1$s — %2$s",
    "storage_duplicates_n": "%1$d duplicate groups (same name and size)",
    "help_step_n": "%1$d. %2$s",
    "preview_time_n": "%1$ds / %2$ds",
    "bulk_selected_n": "%1$d selected",
    "postprocess_extracting_n": "Extracting… %1$d KiB of %2$d KiB",
    "postprocess_extracted_n": "Extracted %1$d files.",
    "preview_files_n": "%1$d files",
    "history_status_desc": "Status: %1$s",
    "history_type_desc": "File type %1$s",
    "scheduler_day_desc": "Day %1$s",
    "scheduler_schedule_desc": "Schedule %1$s",
    "postprocess_extracting_desc": "Extracting, %1$d percent",
    "onboarding_welcome_body": "NeoDM downloads files you ask for. You are responsible for what you download and for respecting copyright.",
    "onboarding_notifications_body": "NeoDM shows download progress and completion in notifications. Allow notifications to see them.",
    "settings_speed_limit": "Speed limit",
    "settings_full_speed_when_away": "Full speed when away",
    "settings_proxy": "Proxy",
    "settings_proxy_kind": "Proxy type",
    "settings_wifi_only": "Wi-Fi only",
    "settings_allow_metered": "Allow metered",
    "settings_charging_only": "Charging only",
    "settings_many_connections": "Many connections",
    "settings_theme": "Theme",
    "settings_privacy": "Privacy",
    "settings_app_lock": "App lock",
    "settings_hide_filenames": "Hide filenames on lock screen",
    "scheduler_honest_copy": "Downloads run in a window, not at an exact minute.",
    "help_honest_limit": "NeoDM cannot keep itself alive — Android may still stop downloads on some devices. These steps reduce that.",
}

FILES = [
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/SchedulerScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/SettingsScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/BatchAddScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/BulkActionsBar.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/OnboardingScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/HelpScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/DiagnosticsScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/HistoryScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/StorageScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/PostProcessScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/PreviewScreen.kt",
    "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/PerDownloadOptions.kt",
    "app/src/main/java/com/dreamsofts/neodm/quickaccess/ClipboardPrompt.kt",
    "app/src/main/java/com/dreamsofts/neodm/privacy/AppLock.kt",
]

IMPORT = "import androidx.compose.ui.res.stringResource"


def xml_escape(value: str) -> str:
    return (value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("'", "\\'").replace('"', '\\"'))


def main() -> int:
    for literal, (name, value) in PURE.items():
        NEW_STRINGS.setdefault(name, value)
    # Pure-literal replacements, longest first (avoid substring collisions).
    pure_items = sorted(PURE.items(), key=lambda kv: -len(kv[0]))
    changed_files = []
    for rel in FILES:
        path = ROOT / rel
        text = path.read_text()
        original = text
        for src, dst in SNIPPETS:
            if src in text:
                text = text.replace(src, dst)
        for literal, (name, _) in pure_items:
            quoted = f'"{literal}"'
            if quoted not in text:
                continue
            # Text("...") / text = "..." / contentDescription = "..."
            text = text.replace(f'Text({quoted})', f'Text(stringResource(R.string.{name}))')
            text = text.replace(f'text = {quoted}', f'text = stringResource(R.string.{name})')
            text = text.replace(f'contentDescription = {quoted}', f'contentDescription = stringResource(R.string.{name})')
            text = text.replace(f'label = {{ Text({quoted}) }}', f'label = {{ Text(stringResource(R.string.{name})) }}')
        if text != original:
            if IMPORT not in text:
                # Insert after the first import line.
                text = re.sub(r'(import [^\n]+\n)', r'\1' + IMPORT + '\n', text, count=1)
            path.write_text(text)
            changed_files.append(rel)
    # Remove the now-unused constants objects.
    settings = ROOT / "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/SettingsScreen.kt"
    text = settings.read_text()
    text = re.sub(r'object SettingsLabels \{.*?\n\}\n\n', '', text, count=1, flags=re.S)
    settings.write_text(text)
    scheduler = ROOT / "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/ui/SchedulerScreen.kt"
    text = scheduler.read_text()
    text = re.sub(r'object SchedulerScreenCopy \{.*?\n\}\n\n', '', text, count=1, flags=re.S)
    scheduler.write_text(text)
    guide = ROOT / "feature-downloads/src/main/java/com/dreamsofts/neodm/downloads/OemBatteryGuide.kt"
    text = guide.read_text()
    text = re.sub(r'    /\*\* Honest limit shown with the guide \(FR-3\.9-05\)\. \*/\n    const val HONEST_LIMIT: String =\n        ".*?"\n', '', text, count=1, flags=re.S)
    guide.write_text(text)
    # Append strings.xml entries.
    xml = STRINGS_XML.read_text()
    existing = set(re.findall(r'name="([^"]+)"', xml))
    additions = []
    for name in sorted(NEW_STRINGS):
        if name in existing:
            print(f"SKIP existing: {name}")
            continue
        additions.append(f'    <string name="{name}">{xml_escape(NEW_STRINGS[name])}</string>')
    if additions:
        block = "    <!-- Phase 3.13 (T087): lane-C screens' copy, moved from hardcoded literals. -->\n" + "\n".join(additions) + "\n"
        xml = xml.replace("</resources>", block + "</resources>")
        STRINGS_XML.write_text(xml)
    print("changed files:")
    for f in changed_files:
        print("  " + f)
    print(f"added {len(additions)} strings")
    return 0


if __name__ == "__main__":
    sys.exit(main())
