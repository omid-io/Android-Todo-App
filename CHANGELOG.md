# 📜 Changelog — My Tasks (کارهای من)

All notable changes to the **My Tasks** project will be documented in this file.

---

## [1.2.0] — 2026-12-24
### Added
- **Google Drive Periodic Backup & Restore (Public / Offline-First):**
  - `GoogleDriveBackupManager` using `Identity.getAuthorizationClient` (`play-services-auth:22.0.0`) with the non-sensitive `drive.file` scope and lightweight Drive REST v3 calls (`HttpURLConnection`).
  - Shared `BackupHelper` with atomic Room `withTransaction` restore.
  - Daily automatic backup via `WorkManager` (`GoogleDriveBackupWorker`) plus Backup Now, Restore, and Auto Backup controls in Settings.
- **Background Cloud Sync Worker:** `CloudSyncWorker` runs periodically when Cloudflare sync is configured.
- **Exact Alarm Permission Prompt:** Android 12+/14+ `canScheduleExactAlarms()` status card and direct Settings button in Reminder Management.
- **Undo Task Delete:** Snackbar with Undo action after deleting a task.

### Fixed
- **CloudSyncManager Overwrite Bug:** Switched sync to **Pull-First + Hash/Dirty Tracking** so newer edits/deletes from Web UI or other devices are never overwritten by stale local records.
- **CloudSync Delete Tombstones:** Local task, subtask, and category deletions are now queued and synced as soft deletes (`deletedAt`).
- **Recurring Task Snooze Bug:** Snoozing a recurring reminder now schedules a one-time +10m alarm without overwriting the task's recurring `reminderTime`.
- **Cloudflare Simplification:** Unified single-token BYOS architecture (removed obsolete `add-user.ps1`).

---

## [1.1.0] — 2026-12-24
### Added
- **Independent Responsive Home Screen Widgets (`Jetpack Glance 1.1.1`):**
  - Configurable **Category Tasks Widget** (All Tasks or any chosen category) with responsive layouts, direct task check-off, and quick `+` button opening Add Task directly in that category.
  - Configurable **Task Checklist Widget** for a single task and its subtasks with progress percentage and direct subtask toggle.
  - Automatic widget refresh after every task, subtask, or category change.
- **Self-Hosted Cloudflare Sync Package (`cloudflare-sync/` — BYOS):**
  - Lightweight Cloudflare Worker + D1 schema + built-in Glassmorphism Web UI (PWA) + optional Telegram webhook + automated PowerShell setup script (`setup.ps1`) and Windows task sender (`send-task.ps1`).
- **Optional Cloud Sync in Android App:**
  - `CloudSyncManager` with token-based two-way sync and optional `Cloud Sync` card in Settings (zero database schema breakage).
- **Subtask Cleanup:** Inline trash delete button for completed subtasks directly on the main screen.

### Fixed
- Wired bundled `Vazirmatn` font weights (`regular`, `medium`, `bold`) in `Type.kt` instead of `FontFamily.Default`.
- Set `android:exported="false"` on internal receivers (`ReminderReceiver`, `NotificationActionReceiver`).
- Fixed overdue recurring alarm scheduling loop in `ReminderReceiver`.
- Switched `ReminderScheduler.cancel()` to `PendingIntent.FLAG_NO_CREATE`.
- Prevented duplicate category names from silently replacing existing row IDs and orphaning tasks.
- Fixed UTC timezone shift in English `DatePickerDialog` and moved day clamping into `LaunchedEffect`.
- Fixed `"system"` language display/toggle in `SettingsBottomSheet` and localized drag-hint string in `CategoryManagerBottomSheet`.
- Ensured `HttpURLConnection.disconnect()` runs in `finally` inside the update checker.
- Removed unused runtime dependencies (`retrofit`, `okhttp`, `logging-interceptor`, `converter-moshi`, `ui-text-google-fonts`).

---

## [1.0.6] — 2026-08-30
### Added
- **Continuous Spring Drag-and-Drop Reordering:** Category reordering with continuous touch tracking on `☰`, hardware-accelerated spring animations (`Modifier.animateItem`), dynamic elevation shadows, and scaling.
- **Dedicated Edit Category Dialog:** New composable in `CategoryDialog.kt` supporting simultaneous editing of category name and 11-color Material palette with isolated keyed state (`remember(category.id)`).

### Fixed
- **Room Database Race Condition:** Replaced individual category update loops with atomic batch `@Update suspend fun updateCategories(...)` in a single SQLite transaction, preventing intermediate out-of-order Room Flow emissions.
- **Ghost Touch / Mismatched Dialog Trigger:** Fixed category selection race conditions and stale remember states when clicking Edit or Delete right after reordering.
- **Dialog Lifecycle Cleanup:** Sanitized `selectedCategoryForAction` to prevent memory leaks and dialog bleeding.

---

## [1.0.5] — 2026-08-29
### Added
- **Minimal Glassmorphism Redesign:**
  - Unified frosted glass card for frameless task title and auto-expanding notes.
  - Horizontal scrolling category chips (`LazyRow`) with active glow border, color indicators, and `+ New Category` chip.
  - Expandable Shamsi Date 📅 and Time 🕒 reminder pills with repeat chips.
- **On-Demand Update Checker:** In-app GitHub Release update checker in Settings that notifies users of new releases with direct APK download prompts.
- **Instant Full-Height Sheet Expansion:** `skipPartiallyExpanded = true` for Settings and Category Manager bottom sheets.
- **Subtask Expansion Persistence:** Maintained collapsible state across lazy list scrolls using `rememberSaveable`.

### Fixed
- Fixed keyboard action focus progression in Add Task sheet.
- Cleaned up repository metadata and passed Gitleaks security scans.

---

## [1.0.4] — 2026-08-28
### Added
- Redesigned Add Task layout with top action save button and navigation bar safe insets.
- Scrollable settings sheet with nested scroll support.

### Fixed
- Prevented keyboard from pushing bottom sheet buttons off-screen.
- Corrected Persian numeral formatting in badge counts.

---

## [1.0.3] — 2026-08-27
### Added
- Sound effects feedback via `ToneGenerator` for tap, completion, and deletion actions.
- Shamsi (Jalali) leap year calculations covering 1400–1420.
- Dynamic Dark and Light themes with mesh canvas gradient shaders.

---

## [1.0.2] — 2026-08-26
### Added
- Offline JSON backup export and Storage Access Framework (SAF) restore.
- Recurrence alarms (Daily, Weekly, Custom Every X Days).
- Notification action buttons for "Done" and "Snooze (+10m)".

---

## [1.0.1] — 2026-08-25
### Added
- Initial production release with 100% Jetpack Compose and Room Persistence.
- Automated GitHub Actions build and release workflow.
