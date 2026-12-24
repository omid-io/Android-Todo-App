# Privacy Policy — My Tasks (کارهای من)

**Effective Date:** December 24, 2026  
**Developer Contact:** `3ntimental@gmail.com`  
**Application ID:** `com.mytasks.ai`  
**Repository:** https://github.com/omid-io/Android-Todo-App

## 1. Data Storage & Privacy
**My Tasks** is an offline-first task management application. All tasks, subtasks, categories, and reminders are stored locally on your device using Android Room (SQLite).

We do **not** run any central analytics, tracking, advertising, or data-collection servers.

## 2. Optional Google Drive Backup
If you choose to enable Google Drive Backup:
- The app requests only the non-sensitive `https://www.googleapis.com/auth/drive.file` scope.
- Backups are stored exclusively inside **your own Google Drive** account as a JSON file created by this app.
- The app cannot read, modify, or delete any other files in your Google Drive.
- No developer or third party has access to your Google Drive data.

## 3. Optional Self-Hosted Cloud Sync (BYOS)
If you choose to connect your own Cloudflare Worker + D1 instance:
- Data is sent directly between your device and the Server URL you configure, authenticated by your private Access Token.
- The developer never receives or stores your server URL, token, or synced task data.

## 4. Permissions
- **Notifications & Exact Alarms:** Used solely to deliver your scheduled task reminders.
- **Internet:** Used solely for optional update checks (GitHub Releases API), optional Google Drive backup, and optional user-configured Cloudflare sync.

## 5. Data Deletion
You can delete any task, category, or backup at any time from inside the app, from your Google Drive, or by uninstalling the app.

## 6. Contact
For privacy questions, contact: `3ntimental@gmail.com`.
