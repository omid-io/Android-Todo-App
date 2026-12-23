package com.example.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.MainActivity
import com.example.R
import com.example.data.AppDatabase
import com.example.util.toPersianDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TaskChecklistWidget : GlanceAppWidget() {

    companion object {
        private val SMALL_SIZE = DpSize(140.dp, 110.dp)
        private val LARGE_SIZE = DpSize(240.dp, 220.dp)
        val SUBTASK_ID_KEY = ActionParameters.Key<Int>("subtask_id")
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL_SIZE, LARGE_SIZE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = try {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        } catch (_: Exception) {
            -1
        }

        val prefs = context.getSharedPreferences("todo_prefs", Context.MODE_PRIVATE)
        val isDark = prefs.getBoolean("dark_theme", false)
        val selectedTaskId = WidgetPreferences.getTaskId(context, appWidgetId)

        val (task, subtasks, accentColor) = withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).todoDao()
            val foundTask = if (selectedTaskId != -1) dao.getTaskById(selectedTaskId) else null
            val foundSubs = if (foundTask != null) {
                dao.getAllSubtasksList().filter { it.taskId == foundTask.id }
            } else {
                emptyList()
            }
            val category = foundTask?.let { dao.getCategoryById(it.categoryId) }
            val color = try {
                Color(android.graphics.Color.parseColor(category?.colorHex ?: "#4F46E5"))
            } catch (_: Exception) {
                Color(0xFF4F46E5)
            }
            Triple(foundTask, foundSubs, color)
        }

        val bgColor = if (isDark) Color(0xFF0F172A) else Color(0xFFF8FAFC)
        val cardColor = if (isDark) Color(0xFF1E293B) else Color(0xFFFFFFFF)
        val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
        val subtleColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

        val openTaskIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (task != null) {
                putExtra(WidgetPreferences.EXTRA_EDIT_TASK_ID, task.id)
            }
        }

        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(bgColor))
                    .cornerRadius(20.dp)
                    .padding(12.dp)
            ) {
                if (task == null) {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = context.getString(R.string.widget_task_not_found),
                            style = TextStyle(
                                color = ColorProvider(subtleColor),
                                fontSize = 11.sp
                            )
                        )
                    }
                } else {
                    val doneCount = subtasks.count { it.isCompleted }
                    val percent = if (subtasks.isNotEmpty()) (doneCount * 100) / subtasks.size else (if (task.isCompleted) 100 else 0)

                    Row(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .clickable(actionStartActivity(openTaskIntent)),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = GlanceModifier
                                .size(8.dp)
                                .cornerRadius(4.dp)
                                .background(ColorProvider(accentColor))
                        ) {}
                        Spacer(modifier = GlanceModifier.width(6.dp))
                        Text(
                            text = task.title,
                            style = TextStyle(
                                color = ColorProvider(textColor),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1,
                            modifier = GlanceModifier.defaultWeight()
                        )
                        Spacer(modifier = GlanceModifier.width(6.dp))
                        Text(
                            text = "${percent.toPersianDigits()}%",
                            style = TextStyle(
                                color = ColorProvider(accentColor),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }

                    Spacer(modifier = GlanceModifier.height(6.dp))

                    if (subtasks.isEmpty()) {
                        Row(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .background(ColorProvider(cardColor))
                                .cornerRadius(10.dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .clickable(
                                    actionRunCallback<ToggleTaskWidgetAction>(
                                        actionParametersOf(CategoryTodoWidget.TASK_ID_KEY to task.id)
                                    )
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (task.isCompleted) "✓" else "○",
                                style = TextStyle(
                                    color = ColorProvider(accentColor),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            Spacer(modifier = GlanceModifier.width(8.dp))
                            Text(
                                text = context.getString(R.string.widget_tap_to_toggle),
                                style = TextStyle(
                                    color = ColorProvider(subtleColor),
                                    fontSize = 11.sp
                                )
                            )
                        }
                    } else {
                        LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                            items(subtasks, itemId = { it.id.toLong() }) { sub ->
                                Column(modifier = GlanceModifier.fillMaxWidth()) {
                                    Row(
                                        modifier = GlanceModifier
                                            .fillMaxWidth()
                                            .background(ColorProvider(cardColor))
                                            .cornerRadius(8.dp)
                                            .padding(horizontal = 8.dp, vertical = 5.dp)
                                            .clickable(
                                                actionRunCallback<ToggleSubtaskWidgetAction>(
                                                    actionParametersOf(SUBTASK_ID_KEY to sub.id)
                                                )
                                            ),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (sub.isCompleted) "✓" else "○",
                                            style = TextStyle(
                                                color = ColorProvider(if (sub.isCompleted) accentColor else subtleColor),
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        )
                                        Spacer(modifier = GlanceModifier.width(6.dp))
                                        Text(
                                            text = sub.title,
                                            style = TextStyle(
                                                color = ColorProvider(if (sub.isCompleted) subtleColor else textColor),
                                                fontSize = 11.sp,
                                                textDecoration = if (sub.isCompleted) TextDecoration.LineThrough else TextDecoration.None
                                            ),
                                            maxLines = 1,
                                            modifier = GlanceModifier.defaultWeight()
                                        )
                                    }
                                    Spacer(modifier = GlanceModifier.height(4.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

class ToggleSubtaskWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val subtaskId = parameters[TaskChecklistWidget.SUBTASK_ID_KEY] ?: return
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).todoDao()
            val sub = dao.getAllSubtasksList().find { it.id == subtaskId } ?: return@withContext
            dao.updateSubtask(sub.copy(isCompleted = !sub.isCompleted))
            TodoWidgetUpdater.refreshAll(context)
        }
    }
}

class TaskChecklistWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TaskChecklistWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        appWidgetIds.forEach { WidgetPreferences.clearWidget(context, it) }
    }
}
