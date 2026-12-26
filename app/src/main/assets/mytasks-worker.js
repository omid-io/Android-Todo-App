const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization",
};

function jsonResponse(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS_HEADERS },
  });
}

function getBearerToken(req) {
  const auth = req.headers.get("Authorization") || "";
  if (!auth.startsWith("Bearer ")) return "";
  return auth.slice(7).trim();
}

async function sha256Hex(text) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function randomHex(bytes = 24) {
  const arr = new Uint8Array(bytes);
  crypto.getRandomValues(arr);
  return [...arr].map((b) => b.toString(16).padStart(2, "0")).join("");
}

let schemaReady = false;

async function ensureSchema(db) {
  if (schemaReady) return;
  await db.batch([
    db.prepare(`CREATE TABLE IF NOT EXISTS categories (
      sync_id TEXT PRIMARY KEY,
      name TEXT NOT NULL,
      color_hex TEXT NOT NULL DEFAULT '#4F46E5',
      is_default INTEGER NOT NULL DEFAULT 0,
      order_index INTEGER NOT NULL DEFAULT 0,
      updated_at INTEGER NOT NULL,
      deleted_at INTEGER
    )`),
    db.prepare(`CREATE TABLE IF NOT EXISTS tasks (
      sync_id TEXT PRIMARY KEY,
      title TEXT NOT NULL,
      description TEXT NOT NULL DEFAULT '',
      category_sync_id TEXT NOT NULL,
      is_completed INTEGER NOT NULL DEFAULT 0,
      reminder_time INTEGER,
      repeat_type TEXT,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      deleted_at INTEGER
    )`),
    db.prepare(`CREATE TABLE IF NOT EXISTS subtasks (
      sync_id TEXT PRIMARY KEY,
      task_sync_id TEXT NOT NULL,
      title TEXT NOT NULL,
      is_completed INTEGER NOT NULL DEFAULT 0,
      updated_at INTEGER NOT NULL,
      deleted_at INTEGER
    )`),
    db.prepare(`CREATE TABLE IF NOT EXISTS web_auth (
      key TEXT PRIMARY KEY,
      salt TEXT NOT NULL,
      hash TEXT NOT NULL,
      updated_at INTEGER NOT NULL
    )`),
    db.prepare(`CREATE TABLE IF NOT EXISTS web_sessions (
      token TEXT PRIMARY KEY,
      created_at INTEGER NOT NULL,
      expires_at INTEGER NOT NULL
    )`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_categories_updated ON categories(updated_at)`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_tasks_updated ON tasks(updated_at)`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_subtasks_updated ON subtasks(updated_at)`),
    db.prepare(`CREATE INDEX IF NOT EXISTS idx_subtasks_task ON subtasks(task_sync_id)`),
  ]);
  schemaReady = true;
}

async function isAuthorized(req, env) {
  const token = getBearerToken(req);
  if (!token) return false;
  if (env.API_TOKEN && token === env.API_TOKEN) return true;
  await ensureSchema(env.DB);
  const now = Date.now();
  const row = await env.DB.prepare(
    "SELECT token FROM web_sessions WHERE token = ? AND expires_at > ?"
  ).bind(token, now).first();
  return Boolean(row);
}

const SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;

export default {
  async fetch(req, env) {
    if (req.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(req.url);
    const path = url.pathname;

    if (path === "/health") {
      return jsonResponse({ ok: true, service: "mytasks-sync", now: Date.now() });
    }

    if (path === "/manifest.webmanifest") {
      return new Response(
        JSON.stringify({
          name: "My Tasks",
          short_name: "My Tasks",
          start_url: "/",
          display: "standalone",
          background_color: "#0b1120",
          theme_color: "#6366f1",
        }),
        { headers: { "Content-Type": "application/manifest+json; charset=utf-8" } }
      );
    }

    if (path === "/" && req.method === "GET") {
      return new Response(WEB_UI_HTML, {
        headers: { "Content-Type": "text/html; charset=utf-8" },
      });
    }

    // Optional Telegram Webhook
    if (path === "/telegram/webhook" && req.method === "POST") {
      if (!env.TELEGRAM_BOT_TOKEN || !env.ALLOWED_CHAT_ID) {
        return jsonResponse({ ok: false, error: "Telegram webhook not configured" }, 404);
      }
      await ensureSchema(env.DB);
      return handleTelegramWebhook(req, env);
    }

    // Public Web Auth endpoints
    if (path === "/api/auth/status" && req.method === "GET") {
      await ensureSchema(env.DB);
      const row = await env.DB.prepare("SELECT key FROM web_auth WHERE key = 'main'").first();
      return jsonResponse({ ok: true, hasPassword: Boolean(row) });
    }

    if (path === "/api/auth/login" && req.method === "POST") {
      await ensureSchema(env.DB);
      const body = await req.json().catch(() => ({}));
      const password = String(body.password || "");
      if (!password) {
        return jsonResponse({ ok: false, error: "Password is required" }, 400);
      }
      const row = await env.DB.prepare("SELECT salt, hash FROM web_auth WHERE key = 'main'").first();
      if (!row) {
        return jsonResponse({ ok: false, error: "No web password has been set yet" }, 404);
      }
      const computed = await sha256Hex(`${row.salt}:${password}`);
      if (computed !== row.hash) {
        return jsonResponse({ ok: false, error: "Incorrect password" }, 401);
      }
      const sessionToken = `ws_${randomHex(24)}`;
      const now = Date.now();
      await env.DB.prepare(
        "INSERT INTO web_sessions (token, created_at, expires_at) VALUES (?, ?, ?)"
      ).bind(sessionToken, now, now + SESSION_TTL_MS).run();
      env.DB.prepare("DELETE FROM web_sessions WHERE expires_at <= ?").bind(now).run().catch(() => {});
      return jsonResponse({ ok: true, token: sessionToken, expiresAt: now + SESSION_TTL_MS });
    }

    if (path.startsWith("/api/")) {
      if (!(await isAuthorized(req, env))) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }

      await ensureSchema(env.DB);

      if (path === "/api/auth/set-password" && req.method === "POST") {
        const body = await req.json().catch(() => ({}));
        const password = String(body.password || "");
        if (password.length < 4) {
          return jsonResponse({ ok: false, error: "Password must be at least 4 characters" }, 400);
        }
        const salt = randomHex(16);
        const hash = await sha256Hex(`${salt}:${password}`);
        const now = Date.now();
        await env.DB.prepare(
          `INSERT INTO web_auth (key, salt, hash, updated_at)
           VALUES ('main', ?, ?, ?)
           ON CONFLICT(key) DO UPDATE SET salt = excluded.salt, hash = excluded.hash, updated_at = excluded.updated_at`
        ).bind(salt, hash, now).run();
        return jsonResponse({ ok: true });
      }

      if (path === "/api/auth/logout" && req.method === "POST") {
        const token = getBearerToken(req);
        if (token && token.startsWith("ws_")) {
          await env.DB.prepare("DELETE FROM web_sessions WHERE token = ?").bind(token).run();
        }
        return jsonResponse({ ok: true });
      }

      if (path === "/api/info" && req.method === "GET") {
        const [catsCnt, tasksCnt, activeCnt, subsCnt, authRow] = await Promise.all([
          env.DB.prepare("SELECT COUNT(*) AS cnt FROM categories WHERE deleted_at IS NULL").first(),
          env.DB.prepare("SELECT COUNT(*) AS cnt FROM tasks WHERE deleted_at IS NULL").first(),
          env.DB.prepare("SELECT COUNT(*) AS cnt FROM tasks WHERE deleted_at IS NULL AND is_completed = 0").first(),
          env.DB.prepare("SELECT COUNT(*) AS cnt FROM subtasks WHERE deleted_at IS NULL").first(),
          env.DB.prepare("SELECT key FROM web_auth WHERE key = 'main'").first(),
        ]);

        return jsonResponse({
          ok: true,
          version: "1.4.1",
          serverTime: Date.now(),
          hasWebPassword: Boolean(authRow),
          telegramEnabled: Boolean(env.TELEGRAM_BOT_TOKEN && env.ALLOWED_CHAT_ID),
          counts: {
            categories: Number(catsCnt?.cnt || 0),
            tasks: Number(tasksCnt?.cnt || 0),
            activeTasks: Number(activeCnt?.cnt || 0),
            subtasks: Number(subsCnt?.cnt || 0),
          },
        });
      }

      if (path === "/api/sync" && req.method === "GET") {
        const since = Number(url.searchParams.get("since") || "0") || 0;
        const [cats, tasks, subs] = await Promise.all([
          env.DB.prepare("SELECT * FROM categories WHERE updated_at > ? ORDER BY order_index ASC")
            .bind(since)
            .all(),
          env.DB.prepare("SELECT * FROM tasks WHERE updated_at > ? ORDER BY created_at ASC")
            .bind(since)
            .all(),
          env.DB.prepare("SELECT * FROM subtasks WHERE updated_at > ?")
            .bind(since)
            .all(),
        ]);

        return jsonResponse({
          serverTime: Date.now(),
          categories: (cats.results || []).map(rowToCategory),
          tasks: (tasks.results || []).map(rowToTask),
          subtasks: (subs.results || []).map(rowToSubtask),
        });
      }

      if (path === "/api/sync" && req.method === "POST") {
        const body = await req.json();
        const statements = [];

        for (const c of body.categories || []) {
          statements.push(
            env.DB.prepare(
              `INSERT INTO categories (sync_id, name, color_hex, is_default, order_index, updated_at, deleted_at)
               VALUES (?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(sync_id) DO UPDATE SET
                 name = excluded.name,
                 color_hex = excluded.color_hex,
                 is_default = excluded.is_default,
                 order_index = excluded.order_index,
                 updated_at = excluded.updated_at,
                 deleted_at = excluded.deleted_at
               WHERE excluded.updated_at >= categories.updated_at`
            ).bind(c.syncId, c.name, c.colorHex, c.isDefault ? 1 : 0, c.orderIndex || 0, c.updatedAt, c.deletedAt ?? null)
          );
        }

        for (const t of body.tasks || []) {
          statements.push(
            env.DB.prepare(
              `INSERT INTO tasks (sync_id, title, description, category_sync_id, is_completed, reminder_time, repeat_type, created_at, updated_at, deleted_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(sync_id) DO UPDATE SET
                 title = excluded.title,
                 description = excluded.description,
                 category_sync_id = excluded.category_sync_id,
                 is_completed = excluded.is_completed,
                 reminder_time = excluded.reminder_time,
                 repeat_type = excluded.repeat_type,
                 created_at = excluded.created_at,
                 updated_at = excluded.updated_at,
                 deleted_at = excluded.deleted_at
               WHERE excluded.updated_at >= tasks.updated_at`
            ).bind(
              t.syncId,
              t.title,
              t.description || "",
              t.categorySyncId || "uncategorized",
              t.isCompleted ? 1 : 0,
              t.reminderTime ?? null,
              t.repeatType ?? null,
              t.createdAt || Date.now(),
              t.updatedAt,
              t.deletedAt ?? null
            )
          );
        }

        for (const s of body.subtasks || []) {
          statements.push(
            env.DB.prepare(
              `INSERT INTO subtasks (sync_id, task_sync_id, title, is_completed, updated_at, deleted_at)
               VALUES (?, ?, ?, ?, ?, ?)
               ON CONFLICT(sync_id) DO UPDATE SET
                 task_sync_id = excluded.task_sync_id,
                 title = excluded.title,
                 is_completed = excluded.is_completed,
                 updated_at = excluded.updated_at,
                 deleted_at = excluded.deleted_at
               WHERE excluded.updated_at >= subtasks.updated_at`
            ).bind(s.syncId, s.taskSyncId, s.title, s.isCompleted ? 1 : 0, s.updatedAt, s.deletedAt ?? null)
          );
        }

        if (statements.length > 0) {
          await env.DB.batch(statements);
        }

        return jsonResponse({ ok: true, serverTime: Date.now(), applied: statements.length });
      }

      if (path === "/api/tasks" && req.method === "POST") {
        const body = await req.json();
        if (!body.title || !body.title.trim()) {
          return jsonResponse({ ok: false, error: "Title is required" }, 400);
        }
        const now = Date.now();
        const syncId = crypto.randomUUID();
        const categorySyncId = body.categorySyncId || "uncategorized";
        await env.DB.prepare(
          `INSERT INTO tasks (sync_id, title, description, category_sync_id, is_completed, reminder_time, repeat_type, created_at, updated_at, deleted_at)
           VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, NULL)`
        )
          .bind(syncId, body.title.trim(), (body.description || "").trim(), categorySyncId, body.reminderTime ?? null, body.repeatType ?? null, now, now)
          .run();

        return jsonResponse({ ok: true, syncId, createdAt: now, updatedAt: now }, 201);
      }
    }

    return jsonResponse({ ok: false, error: "Not found" }, 404);
  },
};

function rowToCategory(r) {
  return {
    syncId: String(r.sync_id),
    name: String(r.name),
    colorHex: String(r.color_hex),
    isDefault: Number(r.is_default) === 1,
    orderIndex: Number(r.order_index),
    updatedAt: Number(r.updated_at),
    deletedAt: r.deleted_at == null ? null : Number(r.deleted_at),
  };
}

function rowToTask(r) {
  return {
    syncId: String(r.sync_id),
    title: String(r.title),
    description: String(r.description || ""),
    categorySyncId: String(r.category_sync_id || "uncategorized"),
    isCompleted: Number(r.is_completed) === 1,
    reminderTime: r.reminder_time == null ? null : Number(r.reminder_time),
    repeatType: r.repeat_type == null ? null : String(r.repeat_type),
    createdAt: Number(r.created_at),
    updatedAt: Number(r.updated_at),
    deletedAt: r.deleted_at == null ? null : Number(r.deleted_at),
  };
}

function rowToSubtask(r) {
  return {
    syncId: String(r.sync_id),
    taskSyncId: String(r.task_sync_id),
    title: String(r.title),
    isCompleted: Number(r.is_completed) === 1,
    updatedAt: Number(r.updated_at),
    deletedAt: r.deleted_at == null ? null : Number(r.deleted_at),
  };
}

async function handleTelegramWebhook(req, env) {
  const update = await req.json();
  const chatId = update.message?.chat?.id;
  const text = (update.message?.text || "").trim();
  if (!chatId || String(chatId) !== String(env.ALLOWED_CHAT_ID) || !text) {
    return jsonResponse({ ok: true });
  }

  const sendReply = async (msg) => {
    await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ chat_id: chatId, text: msg }),
    });
  };

  if (text === "/list") {
    const res = await env.DB.prepare(
      "SELECT title FROM tasks WHERE is_completed = 0 AND deleted_at IS NULL ORDER BY created_at DESC LIMIT 20"
    ).all();
    const lines = (res.results || []).map((r, i) => `${i + 1}. ${String(r.title)}`);
    await sendReply(lines.length ? lines.join("\n") : "No active tasks.");
    return jsonResponse({ ok: true });
  }

  const now = Date.now();
  const syncId = crypto.randomUUID();
  await env.DB.prepare(
    `INSERT INTO tasks (sync_id, title, description, category_sync_id, is_completed, reminder_time, repeat_type, created_at, updated_at, deleted_at)
     VALUES (?, ?, '', 'uncategorized', 0, NULL, NULL, ?, ?, NULL)`
  )
    .bind(syncId, text, now, now)
    .run();

  await sendReply(`Added: ${text}`);
  return jsonResponse({ ok: true });
}

const WEB_UI_HTML = `<!doctype html>
<html lang="en" dir="ltr" data-theme="dark">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <link rel="manifest" href="/manifest.webmanifest" />
  <title>My Tasks</title>
  <link rel="preconnect" href="https://fonts.googleapis.com" />
  <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
  <link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700;800&family=Vazirmatn:wght@400;500;600;700;800&display=swap" rel="stylesheet" />
  <style>
    :root {
      --font: "Inter", system-ui, -apple-system, "Segoe UI", sans-serif;
      --bg: #080d1a;
      --surface: rgba(15, 23, 42, 0.72);
      --surface-solid: #11192e;
      --surface-hover: rgba(255, 255, 255, 0.06);
      --border: rgba(255, 255, 255, 0.1);
      --text: #f1f5f9;
      --muted: #94a3b8;
      --primary: #6366f1;
      --primary-hover: #4f46e5;
      --primary-soft: rgba(99, 102, 241, 0.16);
      --success: #10b981;
      --danger: #ef4444;
      --danger-soft: rgba(239, 68, 68, 0.14);
      --shadow: 0 18px 50px rgba(0, 0, 0, 0.35);
      --mesh: radial-gradient(circle at 12% 8%, rgba(79, 70, 229, 0.30), transparent 38%),
              radial-gradient(circle at 88% 18%, rgba(14, 165, 233, 0.18), transparent 36%),
              radial-gradient(circle at 50% 92%, rgba(139, 92, 246, 0.18), transparent 42%);
    }
    html[lang="fa"] { --font: "Vazirmatn", system-ui, -apple-system, Tahoma, sans-serif; }
    html[data-theme="light"] {
      --bg: #f1f5f9;
      --surface: rgba(255, 255, 255, 0.84);
      --surface-solid: #ffffff;
      --surface-hover: rgba(15, 23, 42, 0.04);
      --border: rgba(15, 23, 42, 0.09);
      --text: #0f172a;
      --muted: #64748b;
      --primary-soft: rgba(99, 102, 241, 0.12);
      --shadow: 0 14px 40px rgba(15, 23, 42, 0.08);
      --mesh: radial-gradient(circle at 12% 8%, rgba(99, 102, 241, 0.14), transparent 38%),
              radial-gradient(circle at 88% 18%, rgba(14, 165, 233, 0.12), transparent 36%);
    }
    * { box-sizing: border-box; font-family: var(--font); }
    html, body { margin: 0; min-height: 100vh; color: var(--text); background: var(--mesh), var(--bg); background-attachment: fixed; }
    button, input, select { font-family: inherit; font-size: 14px; }
    .hidden { display: none !important; }

    /* Auth screen */
    .auth-shell { min-height: 100vh; display: grid; place-items: center; padding: 20px; position: relative; }
    .auth-lang { position: fixed; top: 16px; inset-inline-end: 16px; }
    .auth-card {
      width: 100%; max-width: 410px; padding: 28px 24px;
      background: var(--surface); backdrop-filter: blur(20px);
      border: 1px solid var(--border); border-radius: 26px; box-shadow: var(--shadow);
      text-align: center;
    }
    .logo-badge {
      width: 56px; height: 56px; margin: 0 auto 14px; border-radius: 18px;
      background: linear-gradient(135deg, #6366f1, #8b5cf6);
      display: grid; place-items: center; color: #fff; box-shadow: 0 10px 28px rgba(99, 102, 241, 0.45);
    }
    .auth-card h1 { margin: 0 0 6px; font-size: 22px; font-weight: 800; }
    .auth-card p { margin: 0 0 20px; font-size: 13px; color: var(--muted); line-height: 1.7; }
    .auth-error { margin-top: 10px; padding: 9px 12px; border-radius: 12px; background: var(--danger-soft); color: var(--danger); font-size: 12.5px; }
    .link-btn { background: none; border: none; color: var(--muted); font-size: 12.5px; cursor: pointer; padding: 8px; text-decoration: underline; text-underline-offset: 4px; }
    .link-btn:hover { color: var(--text); }
    .hint-box { text-align: start; margin: 0 0 16px; padding: 12px 14px; border-radius: 14px; background: var(--primary-soft); border: 1px solid rgba(99,102,241,0.22); font-size: 12.5px; line-height: 1.75; color: var(--text); }

    /* App Shell */
    .shell { max-width: 1120px; margin: 0 auto; padding: 20px 16px 40px; display: grid; grid-template-columns: 270px 1fr; gap: 18px; align-items: start; }
    @media (max-width: 820px) {
      .shell { grid-template-columns: 1fr; padding: 12px 12px 80px; gap: 12px; }
      .sidebar { position: static !important; }
    }
    .card {
      background: var(--surface); backdrop-filter: blur(18px);
      border: 1px solid var(--border); border-radius: 22px; padding: 16px; box-shadow: var(--shadow);
    }
    .sidebar { position: sticky; top: 20px; display: flex; flex-direction: column; gap: 14px; }
    .brand { display: flex; align-items: center; gap: 11px; }
    .brand .logo-sm {
      width: 38px; height: 38px; border-radius: 12px; flex-shrink: 0;
      background: linear-gradient(135deg, #6366f1, #8b5cf6);
      display: grid; place-items: center; color: #fff;
    }
    .brand-title { font-size: 17px; font-weight: 800; line-height: 1.2; }
    .brand-sub { font-size: 11.5px; color: var(--muted); display: flex; align-items: center; gap: 5px; }
    .live-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--success); display: inline-block; }

    .stats { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; }
    .stat { background: var(--surface-hover); border: 1px solid var(--border); border-radius: 14px; padding: 10px 6px; text-align: center; }
    .stat b { display: block; font-size: 18px; font-weight: 800; color: var(--primary); }
    .stat span { font-size: 11px; color: var(--muted); }

    .cat-list { display: flex; flex-direction: column; gap: 4px; }
    @media (max-width: 820px) {
      .cat-list { flex-direction: row; overflow-x: auto; padding-bottom: 4px; scrollbar-width: none; }
      .cat-list::-webkit-scrollbar { display: none; }
      .cat-item { white-space: nowrap; flex-shrink: 0; width: auto; }
    }
    .cat-item {
      display: flex; align-items: center; gap: 9px; padding: 9px 12px; border-radius: 12px;
      border: 1px solid transparent; background: transparent; color: var(--text); cursor: pointer;
      transition: background 0.15s, border-color 0.15s; text-align: start; width: 100%;
    }
    .cat-item:hover { background: var(--surface-hover); }
    .cat-item.active { background: var(--primary-soft); border-color: rgba(99,102,241,0.32); font-weight: 700; }
    .cat-dot { width: 10px; height: 10px; border-radius: 50%; flex-shrink: 0; }
    .cat-count { margin-inline-start: auto; font-size: 11.5px; color: var(--muted); padding: 1px 7px; border-radius: 999px; background: var(--surface-hover); }

    .side-actions { display: flex; flex-direction: column; gap: 6px; border-top: 1px solid var(--border); padding-top: 12px; }
    @media (max-width: 820px) {
      .side-actions { flex-direction: row; flex-wrap: wrap; }
      .side-actions .btn-ghost { flex: 1; }
    }

    /* Controls */
    .input {
      width: 100%; padding: 11px 14px; border-radius: 13px; border: 1px solid var(--border);
      background: var(--surface-hover); color: var(--text); outline: none; transition: border-color 0.15s;
    }
    .input:focus { border-color: var(--primary); }
    select.input { cursor: pointer; width: auto; min-width: 140px; }
    select.input option { background: var(--surface-solid); color: var(--text); }

    .btn-primary {
      display: inline-flex; align-items: center; justify-content: center; gap: 7px;
      padding: 11px 18px; border-radius: 13px; border: none; background: var(--primary);
      color: #fff; font-weight: 700; cursor: pointer; transition: background 0.15s, transform 0.1s;
      white-space: nowrap;
    }
    .btn-primary:hover { background: var(--primary-hover); }
    .btn-primary:active { transform: scale(0.98); }
    .btn-primary:disabled { opacity: 0.6; cursor: not-allowed; }
    .btn-ghost {
      display: inline-flex; align-items: center; justify-content: center; gap: 7px;
      padding: 9px 12px; border-radius: 12px; border: 1px solid var(--border);
      background: var(--surface-hover); color: var(--text); font-weight: 500; cursor: pointer;
      white-space: nowrap;
    }
    .btn-ghost:hover { border-color: rgba(99,102,241,0.4); }
    .icon-btn {
      width: 32px; height: 32px; border-radius: 10px; border: none; background: transparent;
      color: var(--muted); display: grid; place-items: center; cursor: pointer; flex-shrink: 0;
    }
    .icon-btn:hover { background: var(--surface-hover); color: var(--text); }
    .icon-btn.danger:hover { background: var(--danger-soft); color: var(--danger); }

    /* Main column */
    .main { display: flex; flex-direction: column; gap: 14px; }
    .add-row { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
    .add-row .input.grow { flex: 1; min-width: 180px; }
    .toolbar { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
    .search-wrap { position: relative; flex: 1; min-width: 180px; }
    .search-wrap .input { padding-inline-start: 36px; }
    .search-icon { position: absolute; inset-inline-start: 12px; top: 50%; transform: translateY(-50%); color: var(--muted); pointer-events: none; }
    .seg { display: inline-flex; background: var(--surface-hover); border: 1px solid var(--border); border-radius: 12px; padding: 3px; }
    .seg button { border: none; background: transparent; color: var(--muted); padding: 6px 12px; border-radius: 9px; font-size: 12.5px; font-weight: 600; cursor: pointer; }
    .seg button.active { background: var(--primary); color: #fff; }

    /* Tasks */
    .list-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
    .list-title { font-size: 15px; font-weight: 700; margin: 0; }
    .muted { color: var(--muted); font-size: 12px; }
    .task-card {
      border: 1px solid var(--border); background: var(--surface-hover); border-radius: 16px;
      padding: 12px 13px; margin-top: 9px; transition: border-color 0.15s, background 0.15s;
    }
    .task-card:hover { border-color: rgba(99,102,241,0.3); }
    .task-top { display: flex; align-items: flex-start; gap: 11px; }
    .check {
      appearance: none; -webkit-appearance: none; width: 21px; height: 21px; margin-top: 1px;
      border-radius: 7px; border: 2px solid var(--muted); background: transparent; cursor: pointer;
      display: grid; place-items: center; flex-shrink: 0; transition: all 0.15s;
    }
    .check:checked { background: var(--primary); border-color: var(--primary); }
    .check:checked::after { content: "✓"; color: #fff; font-size: 13px; font-weight: 800; line-height: 1; }
    .task-body { flex: 1; min-width: 0; }
    .task-title { font-size: 14.5px; font-weight: 600; word-break: break-word; line-height: 1.5; }
    .task-card.done .task-title { text-decoration: line-through; color: var(--muted); }
    .task-desc { font-size: 12.5px; color: var(--muted); margin-top: 3px; white-space: pre-wrap; word-break: break-word; }
    .meta { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin-top: 7px; }
    .pill {
      display: inline-flex; align-items: center; gap: 5px; font-size: 11px; font-weight: 600;
      padding: 2px 8px; border-radius: 999px; background: var(--surface); border: 1px solid var(--border); color: var(--muted);
    }
    .pill.sub-toggle { cursor: pointer; }
    .pill.sub-toggle:hover { border-color: var(--primary); color: var(--text); }
    .task-actions { display: flex; align-items: center; gap: 2px; }

    /* Subtasks */
    .subtasks { margin-top: 10px; padding-top: 10px; border-top: 1px dashed var(--border); padding-inline-start: 32px; display: flex; flex-direction: column; gap: 6px; }
    .sub-row { display: flex; align-items: center; gap: 8px; font-size: 13px; }
    .sub-row .check { width: 17px; height: 17px; border-radius: 6px; }
    .sub-row.done span { text-decoration: line-through; color: var(--muted); }
    .sub-add { display: flex; gap: 6px; margin-top: 4px; }
    .sub-add .input { padding: 7px 10px; font-size: 12.5px; border-radius: 10px; }

    .empty { text-align: center; padding: 36px 16px; color: var(--muted); font-size: 13.5px; }

    /* Modal & Toast */
    .modal-bg { position: fixed; inset: 0; background: rgba(2,6,23,0.65); backdrop-filter: blur(6px); display: grid; place-items: center; padding: 16px; z-index: 50; }
    .modal { width: 100%; max-width: 400px; background: var(--surface-solid); border: 1px solid var(--border); border-radius: 22px; padding: 20px; box-shadow: var(--shadow); }
    .modal h3 { margin: 0 0 8px; font-size: 17px; }
    .modal p { margin: 0 0 14px; font-size: 13px; color: var(--muted); line-height: 1.65; }
    .modal-actions { display: flex; gap: 8px; justify-content: flex-end; margin-top: 14px; }
    .toast {
      position: fixed; bottom: 20px; left: 50%; transform: translateX(-50%); z-index: 60;
      background: #1e293b; color: #f8fafc; border: 1px solid rgba(255,255,255,0.14);
      border-radius: 14px; padding: 10px 14px; display: flex; align-items: center; gap: 12px;
      font-size: 13px; box-shadow: 0 12px 32px rgba(0,0,0,0.45);
    }
    .toast button { background: none; border: none; color: #818cf8; font-weight: 700; cursor: pointer; padding: 2px 6px; }
    .pw-banner {
      display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap;
      padding: 11px 14px; border-radius: 16px; background: var(--primary-soft); border: 1px solid rgba(99,102,241,0.3); font-size: 12.5px;
    }
  </style>
</head>
<body>
  <!-- AUTH VIEW -->
  <div id="authView" class="auth-shell">
    <button id="authLangBtn" class="btn-ghost auth-lang">FA</button>
    <div class="auth-card">
      <div class="logo-badge">
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><path d="M9 11l3 3L22 4"/><path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11"/></svg>
      </div>
      <h1 id="authTitle">My Tasks</h1>
      <p id="authSubtitle">Sign in to view and manage your tasks</p>

      <div id="pwLoginArea">
        <input id="pwInput" type="password" class="input" placeholder="Web password..." autocomplete="current-password" style="margin-bottom:10px;text-align:center;" />
        <button id="pwLoginBtn" class="btn-primary" style="width:100%;">Sign In</button>
      </div>

      <div id="noPwHint" class="hint-box hidden"></div>
      <div id="authError" class="auth-error hidden"></div>

      <div style="margin-top:14px;">
        <button id="toggleTokenBtn" class="link-btn">Sign in with API Token</button>
      </div>
      <div id="tokenLoginArea" class="hidden" style="margin-top:8px;">
        <input id="tokenInput" type="password" class="input" placeholder="Paste Worker API Token..." style="margin-bottom:8px;" />
        <button id="saveTokenBtn" class="btn-ghost" style="width:100%;">Sign In with Token</button>
      </div>
    </div>
  </div>

  <!-- APP VIEW -->
  <div id="appView" class="shell hidden">
    <aside class="sidebar">
      <div class="card">
        <div class="brand">
          <div class="logo-sm">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><path d="M9 11l3 3L22 4"/><path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11"/></svg>
          </div>
          <div>
            <div class="brand-title" id="brandTitle">My Tasks</div>
            <div class="brand-sub"><span class="live-dot"></span><span id="syncStatus">Ready</span></div>
          </div>
        </div>

        <div class="stats" style="margin-top:14px;">
          <div class="stat"><b id="statActive">0</b><span id="statActiveLbl">Active</span></div>
          <div class="stat"><b id="statDone">0</b><span id="statDoneLbl">Done</span></div>
          <div class="stat"><b id="statTotal">0</b><span id="statTotalLbl">Total</span></div>
        </div>

        <div style="margin-top:14px;">
          <div class="muted" id="categoriesLbl" style="margin-bottom:6px;padding:0 4px;">Categories</div>
          <div id="catList" class="cat-list"></div>
        </div>

        <div class="side-actions" style="margin-top:12px;">
          <button id="setPwOpenBtn" class="btn-ghost">Web Password</button>
          <button id="langBtn" class="btn-ghost">FA</button>
          <button id="themeBtn" class="btn-ghost">Light Mode</button>
          <button id="logoutBtn" class="btn-ghost" style="color:var(--danger);">Sign Out</button>
        </div>
      </div>
    </aside>

    <main class="main">
      <div id="setPwBanner" class="pw-banner hidden">
        <span id="pwBannerText">Set a short password so you can sign in on any computer without copying the long token.</span>
        <button id="bannerSetPwBtn" class="btn-primary" style="padding:7px 14px;font-size:12.5px;">Set Password</button>
      </div>

      <div class="card">
        <div class="add-row">
          <input id="taskTitle" class="input grow" placeholder="Add a new task and press Enter..." />
          <select id="catSelect" class="input"></select>
          <button id="addBtn" class="btn-primary">Add</button>
        </div>
      </div>

      <div class="card">
        <div class="toolbar" style="margin-bottom:12px;">
          <div class="search-wrap">
            <span class="search-icon">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"/><path d="M21 21l-4.3-4.3"/></svg>
            </span>
            <input id="searchInput" class="input" placeholder="Search tasks..." />
          </div>
          <div class="seg" id="statusSeg">
            <button data-filter="active" class="active">Active</button>
            <button data-filter="done">Done</button>
            <button data-filter="all">All</button>
          </div>
          <button id="refreshBtn" class="btn-ghost">Refresh</button>
        </div>

        <div class="list-header">
          <h2 class="list-title" id="listTitle">All Categories</h2>
          <span class="muted" id="listCount"></span>
        </div>
        <div id="taskList"></div>
      </div>
    </main>
  </div>

  <!-- Password Modal -->
  <div id="pwModal" class="modal-bg hidden">
    <div class="modal">
      <h3 id="pwModalTitle">Set Web Password</h3>
      <p id="pwModalDesc">Use this short password to sign in from any laptop or browser. Your mobile app connection stays unchanged.</p>
      <input id="newPwInput" type="password" class="input" placeholder="At least 4 characters" />
      <div id="pwModalError" class="auth-error hidden"></div>
      <div class="modal-actions">
        <button id="pwCancelBtn" class="btn-ghost">Cancel</button>
        <button id="pwSaveBtn" class="btn-primary">Save</button>
      </div>
    </div>
  </div>

  <!-- Edit Task Modal -->
  <div id="editModal" class="modal-bg hidden">
    <div class="modal">
      <h3 id="editModalTitle">Edit Task</h3>
      <input id="editTitleInput" class="input" placeholder="Task title" style="margin-bottom:10px;" />
      <select id="editCatSelect" class="input" style="width:100%;"></select>
      <div class="modal-actions">
        <button id="editCancelBtn" class="btn-ghost">Cancel</button>
        <button id="editSaveBtn" class="btn-primary">Save</button>
      </div>
    </div>
  </div>

  <!-- Undo Toast -->
  <div id="toast" class="toast hidden">
    <span id="toastMsg"></span>
    <button id="toastUndoBtn" class="hidden">Undo</button>
  </div>

<script>
const LS_TOKEN = "mytasks_sync_token";
const LS_THEME = "mytasks_theme";
const LS_LANG = "mytasks_lang";
const I18N = {
  en: {
    dir: "ltr",
    appTitle: "My Tasks",
    authSubtitlePw: "Enter your web password to continue",
    authSubtitleInit: "Sign in to your workspace",
    pwPlaceholder: "Web password...",
    signIn: "Sign In",
    noPwHintHtml: "No web password is set yet.<br/><b>Easiest way:</b> Tap <b>Open Web UI</b> in the My Tasks app on your phone, then click <b>Web Password</b>.",
    toggleToken: "Sign in with API Token",
    tokenPlaceholder: "Paste Worker API Token...",
    tokenLoginBtn: "Sign In with Token",
    sessionExpired: "Session expired. Please sign in again.",
    ready: "Ready",
    syncing: "Syncing...",
    syncedSuffix: "open",
    active: "Active",
    done: "Done",
    all: "All",
    total: "Total",
    categories: "Categories",
    allCats: "All Categories",
    uncategorized: "Uncategorized",
    webPasswordBtn: "Web Password",
    langToggle: "فارسی",
    lightMode: "Light Mode",
    darkMode: "Dark Mode",
    signOut: "Sign Out",
    pwBanner: "Set a short password to sign in on any computer without copying the long token.",
    setPassword: "Set Password",
    addPlaceholder: "Add a new task and press Enter...",
    addBtn: "Add",
    searchPlaceholder: "Search tasks...",
    refreshBtn: "Refresh",
    itemsSuffix: "items",
    empty: "No tasks found here.",
    subtaskAddLabel: "+ Subtask",
    subtaskCountPrefix: "Subtasks",
    subtaskPlaceholder: "New subtask...",
    subtaskAddBtn: "+ Add",
    editTitle: "Edit Task",
    editPlaceholder: "Task title",
    cancel: "Cancel",
    save: "Save",
    pwModalTitle: "Set Web Password",
    pwModalDesc: "Use this short password to sign in from any laptop or browser. Your mobile app connection stays unchanged.",
    pwModalPlaceholder: "At least 4 characters",
    pwTooShort: "Password must be at least 4 characters",
    pwSaved: "Web password saved",
    taskDeleted: "Task deleted",
    taskRestored: "Task restored",
    taskAdded: "Task added",
    saved: "Saved",
    refreshed: "Refreshed",
    undo: "Undo",
    wrongPw: "Incorrect password",
    netErr: "Connection error",
    editAria: "Edit",
    deleteAria: "Delete",
    delSubAria: "Delete subtask",
  },
  fa: {
    dir: "rtl",
    appTitle: "کارهای من",
    authSubtitlePw: "رمز ساده وب را وارد کنید تا وارد شوید",
    authSubtitleInit: "ورود اولیه به پنل وب",
    pwPlaceholder: "رمز ساده وب...",
    signIn: "ورود",
    noPwHintHtml: "هنوز رمز ساده برای مرورگر کامپیوتر تنظیم نشده است.<br/><b>ساده‌ترین راه:</b> داخل اپ اندروید روی <b>«باز کردن وب»</b> بزنید، سپس دکمه <b>«رمز ورود وب»</b> را فشار دهید.",
    toggleToken: "ورود دستی با توکن API",
    tokenPlaceholder: "توکن Worker را بچسبانید...",
    tokenLoginBtn: "ورود با توکن",
    sessionExpired: "نشست شما منقضی شده است؛ دوباره وارد شوید.",
    ready: "آماده",
    syncing: "در حال همگام‌سازی...",
    syncedSuffix: "کار باز",
    active: "باز",
    done: "انجام‌شده",
    all: "همه",
    total: "کل",
    categories: "دسته‌بندی‌ها",
    allCats: "همه دسته‌ها",
    uncategorized: "دسته‌بندی نشده",
    webPasswordBtn: "رمز ورود وب",
    langToggle: "English",
    lightMode: "حالت روشن",
    darkMode: "حالت تاریک",
    signOut: "خروج",
    pwBanner: "برای اینکه روی لپ‌تاپ/کامپیوتر بدون توکن بلند وارد شوید، یک رمز کوتاه تنظیم کنید.",
    setPassword: "تنظیم رمز",
    addPlaceholder: "کار جدید بنویسید و Enter بزنید...",
    addBtn: "افزودن",
    searchPlaceholder: "جستجو در کارها...",
    refreshBtn: "بروزرسانی",
    itemsSuffix: "مورد",
    empty: "کاری در این بخش پیدا نشد.",
    subtaskAddLabel: "+ زیرتسک",
    subtaskCountPrefix: "زیرتسک",
    subtaskPlaceholder: "زیرتسک جدید...",
    subtaskAddBtn: "+ افزودن",
    editTitle: "ویرایش کار",
    editPlaceholder: "عنوان کار",
    cancel: "انصراف",
    save: "ذخیره",
    pwModalTitle: "تنظیم رمز ساده ورود وب",
    pwModalDesc: "این رمز فقط برای ورود سریع به نسخه وب روی کامپیوتر و مرورگرهای دیگر استفاده می‌شود و اتصال اپ موبایل را تغییر نمی‌دهد.",
    pwModalPlaceholder: "حداقل ۴ کاراکتر",
    pwTooShort: "رمز باید حداقل ۴ کاراکتر باشد",
    pwSaved: "رمز ورود وب ذخیره شد",
    taskDeleted: "کار حذف شد",
    taskRestored: "کار بازگردانده شد",
    taskAdded: "اضافه شد",
    saved: "ذخیره شد",
    refreshed: "بروزرسانی شد",
    undo: "بازگردانی",
    wrongPw: "رمز اشتباه است",
    netErr: "خطای ارتباط با سرور",
    editAria: "ویرایش",
    deleteAria: "حذف",
    delSubAria: "حذف زیرتسک",
  },
};

const $ = (id) => document.getElementById(id);
const state = {
  lang: "en",
  hasPasswordOnServer: false,
  categories: [],
  tasks: [],
  subtasks: [],
  selectedCat: "all",
  filter: "active",
  search: "",
  expanded: new Set(),
  hasWebPassword: true,
  editingTaskId: null,
};
let toastTimer = null;
let undoHandler = null;

function tr(key) { return (I18N[state.lang] && I18N[state.lang][key]) || I18N.en[key] || key; }
function fmtNum(n) {
  const s = String(n);
  return state.lang === "fa" ? s.replace(/\\d/g, (d) => "۰۱۲۳۴۵۶۷۸۹"[d]) : s;
}
function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, (m) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[m]));
}
function formatDate(ts) {
  if (!ts) return "";
  try {
    if (state.lang === "fa") {
      return new Intl.DateTimeFormat("fa-IR-u-ca-persian", { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" }).format(new Date(ts));
    }
    return new Intl.DateTimeFormat("en-US", { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" }).format(new Date(ts));
  } catch (_) {
    return new Date(ts).toLocaleDateString();
  }
}
function getToken() { return localStorage.getItem(LS_TOKEN) || ""; }
function setToken(t) { if (t) localStorage.setItem(LS_TOKEN, t); else localStorage.removeItem(LS_TOKEN); }
function setStatus(t) { $("syncStatus").textContent = t; }

function showToast(msg, onUndo) {
  $("toastMsg").textContent = msg;
  undoHandler = onUndo || null;
  $("toastUndoBtn").textContent = tr("undo");
  $("toastUndoBtn").classList.toggle("hidden", !undoHandler);
  $("toast").classList.remove("hidden");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $("toast").classList.add("hidden"), onUndo ? 5500 : 2800);
}
$("toastUndoBtn").onclick = () => {
  $("toast").classList.add("hidden");
  if (undoHandler) { const fn = undoHandler; undoHandler = null; fn(); }
};

function applyLang(lang) {
  state.lang = lang === "fa" ? "fa" : "en";
  localStorage.setItem(LS_LANG, state.lang);
  document.documentElement.setAttribute("lang", state.lang);
  document.documentElement.setAttribute("dir", tr("dir"));
  document.title = tr("appTitle");

  $("authTitle").textContent = tr("appTitle");
  $("brandTitle").textContent = tr("appTitle");
  $("authSubtitle").textContent = state.hasPasswordOnServer ? tr("authSubtitlePw") : tr("authSubtitleInit");
  $("pwInput").placeholder = tr("pwPlaceholder");
  $("pwLoginBtn").textContent = tr("signIn");
  $("noPwHint").innerHTML = tr("noPwHintHtml");
  $("toggleTokenBtn").textContent = tr("toggleToken");
  $("tokenInput").placeholder = tr("tokenPlaceholder");
  $("saveTokenBtn").textContent = tr("tokenLoginBtn");

  $("statActiveLbl").textContent = tr("active");
  $("statDoneLbl").textContent = tr("done");
  $("statTotalLbl").textContent = tr("total");
  $("categoriesLbl").textContent = tr("categories");
  $("setPwOpenBtn").textContent = tr("webPasswordBtn");
  $("langBtn").textContent = tr("langToggle");
  $("authLangBtn").textContent = tr("langToggle");
  $("logoutBtn").textContent = tr("signOut");

  $("pwBannerText").textContent = tr("pwBanner");
  $("bannerSetPwBtn").textContent = tr("setPassword");
  $("taskTitle").placeholder = tr("addPlaceholder");
  $("addBtn").textContent = tr("addBtn");
  $("searchInput").placeholder = tr("searchPlaceholder");
  $("refreshBtn").textContent = tr("refreshBtn");

  $("statusSeg").querySelector('[data-filter="active"]').textContent = tr("active");
  $("statusSeg").querySelector('[data-filter="done"]').textContent = tr("done");
  $("statusSeg").querySelector('[data-filter="all"]').textContent = tr("all");

  $("pwModalTitle").textContent = tr("pwModalTitle");
  $("pwModalDesc").textContent = tr("pwModalDesc");
  $("newPwInput").placeholder = tr("pwModalPlaceholder");
  $("pwCancelBtn").textContent = tr("cancel");
  $("pwSaveBtn").textContent = tr("save");

  $("editModalTitle").textContent = tr("editTitle");
  $("editTitleInput").placeholder = tr("editPlaceholder");
  $("editCancelBtn").textContent = tr("cancel");
  $("editSaveBtn").textContent = tr("save");

  applyTheme(localStorage.getItem(LS_THEME) || "dark");
  if (!$("appView").classList.contains("hidden")) {
    render();
    setStatus(fmtNum(state.tasks.filter((t) => !t.isCompleted).length) + " " + tr("syncedSuffix"));
  }
}

function applyTheme(t) {
  document.documentElement.setAttribute("data-theme", t);
  localStorage.setItem(LS_THEME, t);
  $("themeBtn").textContent = t === "dark" ? tr("lightMode") : tr("darkMode");
}
$("themeBtn").onclick = () => applyTheme(document.documentElement.getAttribute("data-theme") === "dark" ? "light" : "dark");
$("langBtn").onclick = () => applyLang(state.lang === "en" ? "fa" : "en");
$("authLangBtn").onclick = () => applyLang(state.lang === "en" ? "fa" : "en");

async function api(path, opts = {}) {
  const res = await fetch(path, {
    ...opts,
    headers: { "Content-Type": "application/json", Authorization: "Bearer " + getToken(), ...(opts.headers || {}) },
  });
  if (res.status === 401) {
    showAuthView(tr("sessionExpired"));
    throw new Error("Unauthorized");
  }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || tr("netErr"));
  return data;
}

async function checkAuthStatus() {
  try {
    const r = await fetch("/api/auth/status").then((x) => x.json());
    state.hasPasswordOnServer = Boolean(r.hasPassword);
    $("pwLoginArea").classList.toggle("hidden", !state.hasPasswordOnServer);
    $("noPwHint").classList.toggle("hidden", state.hasPasswordOnServer);
    $("tokenLoginArea").classList.toggle("hidden", state.hasPasswordOnServer);
    $("authSubtitle").textContent = state.hasPasswordOnServer ? tr("authSubtitlePw") : tr("authSubtitleInit");
  } catch (_) {}
}

function showAuthView(errMsg) {
  $("appView").classList.add("hidden");
  $("authView").classList.remove("hidden");
  if (errMsg) {
    $("authError").textContent = errMsg;
    $("authError").classList.remove("hidden");
  } else {
    $("authError").classList.add("hidden");
  }
  checkAuthStatus();
}

async function loadAll() {
  setStatus(tr("syncing"));
  const [data, info] = await Promise.all([
    api("/api/sync?since=0"),
    api("/api/info").catch(() => null),
  ]);
  state.categories = (data.categories || []).filter((c) => !c.deletedAt);
  state.tasks = (data.tasks || []).filter((t) => !t.deletedAt);
  state.subtasks = (data.subtasks || []).filter((s) => !s.deletedAt);
  if (info && typeof info.hasWebPassword === "boolean") {
    state.hasWebPassword = info.hasWebPassword;
    $("setPwBanner").classList.toggle("hidden", state.hasWebPassword);
  }
  render();
  setStatus(fmtNum(state.tasks.filter((t) => !t.isCompleted).length) + " " + tr("syncedSuffix"));
}

function render() {
  const activeCount = state.tasks.filter((t) => !t.isCompleted).length;
  const doneCount = state.tasks.filter((t) => t.isCompleted).length;
  $("statActive").textContent = fmtNum(activeCount);
  $("statDone").textContent = fmtNum(doneCount);
  $("statTotal").textContent = fmtNum(state.tasks.length);

  const catOpts = '<option value="uncategorized">' + escapeHtml(tr("uncategorized")) + '</option>' +
    state.categories.map((c) => '<option value="' + escapeHtml(c.syncId) + '">' + escapeHtml(c.name) + '</option>').join("");
  const prevCat = $("catSelect").value;
  $("catSelect").innerHTML = catOpts;
  if (prevCat) $("catSelect").value = prevCat;
  $("editCatSelect").innerHTML = catOpts;

  const countByCat = {};
  for (const t of state.tasks) {
    if (!t.isCompleted) countByCat[t.categorySyncId] = (countByCat[t.categorySyncId] || 0) + 1;
  }
  const catButtons = [
    { id: "all", name: tr("allCats"), color: "#6366f1", count: activeCount },
    ...state.categories.map((c) => ({ id: c.syncId, name: c.name, color: c.colorHex || "#6366f1", count: countByCat[c.syncId] || 0 })),
    { id: "uncategorized", name: tr("uncategorized"), color: "#64748b", count: countByCat["uncategorized"] || 0 },
  ];
  $("catList").innerHTML = catButtons.map((c) =>
    '<button class="cat-item ' + (state.selectedCat === c.id ? "active" : "") + '" data-cat="' + escapeHtml(c.id) + '">' +
      '<span class="cat-dot" style="background:' + escapeHtml(c.color) + '"></span>' +
      '<span>' + escapeHtml(c.name) + '</span>' +
      '<span class="cat-count">' + fmtNum(c.count) + '</span>' +
    '</button>'
  ).join("");
  $("catList").querySelectorAll("[data-cat]").forEach((el) => {
    el.onclick = () => { state.selectedCat = el.getAttribute("data-cat"); render(); };
  });

  const activeCatObj = catButtons.find((c) => c.id === state.selectedCat);
  $("listTitle").textContent = activeCatObj ? activeCatObj.name : tr("allCats");

  const q = state.search.trim().toLowerCase();
  const catMap = Object.fromEntries(state.categories.map((c) => [c.syncId, c]));
  const subsByTask = {};
  for (const s of state.subtasks) {
    (subsByTask[s.taskSyncId] ||= []).push(s);
  }

  let items = state.tasks.filter((t) => {
    if (state.selectedCat !== "all" && t.categorySyncId !== state.selectedCat) return false;
    if (state.filter === "active" && t.isCompleted) return false;
    if (state.filter === "done" && !t.isCompleted) return false;
    if (q) {
      const hay = (t.title + " " + (t.description || "")).toLowerCase();
      if (!hay.includes(q)) return false;
    }
    return true;
  });

  items = items.slice().sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
  $("listCount").textContent = fmtNum(items.length) + " " + tr("itemsSuffix");

  const list = $("taskList");
  if (!items.length) {
    list.innerHTML = '<div class="empty">' + escapeHtml(tr("empty")) + '</div>';
    return;
  }

  list.innerHTML = items.map((t) => {
    const c = catMap[t.categorySyncId];
    const catName = c ? c.name : tr("uncategorized");
    const catColor = c ? c.colorHex : "#64748b";
    const subs = subsByTask[t.syncId] || [];
    const subDone = subs.filter((s) => s.isCompleted).length;
    const isExp = state.expanded.has(t.syncId);
    const sid = escapeHtml(t.syncId);

    const subHtml = isExp ? (
      '<div class="subtasks">' +
        subs.map((s) =>
          '<div class="sub-row ' + (s.isCompleted ? "done" : "") + '">' +
            '<input type="checkbox" class="check" ' + (s.isCompleted ? "checked" : "") + ' data-sub-toggle="' + escapeHtml(s.syncId) + '" />' +
            '<span style="flex:1">' + escapeHtml(s.title) + '</span>' +
            '<button class="icon-btn danger" data-sub-del="' + escapeHtml(s.syncId) + '" title="' + escapeHtml(tr("delSubAria")) + '">×</button>' +
          '</div>'
        ).join("") +
        '<div class="sub-add">' +
          '<input class="input" style="flex:1" placeholder="' + escapeHtml(tr("subtaskPlaceholder")) + '" data-sub-input="' + sid + '" />' +
          '<button class="btn-ghost" data-sub-add="' + sid + '" style="padding:6px 10px;font-size:12px;">' + escapeHtml(tr("subtaskAddBtn")) + '</button>' +
        '</div>' +
      '</div>'
    ) : "";

    return (
      '<div class="task-card ' + (t.isCompleted ? "done" : "") + '">' +
        '<div class="task-top">' +
          '<input type="checkbox" class="check" ' + (t.isCompleted ? "checked" : "") + ' data-toggle="' + sid + '" />' +
          '<div class="task-body">' +
            '<div class="task-title">' + escapeHtml(t.title) + '</div>' +
            (t.description ? '<div class="task-desc">' + escapeHtml(t.description) + '</div>' : '') +
            '<div class="meta">' +
              '<span class="pill"><span class="cat-dot" style="width:7px;height:7px;background:' + escapeHtml(catColor) + '"></span>' + escapeHtml(catName) + '</span>' +
              (t.reminderTime ? '<span class="pill">' + escapeHtml(formatDate(t.reminderTime)) + '</span>' : '') +
              '<span class="pill sub-toggle" data-expand="' + sid + '">' +
                (subs.length ? (escapeHtml(tr("subtaskCountPrefix")) + ' ' + fmtNum(subDone) + '/' + fmtNum(subs.length)) : escapeHtml(tr("subtaskAddLabel"))) +
              '</span>' +
            '</div>' +
          '</div>' +
          '<div class="task-actions">' +
            '<button class="icon-btn" data-edit="' + sid + '" title="' + escapeHtml(tr("editAria")) + '">✎</button>' +
            '<button class="icon-btn danger" data-del="' + sid + '" title="' + escapeHtml(tr("deleteAria")) + '">×</button>' +
          '</div>' +
        '</div>' +
        subHtml +
      '</div>'
    );
  }).join("");

  list.querySelectorAll("[data-toggle]").forEach((el) => el.onchange = () => toggleTask(el.getAttribute("data-toggle")));
  list.querySelectorAll("[data-del]").forEach((el) => el.onclick = () => deleteTask(el.getAttribute("data-del")));
  list.querySelectorAll("[data-edit]").forEach((el) => el.onclick = () => openEditModal(el.getAttribute("data-edit")));
  list.querySelectorAll("[data-expand]").forEach((el) => el.onclick = () => {
    const id = el.getAttribute("data-expand");
    if (state.expanded.has(id)) state.expanded.delete(id); else state.expanded.add(id);
    render();
  });
  list.querySelectorAll("[data-sub-toggle]").forEach((el) => el.onchange = () => toggleSubtask(el.getAttribute("data-sub-toggle")));
  list.querySelectorAll("[data-sub-del]").forEach((el) => el.onclick = () => deleteSubtask(el.getAttribute("data-sub-del")));
  list.querySelectorAll("[data-sub-add]").forEach((el) => el.onclick = () => addSubtask(el.getAttribute("data-sub-add")));
  list.querySelectorAll("[data-sub-input]").forEach((el) => el.onkeydown = (e) => {
    if (e.key === "Enter") addSubtask(el.getAttribute("data-sub-input"));
  });
}

async function toggleTask(id) {
  const t = state.tasks.find((x) => x.syncId === id);
  if (!t) return;
  t.isCompleted = !t.isCompleted;
  t.updatedAt = Date.now();
  render();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ tasks: [t] }) });
  setStatus(fmtNum(state.tasks.filter((x) => !x.isCompleted).length) + " " + tr("syncedSuffix"));
}

async function deleteTask(id) {
  const idx = state.tasks.findIndex((x) => x.syncId === id);
  if (idx === -1) return;
  const t = state.tasks[idx];
  const snapshot = { ...t };
  const now = Date.now();
  t.deletedAt = now;
  t.updatedAt = now;
  state.tasks.splice(idx, 1);
  render();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ tasks: [t] }) });
  showToast(tr("taskDeleted"), async () => {
    const restored = { ...snapshot, deletedAt: null, updatedAt: Date.now() };
    state.tasks.push(restored);
    render();
    await api("/api/sync", { method: "POST", body: JSON.stringify({ tasks: [restored] }) });
    showToast(tr("taskRestored"));
  });
}

async function toggleSubtask(subId) {
  const s = state.subtasks.find((x) => x.syncId === subId);
  if (!s) return;
  s.isCompleted = !s.isCompleted;
  s.updatedAt = Date.now();
  render();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ subtasks: [s] }) });
}

async function addSubtask(taskId) {
  const inp = document.querySelector('[data-sub-input="' + CSS.escape(taskId) + '"]');
  const title = inp ? inp.value.trim() : "";
  if (!title) return;
  const now = Date.now();
  const s = { syncId: crypto.randomUUID(), taskSyncId: taskId, title, isCompleted: false, updatedAt: now, deletedAt: null };
  state.subtasks.push(s);
  render();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ subtasks: [s] }) });
}

async function deleteSubtask(subId) {
  const idx = state.subtasks.findIndex((x) => x.syncId === subId);
  if (idx === -1) return;
  const s = state.subtasks[idx];
  s.deletedAt = Date.now();
  s.updatedAt = s.deletedAt;
  state.subtasks.splice(idx, 1);
  render();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ subtasks: [s] }) });
}

function openEditModal(id) {
  const t = state.tasks.find((x) => x.syncId === id);
  if (!t) return;
  state.editingTaskId = id;
  $("editTitleInput").value = t.title;
  $("editCatSelect").value = t.categorySyncId || "uncategorized";
  $("editModal").classList.remove("hidden");
  $("editTitleInput").focus();
}
$("editCancelBtn").onclick = () => $("editModal").classList.add("hidden");
$("editSaveBtn").onclick = async () => {
  const t = state.tasks.find((x) => x.syncId === state.editingTaskId);
  const title = $("editTitleInput").value.trim();
  if (!t || !title) return;
  t.title = title;
  t.categorySyncId = $("editCatSelect").value;
  t.updatedAt = Date.now();
  $("editModal").classList.add("hidden");
  render();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ tasks: [t] }) });
  showToast(tr("saved"));
};

function openPwModal() {
  $("newPwInput").value = "";
  $("pwModalError").classList.add("hidden");
  $("pwModal").classList.remove("hidden");
  $("newPwInput").focus();
}
$("setPwOpenBtn").onclick = openPwModal;
$("bannerSetPwBtn").onclick = openPwModal;
$("pwCancelBtn").onclick = () => $("pwModal").classList.add("hidden");
$("pwSaveBtn").onclick = async () => {
  const pw = $("newPwInput").value;
  if (pw.length < 4) {
    $("pwModalError").textContent = tr("pwTooShort");
    $("pwModalError").classList.remove("hidden");
    return;
  }
  try {
    await api("/api/auth/set-password", { method: "POST", body: JSON.stringify({ password: pw }) });
    state.hasWebPassword = true;
    $("setPwBanner").classList.add("hidden");
    $("pwModal").classList.add("hidden");
    showToast(tr("pwSaved"));
  } catch (e) {
    $("pwModalError").textContent = e.message;
    $("pwModalError").classList.remove("hidden");
  }
};

$("addBtn").onclick = async () => {
  const title = $("taskTitle").value.trim();
  if (!title) return;
  const cat = $("catSelect").value || (state.selectedCat !== "all" ? state.selectedCat : "uncategorized");
  $("addBtn").disabled = true;
  try {
    await api("/api/tasks", { method: "POST", body: JSON.stringify({ title, categorySyncId: cat }) });
    $("taskTitle").value = "";
    await loadAll();
    showToast(tr("taskAdded"));
  } finally {
    $("addBtn").disabled = false;
  }
};
$("taskTitle").onkeydown = (e) => { if (e.key === "Enter") $("addBtn").click(); };
$("searchInput").oninput = (e) => { state.search = e.target.value; render(); };
$("statusSeg").querySelectorAll("button").forEach((b) => {
  b.onclick = () => {
    $("statusSeg").querySelectorAll("button").forEach((x) => x.classList.remove("active"));
    b.classList.add("active");
    state.filter = b.getAttribute("data-filter");
    render();
  };
});
$("refreshBtn").onclick = () => loadAll().then(() => showToast(tr("refreshed"))).catch(() => {});
$("toggleTokenBtn").onclick = () => $("tokenLoginArea").classList.toggle("hidden");

$("pwLoginBtn").onclick = async () => {
  const password = $("pwInput").value;
  if (!password) return;
  $("authError").classList.add("hidden");
  $("pwLoginBtn").disabled = true;
  try {
    const res = await fetch("/api/auth/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ password }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok || !data.token) throw new Error(data.error || tr("wrongPw"));
    setToken(data.token);
    $("pwInput").value = "";
    await startApp();
  } catch (e) {
    $("authError").textContent = e.message;
    $("authError").classList.remove("hidden");
  } finally {
    $("pwLoginBtn").disabled = false;
  }
};
$("pwInput").onkeydown = (e) => { if (e.key === "Enter") $("pwLoginBtn").click(); };

$("saveTokenBtn").onclick = async () => {
  const t = $("tokenInput").value.trim();
  if (!t) return;
  setToken(t);
  await startApp();
};

$("logoutBtn").onclick = async () => {
  try { await api("/api/auth/logout", { method: "POST" }); } catch (_) {}
  setToken("");
  showAuthView();
};

async function startApp() {
  $("authView").classList.add("hidden");
  $("appView").classList.remove("hidden");
  try {
    await loadAll();
  } catch (_) {}
}

function init() {
  const urlLang = new URLSearchParams(location.search).get("lang");
  const initialLang = (urlLang === "fa" || urlLang === "en") ? urlLang : (localStorage.getItem(LS_LANG) || "en");
  applyLang(initialLang);
  if (location.hash && location.hash.startsWith("#token=")) {
    try {
      const hashToken = decodeURIComponent(location.hash.slice(7)).trim();
      if (hashToken) {
        setToken(hashToken);
        history.replaceState(null, "", location.pathname + location.search);
      }
    } catch (_) {}
  }
  if (getToken()) startApp(); else showAuthView();
}
init();
</script>
</body>
</html>`;
