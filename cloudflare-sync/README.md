# My Tasks — Self-Hosted Cloudflare Sync (Unified Single-Token BYOS)

A lightweight, **100% free-tier** Cloudflare Worker + D1 backend. Every user deploys their own instance on their own free Cloudflare account with one command:
- **Unified Shared Database:** Use the same `API_TOKEN` on your phone, PC Web UI, and any family device to stay synced in real time on the same task list.
- **Built-in Glassmorphism Web UI / PWA** at `/`.
- **Optional Telegram Webhook** at `/telegram/webhook` (active only when `TELEGRAM_BOT_TOKEN` & `ALLOWED_CHAT_ID` secrets are set).

## Quick Automated Setup (Windows PowerShell)

```powershell
cd cloudflare-sync
.\setup.ps1
```

Paste the printed **Server URL** and **API Token** into **My Tasks → Settings → Cloud Sync** (and in the Web UI).

## Send a Task from Windows PowerShell

```powershell
.\send-task.ps1 -ServerUrl "https://YOUR-WORKER.workers.dev" -Token "YOUR_TOKEN" -Title "Buy milk"
```
