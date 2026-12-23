# My Tasks — Self-Hosted Multi-User Cloudflare Sync (BYOS)

A lightweight, **100% free-tier** Cloudflare Worker + D1 backend with **per-user data isolation (`user_id`)**:
- **Multi-User Isolation:** Share one Worker + D1 instance between multiple people (e.g., yourself and family). Each user receives their own secret token (`USER_TOKENS`) and sees **only their own** categories, tasks, and subtasks.
- **REST Sync API** (`/api/me`, `/api/sync`, `/api/tasks`) for the Android app (Last-Write-Wins).
- **Built-in Glassmorphism Web UI / PWA** at `/` (displays the logged-in `userId` badge).
- **Optional Telegram Webhook** at `/telegram/webhook` (supports both single `ALLOWED_CHAT_ID` and multi-user `TELEGRAM_CHAT_USERS`).

## Quick Automated Setup (Windows PowerShell)

```powershell
cd cloudflare-sync
.\setup.ps1
```

## Multi-User Tokens (e.g. You + Family)

To generate separate isolated tokens for multiple users on the same Worker:

```powershell
.\add-user.ps1 -Users "omid","wife"
```

Paste the **Server URL** and each user's **own token** into their **My Tasks → Settings → Cloud Sync** (and Web UI).

*(Backward compatible: if `API_TOKEN` is set instead of `USER_TOKENS`, requests map to `user_id = "default"`, or `X-User-Id` header if provided.)*

## Send a Task from Windows PowerShell

```powershell
.\send-task.ps1 -ServerUrl "https://YOUR-WORKER.workers.dev" -Token "USER_TOKEN" -Title "Buy milk"
```

## Optional: Telegram Bot Webhook

```powershell
npx wrangler secret put TELEGRAM_BOT_TOKEN
# Single user:
npx wrangler secret put ALLOWED_CHAT_ID
# Or multi-user JSON map:
# '{"123456789":"omid","987654321":"wife"}' | npx wrangler secret put TELEGRAM_CHAT_USERS
```
