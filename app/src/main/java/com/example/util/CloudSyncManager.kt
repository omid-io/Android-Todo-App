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

object CloudSyncManager {

    private const val PREFS_NAME = "todo_cloud_sync_prefs"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_API_TOKEN = "api_token"
    private const val KEY_LAST_SYNC = "last_sync_at"
    private const val KEY_CAT_MAP_PREFIX = "cat_sync_"
    private const val KEY_TASK_MAP_PREFIX = "task_sync_"
    private const val KEY_SUB_MAP_PREFIX = "sub_sync_"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getServerUrl(context: Context): String =
        prefs(context).getString(KEY_SERVER_URL, "") ?: ""

    fun getApiToken(context: Context): String =
        prefs(context).getString(KEY_API_TOKEN, "") ?: ""

    fun saveConfig(context: Context, serverUrl: String, apiToken: String) {
        prefs(context).edit()
            .putString(KEY_SERVER_URL, serverUrl.trim().trimEnd('/'))
            .putString(KEY_API_TOKEN, apiToken.trim())
            .apply()
    }

    fun isConfigured(context: Context): Boolean =
        getServerUrl(context).isNotBlank() && getApiToken(context).isNotBlank()

    private fun getOrCreateSyncId(context: Context, prefix: String, localId: Int): String {
        val p = prefs(context)
        val key = prefix + localId
        val existing = p.getString(key, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        p.edit().putString(key, created).putInt("rev_$created", localId).apply()
        return created
    }

    private fun findLocalId(context: Context, syncId: String): Int {
        return prefs(context).getInt("rev_$syncId", -1)
    }

    private fun linkIds(context: Context, prefix: String, localId: Int, syncId: String) {
        prefs(context).edit()
            .putString(prefix + localId, syncId)
            .putInt("rev_$syncId", localId)
            .apply()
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

            // 1) Push local state
            val localCategories = dao.getCategoriesList()
            val localTasks = dao.getAllTasksList()
            val localSubtasks = dao.getAllSubtasksList()

            val catArray = JSONArray()
            val catSyncByLocal = mutableMapOf<Int, String>()
            for (c in localCategories) {
                val sid = getOrCreateSyncId(context, KEY_CAT_MAP_PREFIX, c.id)
                catSyncByLocal[c.id] = sid
                catArray.put(
                    JSONObject()
                        .put("syncId", sid)
                        .put("name", c.name)
                        .put("colorHex", c.colorHex)
                        .put("isDefault", c.isDefault)
                        .put("orderIndex", c.orderIndex)
                        .put("updatedAt", now)
                        .put("deletedAt", JSONObject.NULL)
                )
            }

            val taskArray = JSONArray()
            val taskSyncByLocal = mutableMapOf<Int, String>()
            for (t in localTasks) {
                val sid = getOrCreateSyncId(context, KEY_TASK_MAP_PREFIX, t.id)
                taskSyncByLocal[t.id] = sid
                val catSid = catSyncByLocal[t.categoryId] ?: "uncategorized"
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
                        .put("updatedAt", now)
                        .put("deletedAt", JSONObject.NULL)
                )
            }

            val subArray = JSONArray()
            for (s in localSubtasks) {
                val sid = getOrCreateSyncId(context, KEY_SUB_MAP_PREFIX, s.id)
                val taskSid = taskSyncByLocal[s.taskId] ?: continue
                subArray.put(
                    JSONObject()
                        .put("syncId", sid)
                        .put("taskSyncId", taskSid)
                        .put("title", s.title)
                        .put("isCompleted", s.isCompleted)
                        .put("updatedAt", now)
                        .put("deletedAt", JSONObject.NULL)
                )
            }

            val pushBody = JSONObject()
                .put("categories", catArray)
                .put("tasks", taskArray)
                .put("subtasks", subArray)

            postJson("$baseUrl/api/sync", token, pushBody.toString())

            // 2) Pull remote changes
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
                        dao.getCategoryById(existingLocalId)?.let { dao.deleteCategory(it) }
                    }
                } else if (existingLocalId != -1) {
                    dao.updateCategory(Category(existingLocalId, name, colorHex, isDefault, orderIndex))
                } else if (name.isNotBlank()) {
                    val byName = dao.getCategoryByName(name)
                    if (byName != null) {
                        linkIds(context, KEY_CAT_MAP_PREFIX, byName.id, sid)
                    } else {
                        val newId = dao.insertCategory(Category(name = name, colorHex = colorHex, isDefault = isDefault, orderIndex = orderIndex)).toInt()
                        linkIds(context, KEY_CAT_MAP_PREFIX, newId, sid)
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
                } else {
                    val newId = dao.insertTask(Task(title = title, description = description, categoryId = localCatId, isCompleted = isCompleted, reminderTime = reminderTime, repeatType = repeatType, createdAt = createdAt)).toInt()
                    linkIds(context, KEY_TASK_MAP_PREFIX, newId, sid)
                }
            }

            val remoteSubs = remote.optJSONArray("subtasks") ?: JSONArray()
            val allSubs = dao.getAllSubtasksList()
            for (i in 0 until remoteSubs.length()) {
                val obj = remoteSubs.getJSONObject(i)
                val sid = obj.optString("syncId")
                val deleted = !obj.isNull("deletedAt")
                val existingLocalId = findLocalId(context, sid)

                if (deleted) {
                    if (existingLocalId != -1) {
                        allSubs.find { it.id == existingLocalId }?.let { dao.deleteSubtask(it) }
                    }
                    continue
                }

                val taskSid = obj.optString("taskSyncId")
                val localTaskId = findLocalId(context, taskSid)
                if (localTaskId == -1) continue
                val title = obj.optString("title")
                val isCompleted = obj.optBoolean("isCompleted", false)

                if (existingLocalId != -1) {
                    dao.updateSubtask(Subtask(existingLocalId, localTaskId, title, isCompleted))
                } else if (title.isNotBlank()) {
                    val newId = dao.insertSubtask(Subtask(taskId = localTaskId, title = title, isCompleted = isCompleted)).toInt()
                    linkIds(context, KEY_SUB_MAP_PREFIX, newId, sid)
                }
            }

            prefs(context).edit().putLong(KEY_LAST_SYNC, serverTime).apply()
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
