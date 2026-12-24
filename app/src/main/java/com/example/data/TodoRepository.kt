package com.example.data

import android.content.Context
import com.example.util.CloudSyncManager
import com.example.util.ReminderScheduler
import com.example.util.SoundManager
import com.example.widget.TodoWidgetUpdater
import kotlinx.coroutines.flow.Flow

class TodoRepository(
    private val todoDao: TodoDao,
    private val context: Context
) {
    val categories: Flow<List<Category>> = todoDao.getCategories()
    val tasks: Flow<List<Task>> = todoDao.getTasks()
    val subtasks: Flow<List<Subtask>> = todoDao.getSubtasks()

    suspend fun getCategoriesList(): List<Category> {
        return todoDao.getCategoriesList()
    }

    suspend fun getAllTasksList(): List<Task> {
        return todoDao.getAllTasksList()
    }

    suspend fun getAllSubtasksList(): List<Subtask> {
        return todoDao.getAllSubtasksList()
    }

    suspend fun insertTaskDirectly(task: Task) {
        todoDao.insertTask(task)
    }

    suspend fun insertCategory(category: Category): Long {
        val existing = todoDao.getCategoryByName(category.name)
        val id = existing?.id?.toLong() ?: todoDao.insertCategory(category)
        TodoWidgetUpdater.refreshAllAsync(context)
        return id
    }

    suspend fun updateCategory(category: Category) {
        todoDao.updateCategory(category)
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun updateCategories(categories: List<Category>) {
        todoDao.updateCategories(categories)
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun deleteCategory(category: Category) {
        val catTasks = todoDao.getAllTasksList().filter { it.categoryId == category.id }
        val catTaskIds = catTasks.map { it.id }.toSet()
        val catSubs = todoDao.getAllSubtasksList().filter { it.taskId in catTaskIds }
        for (sub in catSubs) {
            CloudSyncManager.recordSubtaskDeleted(context, sub.id)
        }
        for (t in catTasks) {
            CloudSyncManager.recordTaskDeleted(context, t.id)
            ReminderScheduler.cancel(context, t.id)
        }
        CloudSyncManager.recordCategoryDeleted(context, category.id)
        todoDao.deleteSubtasksByCategoryId(category.id)
        todoDao.deleteTasksByCategoryId(category.id)
        todoDao.deleteCategory(category)
        SoundManager.playDelete()
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun insertTask(task: Task, subtasksList: List<String> = emptyList()) {
        val taskId = todoDao.insertTask(task).toInt()
        val createdTask = task.copy(id = taskId)
        
        for (subName in subtasksList) {
            if (subName.isNotBlank()) {
                todoDao.insertSubtask(Subtask(taskId = taskId, title = subName))
            }
        }
        
        if (createdTask.reminderTime != null) {
            ReminderScheduler.schedule(context, createdTask)
        }
        SoundManager.playTap()
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun updateTask(task: Task) {
        todoDao.updateTask(task)
        if (task.isCompleted) {
            ReminderScheduler.cancel(context, task.id)
        } else if (task.reminderTime != null) {
            ReminderScheduler.schedule(context, task)
        } else {
            ReminderScheduler.cancel(context, task.id)
        }
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun toggleTaskCompleted(task: Task) {
        val updated = task.copy(isCompleted = !task.isCompleted)
        todoDao.updateTask(updated)
        
        if (updated.isCompleted) {
            ReminderScheduler.cancel(context, task.id)
            SoundManager.playSuccess()
        } else {
            if (updated.reminderTime != null) {
                ReminderScheduler.schedule(context, updated)
            }
            SoundManager.playTap()
        }
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun deleteTask(task: Task) {
        val taskSubs = todoDao.getAllSubtasksList().filter { it.taskId == task.id }
        for (sub in taskSubs) {
            CloudSyncManager.recordSubtaskDeleted(context, sub.id)
        }
        CloudSyncManager.recordTaskDeleted(context, task.id)
        todoDao.deleteTask(task)
        todoDao.deleteSubtasksByTaskId(task.id)
        ReminderScheduler.cancel(context, task.id)
        SoundManager.playDelete()
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun insertSubtask(subtask: Subtask) {
        todoDao.insertSubtask(subtask)
        SoundManager.playTap()
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun updateSubtask(subtask: Subtask) {
        todoDao.updateSubtask(subtask)
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun toggleSubtaskCompleted(subtask: Subtask) {
        val updated = subtask.copy(isCompleted = !subtask.isCompleted)
        todoDao.updateSubtask(updated)
        
        if (updated.isCompleted) {
            SoundManager.playSuccess()
        } else {
            SoundManager.playTap()
        }
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun deleteSubtask(subtask: Subtask) {
        CloudSyncManager.recordSubtaskDeleted(context, subtask.id)
        todoDao.deleteSubtask(subtask)
        SoundManager.playDelete()
        TodoWidgetUpdater.refreshAllAsync(context)
    }

    suspend fun seedDefaultCategoriesIfEmpty() {
        val count = todoDao.getCategoryCount()
        if (count == 0) {
            val isPersian = java.util.Locale.getDefault().language.startsWith("fa")
            
            val categoriesToSeed = if (isPersian) {
                listOf(
                    Category(name = "🔴 فوری", colorHex = "#E53935", isDefault = true),
                    Category(name = "🏠 کارهای خانه", colorHex = "#8D6E63", isDefault = true),
                    Category(name = "💻 کاری", colorHex = "#1E88E5", isDefault = true)
                )
            } else {
                listOf(
                    Category(name = "🔴 Urgent", colorHex = "#E53935", isDefault = true),
                    Category(name = "🏠 Household", colorHex = "#8D6E63", isDefault = true),
                    Category(name = "💻 Work", colorHex = "#1E88E5", isDefault = true)
                )
            }

            val catIds = mutableListOf<Long>()
            for (cat in categoriesToSeed) {
                catIds.add(todoDao.insertCategory(cat))
            }

            val cats = todoDao.getCategoriesList()
            if (cats.isNotEmpty()) {
                val catKhoneId = cats.find { it.name.contains("خانه") || it.name.contains("Household") }?.id ?: cats[0].id
                val catKarId = cats.find { it.name.contains("کاری") || it.name.contains("Work") }?.id ?: cats[0].id

                if (isPersian) {
                    val taskId1 = todoDao.insertTask(Task(title = "برنامه ریزی هفته جدید", description = "تنظیم اهداف و بررسی کارهای هفته آینده", categoryId = catKarId))
                    todoDao.insertSubtask(Subtask(taskId = taskId1.toInt(), title = "تعیین اولویت ها"))
                    todoDao.insertSubtask(Subtask(taskId = taskId1.toInt(), title = "ارسال گزارش هفتگی"))

                    todoDao.insertTask(Task(title = "خرید مواد غذایی", description = "شیر، نان، و میوه تازه", categoryId = catKhoneId))
                } else {
                    val taskId1 = todoDao.insertTask(Task(title = "Weekly Planning", description = "Set goals and review upcoming tasks", categoryId = catKarId))
                    todoDao.insertSubtask(Subtask(taskId = taskId1.toInt(), title = "Define priorities"))
                    todoDao.insertSubtask(Subtask(taskId = taskId1.toInt(), title = "Send weekly report"))

                    todoDao.insertTask(Task(title = "Buy Groceries", description = "Milk, bread, and fresh fruits", categoryId = catKhoneId))
                }
            }
        }
    }
}
