package com.example.util

import android.content.Context
import com.example.data.AppDatabase
import com.example.data.Category
import com.example.data.Subtask
import com.example.data.Task
import com.example.widget.TodoWidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class CloudServerInfo(
    val version: String = "",
    val telegramEnabled: Boolean = false,
    val categoriesCount: Int = 0,
    val tasksCount: Int = 0,
    val activeTasksCount: Int = 0,
    val subtasksCount: Int = 0
)

object CloudSyncManager {

    private const val PREFS_NAME = "todo_cloud_sync_prefs"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_API_TOKEN = "api_token"
    private const val KEY_LAST_SYNC = "last_sync_at"
    private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
    private const val KEY_CAT_MAP_PREFIX = "cat_sync_"
    private const val KEY_TASK_MAP_PREFIX = "task_sync_"
    private const val KEY_SUB_MAP_PREFIX = "sub_sync_"
    private const val KEY_HASH_PREFIX = "hash_"
    private const val KEY_PENDING_DELETES = "pending_deletes_json"
    private const val KEY_WEB_PIN = "web_pin"
    private const val KEY_WEB_PIN_DIRTY = "web_pin_dirty"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getServerUrl(context: Context): String =
        prefs(context).getString(KEY_SERVER_URL, "") ?: ""

    fun getApiToken(context: Context): String =
        prefs(context).getString(KEY_API_TOKEN, "") ?: ""

    fun getLastSyncAt(context: Context): Long =
        prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun getWebPin(context: Context): String =
        prefs(context).getString(KEY_WEB_PIN, "") ?: ""

    fun isWebPinDirty(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WEB_PIN_DIRTY, false)

    fun generateWebPin(): String =
        (java.security.SecureRandom().nextInt(900000) + 100000).toString()

    fun setWebPin(context: Context, pin: String) {
        val clean = pin.trim()
        prefs(context).edit()
            .putString(KEY_WEB_PIN, clean)
            .putBoolean(KEY_WEB_PIN_DIRTY, clean.length >= 4)
            .apply()
    }

    fun ensureWebPin(context: Context): String {
        val existing = getWebPin(context)
        if (existing.length >= 4) return existing
        val generated = generateWebPin()
        setWebPin(context, generated)
        return generated
    }

    suspend fun pushWebPinIfNeeded(
        context: Context,
        serverUrl: String = getServerUrl(context),
        apiToken: String = getApiToken(context)
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val pin = getWebPin(context)
        if (!isWebPinDirty(context) || pin.length < 4) {
            return@withContext Result.success(false)
        }
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanToken = apiToken.trim()
        if (!cleanUrl.startsWith("http") || cleanToken.isBlank()) {
            return@withContext Result.success(false)
        }
        try {
            val payload = JSONObject().put("password", pin).toString()
            postJson("$cleanUrl/api/auth/set-password", cleanToken, payload)
            prefs(context).edit().putBoolean(KEY_WEB_PIN_DIRTY, false).apply()
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun isAutoSyncEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_SYNC_ENABLED, true)

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_SYNC_ENABLED, enabled).apply()
        if (enabled && isConfigured(context)) {
            CloudSyncWorker.schedule(context)
        } else {
            CloudSyncWorker.cancel(context)
        }
    }

    fun saveConfig(context: Context, serverUrl: String, apiToken: String) {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanToken = apiToken.trim()
        val p = prefs(context)
        val prevUrl = p.getString(KEY_SERVER_URL, "") ?: ""
        val editor = p.edit()
            .putString(KEY_SERVER_URL, cleanUrl)
            .putString(KEY_API_TOKEN, cleanToken)
        if (prevUrl.isNotBlank() && prevUrl != cleanUrl) {
            clearSyncCache(p, editor)
        }
        editor.apply()
        if (isConfigured(context) && isAutoSyncEnabled(context)) {
            CloudSyncWorker.schedule(context)
        } else {
            CloudSyncWorker.cancel(context)
        }
    }

    fun disconnect(context: Context) {
        val p = prefs(context)
        val editor = p.edit()
            .remove(KEY_SERVER_URL)
            .remove(KEY_API_TOKEN)
            .remove(KEY_WEB_PIN)
            .remove(KEY_WEB_PIN_DIRTY)
        clearSyncCache(p, editor)
        editor.apply()
        CloudSyncWorker.cancel(context)
    }

    private fun clearSyncCache(
        p: android.content.SharedPreferences,
        editor: android.content.SharedPreferences.Editor
    ) {
        editor.remove(KEY_LAST_SYNC)
            .remove(KEY_PENDING_DELETES)
        for (key in p.all.keys) {
            if (key.startsWith(KEY_HASH_PREFIX)) {
                editor.remove(key)
            }
        }
    }

    fun isConfigured(context: Context): Boolean =
        getServerUrl(context).isNotBlank() && getApiToken(context).isNotBlank()

    suspend fun testConnection(serverUrl: String, apiToken: String): Result<CloudServerInfo> =
        withContext(Dispatchers.IO) {
            val cleanUrl = serverUrl.trim().trimEnd('/')
            val cleanToken = apiToken.trim()
            if (!cleanUrl.startsWith("http") || cleanToken.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Invalid URL or token"))
            }
            try {
                val text = getJson("$cleanUrl/api/info", cleanToken)
                Result.success(parseServerInfo(JSONObject(text)))
            } catch (e: Exception) {
                // Backward compatibility for older Workers without /api/info
                try {
                    getJson("$cleanUrl/api/sync?since=0", cleanToken)
                    Result.success(CloudServerInfo(version = "1.x", telegramEnabled = false))
                } catch (_: Exception) {
                    Result.failure(e)
                }
            }
        }

    suspend fun fetchServerInfo(context: Context): Result<CloudServerInfo> {
        val baseUrl = getServerUrl(context)
        val token = getApiToken(context)
        if (baseUrl.isBlank() || token.isBlank()) {
            return Result.failure(IllegalStateException("Not configured"))
        }
        return testConnection(baseUrl, token)
    }

    private fun parseServerInfo(json: JSONObject): CloudServerInfo {
        val counts = json.optJSONObject("counts")
        return CloudServerInfo(
            version = json.optString("version", "1.3.0"),
            telegramEnabled = json.optBoolean("telegramEnabled", false),
            categoriesCount = counts?.optInt("categories", 0) ?: 0,
            tasksCount = counts?.optInt("tasks", 0) ?: 0,
            activeTasksCount = counts?.optInt("activeTasks", 0) ?: 0,
            subtasksCount = counts?.optInt("subtasks", 0) ?: 0
        )
    }

    private fun getOrCreateSyncId(context: Context, prefix: String, localId: Int): String {
        val p = prefs(context)
        val key = prefix + localId
        val existing = p.getString(key, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        p.edit().putString(key, created).putInt("rev_$created", localId).apply()
        return created
    }

    private fun findExistingSyncId(context: Context, prefix: String, localId: Int): String? =
        prefs(context).getString(prefix + localId, null)

    private fun findLocalId(context: Context, syncId: String): Int =
        prefs(context).getInt("rev_$syncId", -1)

    private fun linkIds(context: Context, prefix: String, localId: Int, syncId: String) {
        prefs(context).edit()
            .putString(prefix + localId, syncId)
            .putInt("rev_$syncId", localId)
            .apply()
    }

    private fun saveHash(context: Context, syncId: String, hash: Int) {
        prefs(context).edit().putInt(KEY_HASH_PREFIX + syncId, hash).apply()
    }

    private fun getSavedHash(context: Context, syncId: String): Int? {
        val p = prefs(context)
        val key = KEY_HASH_PREFIX + syncId
        return if (p.contains(key)) p.getInt(key, 0) else null
    }

    private fun catHash(c: Category): Int =
        "${c.name}|${c.colorHex}|${c.isDefault}|${c.orderIndex}".hashCode()

    private fun taskHash(t: Task, catSyncId: String): Int =
        "${t.title}|${t.description}|$catSyncId|${t.isCompleted}|${t.reminderTime}|${t.repeatType}".hashCode()

    private fun subHash(s: Subtask, taskSyncId: String): Int =
        "$taskSyncId|${s.title}|${s.isCompleted}".hashCode()

    fun recordCategoryDeleted(context: Context, localId: Int) {
        val sid = findExistingSyncId(context, KEY_CAT_MAP_PREFIX, localId) ?: return
        enqueueDelete(context, "categories", sid)
    }

    fun recordTaskDeleted(context: Context, localId: Int) {
        val sid = findExistingSyncId(context, KEY_TASK_MAP_PREFIX, localId) ?: return
        enqueueDelete(context, "tasks", sid)
    }

    fun recordSubtaskDeleted(context: Context, localId: Int) {
        val sid = findExistingSyncId(context, KEY_SUB_MAP_PREFIX, localId) ?: return
        enqueueDelete(context, "subtasks", sid)
    }

    private fun enqueueDelete(context: Context, type: String, syncId: String) {
        val p = prefs(context)
        val arr = try {
            JSONArray(p.getString(KEY_PENDING_DELETES, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        arr.put(
            JSONObject()
                .put("type", type)
                .put("syncId", syncId)
                .put("deletedAt", System.currentTimeMillis())
        )
        p.edit().putString(KEY_PENDING_DELETES, arr.toString()).apply()
    }

    suspend fun syncNow(context: Context): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = getServerUrl(context)
        val token = getApiToken(context)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Missing server URL or token"))
        }

        try {
            val dao = AppDatabase.getDatabase(context).todoDao()
            val now = System.currentTimeMillis()
            val lastSync = prefs(context).getLong(KEY_LAST_SYNC, 0L)

            // 1) PULL FIRST so remote edits/deletions from Web UI or other devices are never overwritten
            val pullText = getJson("$baseUrl/api/sync?since=$lastSync", token)
            val remote = JSONObject(pullText)
            val serverTime = remote.optLong("serverTime", now)

            val remoteCats = remote.optJSONArray("categories") ?: JSONArray()
            for (i in 0 until remoteCats.length()) {
                val obj = remoteCats.getJSONObject(i)
                val sid = obj.optString("syncId")
                val deleted = !obj.isNull("deletedAt")
                val existingLocalId = findLocalId(context, sid)
                val name = obj.optString("name")
                val colorHex = obj.optString("colorHex", "#4F46E5")
                val isDefault = obj.optBoolean("isDefault", false)
                val orderIndex = obj.optInt("orderIndex", 0)

                if (deleted) {
                    if (existingLocalId != -1) {
                        dao.getAllTasksList()
                            .filter { it.categoryId == existingLocalId }
                            .forEach { ReminderScheduler.cancel(context, it.id) }
                        dao.deleteSubtasksByCategoryId(existingLocalId)
                        dao.deleteTasksByCategoryId(existingLocalId)
                        dao.getCategoryById(existingLocalId)?.let { dao.deleteCategory(it) }
                    }
                } else if (existingLocalId != -1) {
                    val updated = Category(existingLocalId, name, colorHex, isDefault, orderIndex)
                    dao.updateCategory(updated)
                    saveHash(context, sid, catHash(updated))
                } else if (name.isNotBlank()) {
                    val byName = dao.getCategoryByName(name)
                    if (byName != null) {
                        linkIds(context, KEY_CAT_MAP_PREFIX, byName.id, sid)
                        val updated = byName.copy(colorHex = colorHex, orderIndex = orderIndex)
                        dao.updateCategory(updated)
                        saveHash(context, sid, catHash(updated))
                    } else {
                        val inserted = Category(name = name, colorHex = colorHex, isDefault = isDefault, orderIndex = orderIndex)
                        val newId = dao.insertCategory(inserted).toInt()
                        linkIds(context, KEY_CAT_MAP_PREFIX, newId, sid)
                        saveHash(context, sid, catHash(inserted))
                    }
                }
            }

            val remoteTasks = remote.optJSONArray("tasks") ?: JSONArray()
            for (i in 0 until remoteTasks.length()) {
                val obj = remoteTasks.getJSONObject(i)
                val sid = obj.optString("syncId")
                val deleted = !obj.isNull("deletedAt")
                val existingLocalId = findLocalId(context, sid)

                if (deleted) {
                    if (existingLocalId != -1) {
                        dao.getTaskById(existingLocalId)?.let {
                            dao.deleteSubtasksByTaskId(it.id)
                            dao.deleteTask(it)
                            ReminderScheduler.cancel(context, it.id)
                        }
                    }
                    continue
                }

                val title = obj.optString("title")
                if (title.isBlank()) continue
                val description = obj.optString("description", "")
                val catSid = obj.optString("categorySyncId", "uncategorized")
                val localCatId = if (catSid == "uncategorized") -1 else findLocalId(context, catSid).takeIf { it != -1 } ?: -1
                val isCompleted = obj.optBoolean("isCompleted", false)
                val reminderTime = if (obj.isNull("reminderTime")) null else obj.optLong("reminderTime")
                val repeatType = if (obj.isNull("repeatType")) null else obj.optString("repeatType")
                val createdAt = obj.optLong("createdAt", System.currentTimeMillis())

                if (existingLocalId != -1) {
                    val updated = Task(existingLocalId, title, description, localCatId, isCompleted, reminderTime, repeatType, createdAt)
                    dao.updateTask(updated)
                    if (updated.isCompleted) {
                        ReminderScheduler.cancel(context, updated.id)
                    } else if (updated.reminderTime != null && updated.reminderTime > now) {
                        ReminderScheduler.schedule(context, updated)
                    }
                    saveHash(context, sid, taskHash(updated, catSid))
                } else {
                    val inserted = Task(title = title, description = description, categoryId = localCatId, isCompleted = isCompleted, reminderTime = reminderTime, repeatType = repeatType, createdAt = createdAt)
                    val newId = dao.insertTask(inserted).toInt()
                    linkIds(context, KEY_TASK_MAP_PREFIX, newId, sid)
                    val withId = inserted.copy(id = newId)
                    if (!withId.isCompleted && withId.reminderTime != null && withId.reminderTime > now) {
                        ReminderScheduler.schedule(context, withId)
                    }
                    saveHash(context, sid, taskHash(withId, catSid))
                }
            }

            val remoteSubs = remote.optJSONArray("subtasks") ?: JSONArray()
            val allSubsAfterPull = dao.getAllSubtasksList()
            for (i in 0 until remoteSubs.length()) {
                val obj = remoteSubs.getJSONObject(i)
                val sid = obj.optString("syncId")
                val deleted = !obj.isNull("deletedAt")
                val existingLocalId = findLocalId(context, sid)

                if (deleted) {
                    if (existingLocalId != -1) {
                        allSubsAfterPull.find { it.id == existingLocalId }?.let { dao.deleteSubtask(it) }
                    }
                    continue
                }

                val taskSid = obj.optString("taskSyncId")
                val localTaskId = findLocalId(context, taskSid)
                if (localTaskId == -1) continue
                val title = obj.optString("title")
                val isCompleted = obj.optBoolean("isCompleted", false)

                if (existingLocalId != -1) {
                    val updated = Subtask(existingLocalId, localTaskId, title, isCompleted)
                    dao.updateSubtask(updated)
                    saveHash(context, sid, subHash(updated, taskSid))
                } else if (title.isNotBlank()) {
                    val inserted = Subtask(taskId = localTaskId, title = title, isCompleted = isCompleted)
                    val newId = dao.insertSubtask(inserted).toInt()
                    linkIds(context, KEY_SUB_MAP_PREFIX, newId, sid)
                    saveHash(context, sid, subHash(inserted, taskSid))
                }
            }

            // 2) PUSH ONLY dirty/new local records + pending delete tombstones
            val localCategories = dao.getCategoriesList()
            val localTasks = dao.getAllTasksList()
            val localSubtasks = dao.getAllSubtasksList()
            val pushTs = maxOf(System.currentTimeMillis(), serverTime + 1)

            val catArray = JSONArray()
            val catSyncByLocal = mutableMapOf<Int, String>()
            val newHashes = mutableListOf<Pair<String, Int>>()
            for (c in localCategories) {
                val sid = getOrCreateSyncId(context, KEY_CAT_MAP_PREFIX, c.id)
                catSyncByLocal[c.id] = sid
                val h = catHash(c)
                if (getSavedHash(context, sid) != h) {
                    catArray.put(
                        JSONObject()
                            .put("syncId", sid)
                            .put("name", c.name)
                            .put("colorHex", c.colorHex)
                            .put("isDefault", c.isDefault)
                            .put("orderIndex", c.orderIndex)
                            .put("updatedAt", pushTs)
                            .put("deletedAt", JSONObject.NULL)
                    )
                    newHashes.add(sid to h)
                }
            }

            val taskArray = JSONArray()
            val taskSyncByLocal = mutableMapOf<Int, String>()
            for (t in localTasks) {
                val sid = getOrCreateSyncId(context, KEY_TASK_MAP_PREFIX, t.id)
                taskSyncByLocal[t.id] = sid
                val catSid = catSyncByLocal[t.categoryId] ?: "uncategorized"
                val h = taskHash(t, catSid)
                if (getSavedHash(context, sid) != h) {
                    taskArray.put(
                        JSONObject()
                            .put("syncId", sid)
                            .put("title", t.title)
                            .put("description", t.description)
                            .put("categorySyncId", catSid)
                            .put("isCompleted", t.isCompleted)
                            .put("reminderTime", t.reminderTime ?: JSONObject.NULL)
                            .put("repeatType", t.repeatType ?: JSONObject.NULL)
                            .put("createdAt", t.createdAt)
                            .put("updatedAt", pushTs)
                            .put("deletedAt", JSONObject.NULL)
                    )
                    newHashes.add(sid to h)
                }
            }

            val subArray = JSONArray()
            for (s in localSubtasks) {
                val sid = getOrCreateSyncId(context, KEY_SUB_MAP_PREFIX, s.id)
                val taskSid = taskSyncByLocal[s.taskId] ?: continue
                val h = subHash(s, taskSid)
                if (getSavedHash(context, sid) != h) {
                    subArray.put(
                        JSONObject()
                            .put("syncId", sid)
                            .put("taskSyncId", taskSid)
                            .put("title", s.title)
                            .put("isCompleted", s.isCompleted)
                            .put("updatedAt", pushTs)
                            .put("deletedAt", JSONObject.NULL)
                    )
                    newHashes.add(sid to h)
                }
            }

            // Append pending delete tombstones
            val pendingDeletes = try {
                JSONArray(prefs(context).getString(KEY_PENDING_DELETES, "[]") ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            for (i in 0 until pendingDeletes.length()) {
                val d = pendingDeletes.getJSONObject(i)
                val type = d.optString("type")
                val sid = d.optString("syncId")
                val deletedAt = d.optLong("deletedAt", pushTs)
                when (type) {
                    "categories" -> catArray.put(
                        JSONObject()
                            .put("syncId", sid)
                            .put("name", "")
                            .put("colorHex", "#4F46E5")
                            .put("isDefault", false)
                            .put("orderIndex", 0)
                            .put("updatedAt", deletedAt)
                            .put("deletedAt", deletedAt)
                    )
                    "tasks" -> taskArray.put(
                        JSONObject()
                            .put("syncId", sid)
                            .put("title", "")
                            .put("description", "")
                            .put("categorySyncId", "uncategorized")
                            .put("isCompleted", false)
                            .put("reminderTime", JSONObject.NULL)
                            .put("repeatType", JSONObject.NULL)
                            .put("createdAt", deletedAt)
                            .put("updatedAt", deletedAt)
                            .put("deletedAt", deletedAt)
                    )
                    "subtasks" -> subArray.put(
                        JSONObject()
                            .put("syncId", sid)
                            .put("taskSyncId", "")
                            .put("title", "")
                            .put("isCompleted", false)
                            .put("updatedAt", deletedAt)
                            .put("deletedAt", deletedAt)
                    )
                }
            }

            var finalSyncTime = serverTime
            if (catArray.length() > 0 || taskArray.length() > 0 || subArray.length() > 0) {
                val pushBody = JSONObject()
                    .put("categories", catArray)
                    .put("tasks", taskArray)
                    .put("subtasks", subArray)
                val pushResp = JSONObject(postJson("$baseUrl/api/sync", token, pushBody.toString()))
                finalSyncTime = pushResp.optLong("serverTime", pushTs)
            }

            val editor = prefs(context).edit()
                .putLong(KEY_LAST_SYNC, finalSyncTime)
                .putString(KEY_PENDING_DELETES, "[]")
            for ((sid, h) in newHashes) {
                editor.putInt(KEY_HASH_PREFIX + sid, h)
            }
            editor.apply()

            TodoWidgetUpdater.refreshAll(context)
            Result.success("ok")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun getJson(urlStr: String, token: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                connectTimeout = 10000
                readTimeout = 10000
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }

    private fun postJson(urlStr: String, token: String, payload: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connectTimeout = 10000
                readTimeout = 10000
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }
}
