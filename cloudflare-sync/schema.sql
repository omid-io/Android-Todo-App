CREATE TABLE IF NOT EXISTS categories (
  sync_id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  color_hex TEXT NOT NULL DEFAULT '#4F46E5',
  is_default INTEGER NOT NULL DEFAULT 0,
  order_index INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  deleted_at INTEGER
);

CREATE TABLE IF NOT EXISTS tasks (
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
);

CREATE TABLE IF NOT EXISTS subtasks (
  sync_id TEXT PRIMARY KEY,
  task_sync_id TEXT NOT NULL,
  title TEXT NOT NULL,
  is_completed INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  deleted_at INTEGER
);

CREATE INDEX IF NOT EXISTS idx_categories_updated ON categories(updated_at);
CREATE INDEX IF NOT EXISTS idx_tasks_updated ON tasks(updated_at);
CREATE INDEX IF NOT EXISTS idx_subtasks_updated ON subtasks(updated_at);
CREATE INDEX IF NOT EXISTS idx_subtasks_task ON subtasks(task_sync_id);
