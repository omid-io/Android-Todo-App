CREATE TABLE IF NOT EXISTS categories (
  user_id TEXT NOT NULL DEFAULT 'default',
  sync_id TEXT NOT NULL,
  name TEXT NOT NULL,
  color_hex TEXT NOT NULL DEFAULT '#4F46E5',
  is_default INTEGER NOT NULL DEFAULT 0,
  order_index INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  deleted_at INTEGER,
  PRIMARY KEY (user_id, sync_id)
);

CREATE TABLE IF NOT EXISTS tasks (
  user_id TEXT NOT NULL DEFAULT 'default',
  sync_id TEXT NOT NULL,
  title TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  category_sync_id TEXT NOT NULL,
  is_completed INTEGER NOT NULL DEFAULT 0,
  reminder_time INTEGER,
  repeat_type TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  deleted_at INTEGER,
  PRIMARY KEY (user_id, sync_id)
);

CREATE TABLE IF NOT EXISTS subtasks (
  user_id TEXT NOT NULL DEFAULT 'default',
  sync_id TEXT NOT NULL,
  task_sync_id TEXT NOT NULL,
  title TEXT NOT NULL,
  is_completed INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  deleted_at INTEGER,
  PRIMARY KEY (user_id, sync_id)
);

CREATE INDEX IF NOT EXISTS idx_categories_user_updated ON categories(user_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_tasks_user_updated ON tasks(user_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_subtasks_user_updated ON subtasks(user_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_subtasks_user_task ON subtasks(user_id, task_sync_id);
