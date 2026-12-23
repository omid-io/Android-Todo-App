# My Tasks — Self-Hosted Cloudflare Sync (BYOS)

A lightweight, **100% free-tier** Cloudflare Worker + D1 backend that provides:
- **REST Sync API** (`/api/sync`, `/api/tasks`) for the Android app (Last-Write-Wins)
- **Built-in Glassmorphism Web UI / PWA** at `/` (manage tasks from Windows/macOS/browser)
- **Optional Telegram Webhook** at `/telegram/webhook` (only active if `TELEGRAM_BOT_TOKEN` & `ALLOWED_CHAT_ID` secrets are set)

## Quick Automated Setup (Windows PowerShell)

```powershell
cd cloudflare-sync
.\setup.ps1
```

The script will:
1. Log you into Cloudflare once (`npx wrangler login`) if needed.
2. Create the `mytasks-db` D1 database and apply `schema.sql`.
3. Generate a random 32-byte `API_TOKEN` and store it as a Worker secret.
4. Deploy the Worker and print your **Server URL** and **API Token**.

Paste those two values into **My Tasks → Settings → Cloud Sync**.

## Send a Task from Windows PowerShell

```powershell
.\send-task.ps1 -ServerUrl "https://YOUR-WORKER.workers.dev" -Token "YOUR_TOKEN" -Title "Buy milk"
```

## Optional: Telegram Bot Webhook

```powershell
npx wrangler secret put TELEGRAM_BOT_TOKEN
npx wrangler secret put ALLOWED_CHAT_ID
```

Then register `https://YOUR-WORKER.workers.dev/telegram/webhook` with Telegram's `setWebhook` API.

## Network Note
If `*.workers.dev` is restricted on your network, bind a custom domain to the Worker inside your Cloudflare dashboard.
