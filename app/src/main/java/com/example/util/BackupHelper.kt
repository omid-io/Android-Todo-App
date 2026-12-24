package com.example.util

import android.content.Context
import androidx.annotation.Keep
import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.data.Category
import com.example.data.Subtask
import com.example.data.Task
import com.example.widget.TodoWidgetUpdater
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Keep
data class BackupData(
    @Json(name = "categories") val categories: List<Category> = emptyList(),
    @Json(name = "tasks") val tasks: List<Task> = emptyList(),
    @Json(name = "subtasks") val subtasks: List<Subtask> = emptyList()
)

object BackupHelper {

    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val backupAdapter = moshi.adapter(BackupData::class.java)

    suspend fun exportToJson(context: Context): String = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).todoDao()
        val data = BackupData(
            categories = dao.getCategoriesList(),
            tasks = dao.getAllTasksList(),
            subtasks = dao.getAllSubtasksList()
        )
        backupAdapter.toJson(data)
    }

    fun parseBackupJson(json: String): BackupData? {
        try {
            val root = JSONObject(json)
            val categories = mutableListOf<Category>()
            val tasks = mutableListOf<Task>()
            val subtasks = mutableListOf<Subtask>()

            val catArray = when {
                root.has("categories") -> root.optJSONArray("categories")
                root.has("a") -> root.optJSONArray("a")
                else -> null
            }
            if (catArray != null) {
                for (i in 0 until catArray.length()) {
                    val obj = catArray.getJSONObject(i)
                    val id = if (obj.has("id")) obj.optInt("id", 0) else obj.optInt("a", 0)
                    val name = if (obj.has("name")) obj.optString("name", "") else obj.optString("b", "")
                    val colorHex = if (obj.has("colorHex")) obj.optString("colorHex", "#94A3B8") else obj.optString("c", "#94A3B8")
                    val isDefault = if (obj.has("isDefault")) obj.optBoolean("isDefault", false) else obj.optBoolean("d", false)
                    val orderIndex = if (obj.has("orderIndex")) obj.optInt("orderIndex", 0) else obj.optInt("e", 0)
                    if (name.isNotBlank()) {
                        categories.add(Category(id, name, colorHex, isDefault, orderIndex))
                    }
                }
            }

            val taskArray = when {
                root.has("tasks") -> root.optJSONArray("tasks")
                root.has("b") -> root.optJSONArray("b")
                else -> null
            }
            if (taskArray != null) {
                for (i in 0 until taskArray.length()) {
                    val obj = taskArray.getJSONObject(i)
                    val id = if (obj.has("id")) obj.optInt("id", 0) else obj.optInt("a", 0)
                    val title = if (obj.has("title")) obj.optString("title", "") else obj.optString("b", "")
                    val description = if (obj.has("description")) obj.optString("description", "") else obj.optString("c", "")
                    val categoryId = if (obj.has("categoryId")) obj.optInt("categoryId", 0) else obj.optInt("d", 0)
                    val isCompleted = if (obj.has("isCompleted")) obj.optBoolean("isCompleted", false) else obj.optBoolean("e", false)
                    val reminderTime = when {
                        obj.has("reminderTime") && !obj.isNull("reminderTime") -> obj.optLong("reminderTime")
                        obj.has("f") && !obj.isNull("f") -> obj.optLong("f")
                        else -> null
                    }
                    val repeatType = when {
                        obj.has("repeatType") && !obj.isNull("repeatType") -> obj.optString("repeatType")
                        obj.has("g") && !obj.isNull("g") -> obj.optString("g")
                        else -> null
                    }
                    val createdAt = when {
                        obj.has("createdAt") -> obj.optLong("createdAt", System.currentTimeMillis())
                        obj.has("h") -> obj.optLong("h", System.currentTimeMillis())
                        else -> System.currentTimeMillis()
                    }
                    if (title.isNotBlank()) {
                        tasks.add(Task(id, title, description, categoryId, isCompleted, reminderTime, repeatType, createdAt))
                    }
                }
            }

            val subArray = when {
                root.has("subtasks") -> root.optJSONArray("subtasks")
                root.has("c") -> root.optJSONArray("c")
                else -> null
            }
            if (subArray != null) {
                for (i in 0 until subArray.length()) {
                    val obj = subArray.getJSONObject(i)
                    val id = if (obj.has("id")) obj.optInt("id", 0) else obj.optInt("a", 0)
                    val taskId = if (obj.has("taskId")) obj.optInt("taskId", 0) else obj.optInt("b", 0)
                    val title = if (obj.has("title")) obj.optString("title", "") else obj.optString("c", "")
                    val isCompleted = if (obj.has("isCompleted")) obj.optBoolean("isCompleted", false) else obj.optBoolean("d", false)
                    if (title.isNotBlank()) {
                        subtasks.add(Subtask(id, taskId, title, isCompleted))
                    }
                }
            }

            if (categories.isNotEmpty() || tasks.isNotEmpty() || subtasks.isNotEmpty()) {
                return BackupData(categories, tasks, subtasks)
            }
        } catch (_: Exception) {
        }

        return try {
            backupAdapter.fromJson(json)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun importFromJson(context: Context, json: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val data = parseBackupJson(json) ?: return@withContext Result.failure(IllegalArgumentException("Invalid backup format"))
            val db = AppDatabase.getDatabase(context)
            val dao = db.todoDao()

            db.withTransaction {
                data.categories.forEach { cat ->
                    val existing = dao.getCategoryByName(cat.name)
                    if (existing == null) {
                        dao.insertCategory(cat)
                    } else {
                        dao.updateCategory(existing.copy(colorHex = cat.colorHex, orderIndex = cat.orderIndex))
                    }
                }
                data.tasks.forEach { task ->
                    dao.insertTask(task)
                }
                data.subtasks.forEach { sub ->
                    dao.insertSubtask(sub)
                }
            }

            val now = System.currentTimeMillis()
            data.tasks.forEach { task ->
                if (!task.isCompleted && task.reminderTime != null && task.reminderTime > now) {
                    ReminderScheduler.schedule(context, task)
                }
            }

            TodoWidgetUpdater.refreshAll(context)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
