export interface Env {
  DB: D1Database;
  /** Single-user mode token (maps to user_id = "default", or X-User-Id header if provided). */
  API_TOKEN?: string;
  /** Multi-user mode JSON map: {"secret-token-1":"omid","secret-token-2":"wife"} */
  USER_TOKENS?: string;
  /** Optional Telegram bot token */
  TELEGRAM_BOT_TOKEN?: string;
  /** Optional single allowed Telegram chat ID (maps to DEFAULT_TELEGRAM_USER or "default") */
  ALLOWED_CHAT_ID?: string;
  /** Optional multi-user Telegram map: {"123456789":"omid","987654321":"wife"} */
  TELEGRAM_CHAT_USERS?: string;
}

interface SyncCategory {
  syncId: string;
  name: string;
  colorHex: string;
  isDefault: boolean;
  orderIndex: number;
  updatedAt: number;
  deletedAt: number | null;
}

interface SyncTask {
  syncId: string;
  title: string;
  description: string;
  categorySyncId: string;
  isCompleted: boolean;
  reminderTime: number | null;
  repeatType: string | null;
  createdAt: number;
  updatedAt: number;
  deletedAt: number | null;
}

interface SyncSubtask {
  syncId: string;
  taskSyncId: string;
  title: string;
  isCompleted: boolean;
  updatedAt: number;
  deletedAt: number | null;
}

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, X-User-Id",
};

function jsonResponse(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS_HEADERS },
  });
}

function sanitizeUserId(raw: string | null | undefined): string {
  const cleaned = (raw || "").trim().toLowerCase().replace(/[^a-z0-9_-]/g, "");
  return cleaned.slice(0, 64) || "default";
}

function resolveUserId(req: Request, env: Env): string | null {
  const auth = req.headers.get("Authorization") || "";
  if (!auth.startsWith("Bearer ")) return null;
  const token = auth.slice(7).trim();
  if (!token) return null;

  // 1) Multi-user token map (recommended: each user gets their own isolated token)
  if (env.USER_TOKENS) {
    try {
      const map = JSON.parse(env.USER_TOKENS) as Record<string, string>;
      if (Object.prototype.hasOwnProperty.call(map, token)) {
        return sanitizeUserId(map[token]);
      }
    } catch {
      // Ignore malformed USER_TOKENS JSON and fall through to API_TOKEN check
    }
  }

  // 2) Single-token mode (maps to "default", or X-User-Id header for trusted shared-token setups)
  if (env.API_TOKEN && token === env.API_TOKEN) {
    const headerUser = req.headers.get("X-User-Id");
    return sanitizeUserId(headerUser || "default");
  }

  return null;
}

function resolveTelegramUserId(chatId: number, env: Env): string | null {
  const chatKey = String(chatId);
  if (env.TELEGRAM_CHAT_USERS) {
    try {
      const map = JSON.parse(env.TELEGRAM_CHAT_USERS) as Record<string, string>;
      if (Object.prototype.hasOwnProperty.call(map, chatKey)) {
        return sanitizeUserId(map[chatKey]);
      }
    } catch {
      // ignore malformed JSON
    }
  }
  if (env.ALLOWED_CHAT_ID && chatKey === String(env.ALLOWED_CHAT_ID)) {
    return "default";
  }
  return null;
}

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    if (req.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(req.url);
    const path = url.pathname;

    if (path === "/health") {
      return jsonResponse({ ok: true, service: "mytasks-sync", multiUser: true, now: Date.now() });
    }

    if (path === "/manifest.webmanifest") {
      return new Response(
        JSON.stringify({
          name: "My Tasks - کارهای من",
          short_name: "My Tasks",
          start_url: "/",
          display: "standalone",
          background_color: "#0b1120",
          theme_color: "#4f46e5",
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
      if (!env.TELEGRAM_BOT_TOKEN || (!env.ALLOWED_CHAT_ID && !env.TELEGRAM_CHAT_USERS)) {
        return jsonResponse({ ok: false, error: "Telegram webhook not configured" }, 404);
      }
      return handleTelegramWebhook(req, env);
    }

    if (path.startsWith("/api/")) {
      const userId = resolveUserId(req, env);
      if (!userId) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }

      if (path === "/api/me" && req.method === "GET") {
        return jsonResponse({ ok: true, userId });
      }

      if (path === "/api/sync" && req.method === "GET") {
        const since = Number(url.searchParams.get("since") || "0") || 0;
        const [cats, tasks, subs] = await Promise.all([
          env.DB.prepare("SELECT * FROM categories WHERE user_id = ? AND updated_at > ? ORDER BY order_index ASC")
            .bind(userId, since)
            .all(),
          env.DB.prepare("SELECT * FROM tasks WHERE user_id = ? AND updated_at > ? ORDER BY created_at ASC")
            .bind(userId, since)
            .all(),
          env.DB.prepare("SELECT * FROM subtasks WHERE user_id = ? AND updated_at > ?")
            .bind(userId, since)
            .all(),
        ]);

        return jsonResponse({
          userId,
          serverTime: Date.now(),
          categories: (cats.results || []).map(rowToCategory),
          tasks: (tasks.results || []).map(rowToTask),
          subtasks: (subs.results || []).map(rowToSubtask),
        });
      }

      if (path === "/api/sync" && req.method === "POST") {
        const body = (await req.json()) as {
          categories?: SyncCategory[];
          tasks?: SyncTask[];
          subtasks?: SyncSubtask[];
        };

        const statements: D1PreparedStatement[] = [];

        for (const c of body.categories || []) {
          statements.push(
            env.DB.prepare(
              `INSERT INTO categories (user_id, sync_id, name, color_hex, is_default, order_index, updated_at, deleted_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(user_id, sync_id) DO UPDATE SET
                 name = excluded.name,
                 color_hex = excluded.color_hex,
                 is_default = excluded.is_default,
                 order_index = excluded.order_index,
                 updated_at = excluded.updated_at,
                 deleted_at = excluded.deleted_at
               WHERE excluded.updated_at >= categories.updated_at`
            ).bind(userId, c.syncId, c.name, c.colorHex, c.isDefault ? 1 : 0, c.orderIndex || 0, c.updatedAt, c.deletedAt ?? null)
          );
        }

        for (const t of body.tasks || []) {
          statements.push(
            env.DB.prepare(
              `INSERT INTO tasks (user_id, sync_id, title, description, category_sync_id, is_completed, reminder_time, repeat_type, created_at, updated_at, deleted_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(user_id, sync_id) DO UPDATE SET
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
              userId,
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
              `INSERT INTO subtasks (user_id, sync_id, task_sync_id, title, is_completed, updated_at, deleted_at)
               VALUES (?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(user_id, sync_id) DO UPDATE SET
                 task_sync_id = excluded.task_sync_id,
                 title = excluded.title,
                 is_completed = excluded.is_completed,
                 updated_at = excluded.updated_at,
                 deleted_at = excluded.deleted_at
               WHERE excluded.updated_at >= subtasks.updated_at`
            ).bind(userId, s.syncId, s.taskSyncId, s.title, s.isCompleted ? 1 : 0, s.updatedAt, s.deletedAt ?? null)
          );
        }

        if (statements.length > 0) {
          await env.DB.batch(statements);
        }

        return jsonResponse({ ok: true, userId, serverTime: Date.now(), applied: statements.length });
      }

      if (path === "/api/tasks" && req.method === "POST") {
        const body = (await req.json()) as {
          title?: string;
          description?: string;
          categorySyncId?: string;
          reminderTime?: number | null;
          repeatType?: string | null;
        };
        if (!body.title || !body.title.trim()) {
          return jsonResponse({ ok: false, error: "Title is required" }, 400);
        }
        const now = Date.now();
        const syncId = crypto.randomUUID();
        const categorySyncId = body.categorySyncId || "uncategorized";
        await env.DB.prepare(
          `INSERT INTO tasks (user_id, sync_id, title, description, category_sync_id, is_completed, reminder_time, repeat_type, created_at, updated_at, deleted_at)
           VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, NULL)`
        )
          .bind(userId, syncId, body.title.trim(), (body.description || "").trim(), categorySyncId, body.reminderTime ?? null, body.repeatType ?? null, now, now)
          .run();

        return jsonResponse({ ok: true, userId, syncId, createdAt: now, updatedAt: now }, 201);
      }
    }

    return jsonResponse({ ok: false, error: "Not found" }, 404);
  },
};

function rowToCategory(r: Record<string, unknown>): SyncCategory {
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

function rowToTask(r: Record<string, unknown>): SyncTask {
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

function rowToSubtask(r: Record<string, unknown>): SyncSubtask {
  return {
    syncId: String(r.sync_id),
    taskSyncId: String(r.task_sync_id),
    title: String(r.title),
    isCompleted: Number(r.is_completed) === 1,
    updatedAt: Number(r.updated_at),
    deletedAt: r.deleted_at == null ? null : Number(r.deleted_at),
  };
}

async function handleTelegramWebhook(req: Request, env: Env): Promise<Response> {
  const update = (await req.json()) as {
    message?: { chat?: { id?: number }; text?: string };
  };
  const chatId = update.message?.chat?.id;
  const text = (update.message?.text || "").trim();
  if (!chatId || !text) return jsonResponse({ ok: true });

  const userId = resolveTelegramUserId(chatId, env);
  if (!userId) return jsonResponse({ ok: true });

  const sendReply = async (msg: string) => {
    await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ chat_id: chatId, text: msg }),
    });
  };

  if (text === "/list") {
    const res = await env.DB.prepare(
      "SELECT title FROM tasks WHERE user_id = ? AND is_completed = 0 AND deleted_at IS NULL ORDER BY created_at DESC LIMIT 20"
    )
      .bind(userId)
      .all();
    const lines = (res.results || []).map((r, i) => `${i + 1}. ${String(r.title)}`);
    await sendReply(lines.length ? lines.join("\n") : "کار فعالی وجود ندارد.");
    return jsonResponse({ ok: true });
  }

  const now = Date.now();
  const syncId = crypto.randomUUID();
  await env.DB.prepare(
    `INSERT INTO tasks (user_id, sync_id, title, description, category_sync_id, is_completed, reminder_time, repeat_type, created_at, updated_at, deleted_at)
     VALUES (?, ?, ?, '', 'uncategorized', 0, NULL, NULL, ?, ?, NULL)`
  )
    .bind(userId, syncId, text, now, now)
    .run();

  await sendReply(`✅ ثبت شد (${userId}):\n${text}`);
  return jsonResponse({ ok: true });
}

const WEB_UI_HTML = `<!doctype html>
<html lang="fa" dir="rtl">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <link rel="manifest" href="/manifest.webmanifest" />
  <title>کارهای من — My Tasks</title>
  <style>
    :root { --bg:#0b1120; --card:rgba(15,23,42,.72); --border:rgba(255,255,255,.12); --text:#f1f5f9; --muted:#94a3b8; --primary:#6366f1; --danger:#ef4444; }
    * { box-sizing:border-box; font-family: system-ui, -apple-system, "Segoe UI", Tahoma, sans-serif; }
    body { margin:0; min-height:100vh; color:var(--text); background: radial-gradient(circle at 10% 10%, rgba(59,130,246,.28), transparent 40%), radial-gradient(circle at 90% 40%, rgba(139,92,246,.25), transparent 40%), var(--bg); padding:16px; }
    .wrap { max-width:680px; margin:0 auto; }
    .card { background:var(--card); backdrop-filter:blur(14px); border:1px solid var(--border); border-radius:18px; padding:14px; margin-bottom:12px; }
    header { display:flex; align-items:center; justify-content:space-between; margin-bottom:12px; }
    h1 { margin:0; font-size:20px; }
    input, select, button { border-radius:12px; border:1px solid var(--border); background:rgba(255,255,255,.06); color:var(--text); padding:10px 12px; font-size:14px; }
    button { background:var(--primary); border:none; font-weight:700; cursor:pointer; }
    button.ghost { background:rgba(255,255,255,.08); }
    button.del { background:transparent; color:var(--danger); padding:4px 8px; }
    .row { display:flex; gap:8px; align-items:center; }
    .task { display:flex; align-items:center; gap:10px; padding:10px; border-radius:12px; background:rgba(255,255,255,.04); margin-top:8px; }
    .task.done span { text-decoration:line-through; color:var(--muted); }
    .dot { width:10px; height:10px; border-radius:50%; flex-shrink:0; }
    .grow { flex:1; }
    .muted { color:var(--muted); font-size:12px; }
    .badge { font-size:11px; padding:2px 8px; border-radius:999px; background:rgba(99,102,241,.2); color:#c7d2fe; }
    .hidden { display:none; }
  </style>
</head>
<body>
  <div class="wrap">
    <header>
      <div class="row">
        <h1>کارهای من</h1>
        <span class="badge hidden" id="userBadge"></span>
      </div>
      <div class="row">
        <button class="ghost" id="refreshBtn">همگام‌سازی</button>
        <button class="ghost" id="logoutBtn">توکن</button>
      </div>
    </header>

    <div class="card" id="authCard">
      <div style="margin-bottom:8px;font-weight:700">ورود با Access Token اختصاصی</div>
      <div class="row">
        <input id="tokenInput" type="password" class="grow" placeholder="توکن اختصاصی خود را وارد کنید..." />
        <button id="saveTokenBtn">ذخیره</button>
      </div>
    </div>

    <div id="appArea" class="hidden">
      <div class="card">
        <div class="row">
          <input id="taskTitle" class="grow" placeholder="کار جدید بنویسید..." />
          <select id="catSelect"></select>
          <button id="addBtn">افزودن</button>
        </div>
      </div>
      <div class="card">
        <div class="muted" id="statusText">آماده</div>
        <div id="taskList"></div>
      </div>
    </div>
  </div>
<script>
const LS_KEY = "mytasks_sync_token";
let state = { userId: "", categories: [], tasks: [], subtasks: [] };
const $ = (id) => document.getElementById(id);

function getToken() { return localStorage.getItem(LS_KEY) || ""; }
function setStatus(t) { $("statusText").textContent = t; }

async function api(path, opts = {}) {
  const res = await fetch(path, {
    ...opts,
    headers: { "Content-Type": "application/json", Authorization: "Bearer " + getToken(), ...(opts.headers || {}) }
  });
  if (res.status === 401) { $("authCard").classList.remove("hidden"); $("appArea").classList.add("hidden"); $("userBadge").classList.add("hidden"); throw new Error("Unauthorized"); }
  return res.json();
}

async function loadAll() {
  setStatus("در حال بارگذاری...");
  const data = await api("/api/sync?since=0");
  state.userId = data.userId || "default";
  state.categories = (data.categories || []).filter(c => !c.deletedAt);
  state.tasks = (data.tasks || []).filter(t => !t.deletedAt);
  state.subtasks = (data.subtasks || []).filter(s => !s.deletedAt);
  $("userBadge").textContent = state.userId;
  $("userBadge").classList.remove("hidden");
  render();
  setStatus("بروز • " + state.tasks.filter(t => !t.isCompleted).length + " کار باز");
}

function render() {
  const sel = $("catSelect");
  const prev = sel.value;
  sel.innerHTML = '<option value="uncategorized">دسته‌بندی نشده</option>' + state.categories.map(c => '<option value="' + c.syncId + '">' + escapeHtml(c.name) + '</option>').join("");
  if (prev) sel.value = prev;

  const list = $("taskList");
  const catMap = Object.fromEntries(state.categories.map(c => [c.syncId, c]));
  const active = state.tasks.filter(t => !t.isCompleted);
  const done = state.tasks.filter(t => t.isCompleted);
  const all = [...active, ...done];
  if (!all.length) { list.innerHTML = '<p class="muted">کاری ثبت نشده است.</p>'; return; }
  list.innerHTML = all.map(t => {
    const c = catMap[t.categorySyncId];
    const color = c ? c.colorHex : "#64748b";
    const safeId = escapeHtml(t.syncId);
    return '<div class="task ' + (t.isCompleted ? 'done' : '') + '">' +
      '<input type="checkbox" ' + (t.isCompleted ? 'checked' : '') + ' data-toggle="' + safeId + '" />' +
      '<span class="dot" style="background:' + color + '"></span>' +
      '<span class="grow">' + escapeHtml(t.title) + '</span>' +
      '<button class="del" data-del="' + safeId + '">حذف</button>' +
      '</div>';
  }).join("");

  list.querySelectorAll("[data-toggle]").forEach(el => {
    el.addEventListener("change", () => toggleTask(el.getAttribute("data-toggle")));
  });
  list.querySelectorAll("[data-del]").forEach(el => {
    el.addEventListener("click", () => deleteTask(el.getAttribute("data-del")));
  });
}

function escapeHtml(s) { return String(s).replace(/[&<>"']/g, m => ({ '&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;' }[m])); }

async function toggleTask(id) {
  const t = state.tasks.find(x => x.syncId === id); if (!t) return;
  t.isCompleted = !t.isCompleted; t.updatedAt = Date.now();
  await api("/api/sync", { method: "POST", body: JSON.stringify({ tasks: [t] }) });
  render();
}

async function deleteTask(id) {
  const t = state.tasks.find(x => x.syncId === id); if (!t) return;
  const now = Date.now(); t.deletedAt = now; t.updatedAt = now;
  await api("/api/sync", { method: "POST", body: JSON.stringify({ tasks: [t] }) });
  state.tasks = state.tasks.filter(x => x.syncId !== id);
  render();
}

$("addBtn").onclick = async () => {
  const title = $("taskTitle").value.trim(); if (!title) return;
  await api("/api/tasks", { method: "POST", body: JSON.stringify({ title, categorySyncId: $("catSelect").value }) });
  $("taskTitle").value = "";
  await loadAll();
};
$("taskTitle").addEventListener("keydown", e => { if (e.key === "Enter") $("addBtn").click(); });
$("saveTokenBtn").onclick = () => { localStorage.setItem(LS_KEY, $("tokenInput").value.trim()); init(); };
$("logoutBtn").onclick = () => { $("authCard").classList.remove("hidden"); $("tokenInput").value = getToken(); };
$("refreshBtn").onclick = loadAll;

function init() {
  if (getToken()) { $("authCard").classList.add("hidden"); $("appArea").classList.remove("hidden"); loadAll().catch(() => {}); }
  else { $("authCard").classList.remove("hidden"); $("appArea").classList.add("hidden"); }
}
init();
</script>
</body>
</html>`;
