package com.example.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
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
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.MainActivity
import com.example.R
import com.example.data.AppDatabase
import com.example.util.JalaliCalendar
import com.example.util.ReminderScheduler
import com.example.util.toPersianDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CategoryTodoWidget : GlanceAppWidget() {

    companion object {
        private val SMALL_SIZE = DpSize(140.dp, 110.dp)
        private val MEDIUM_SIZE = DpSize(240.dp, 140.dp)
        private val LARGE_SIZE = DpSize(260.dp, 260.dp)
        val TASK_ID_KEY = ActionParameters.Key<Int>("task_id")
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(SMALL_SIZE, MEDIUM_SIZE, LARGE_SIZE)
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = try {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        } catch (_: Exception) {
            -1
        }

        val prefs = context.getSharedPreferences("todo_prefs", Context.MODE_PRIVATE)
        val isDark = prefs.getBoolean("dark_theme", false)
        val selectedCategoryId = WidgetPreferences.getCategoryId(context, appWidgetId)

        val (headerTitle, accentColor, activeTasks) = withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).todoDao()
            val categories = dao.getCategoriesList()
            val allTasks = dao.getAllTasksList().filter { !it.isCompleted }

            if (selectedCategoryId == WidgetPreferences.ALL_CATEGORIES_ID) {
                Triple(
                    context.getString(R.string.widget_all_tasks),
                    Color(0xFF4F46E5),
                    allTasks
                )
            } else {
                val category = categories.find { it.id == selectedCategoryId }
                val parsed = try {
                    Color(android.graphics.Color.parseColor(category?.colorHex ?: "#4F46E5"))
                } catch (_: Exception) {
                    Color(0xFF4F46E5)
                }
                val filtered = allTasks.filter { it.categoryId == selectedCategoryId }
                Triple(
                    category?.name ?: context.getString(R.string.widget_all_tasks),
                    parsed,
                    filtered
                )
            }
        }

        val bgColor = if (isDark) Color(0xFF0F172A) else Color(0xFFF8FAFC)
        val cardColor = if (isDark) Color(0xFF1E293B) else Color(0xFFFFFFFF)
        val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
        val subtleColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
        val dateStr = JalaliCalendar.formatShamsiDateShort(System.currentTimeMillis())
        val timeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())

        val addTaskIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(WidgetPreferences.EXTRA_OPEN_ADD_TASK, true)
            if (selectedCategoryId != WidgetPreferences.ALL_CATEGORIES_ID) {
                putExtra(WidgetPreferences.EXTRA_CATEGORY_ID, selectedCategoryId)
            }
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        provideContent {
            val size = LocalSize.current
            val showDate = size.width >= MEDIUM_SIZE.width

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(bgColor))
                    .cornerRadius(20.dp)
                    .padding(12.dp)
            ) {
                // Header
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = GlanceModifier
                            .size(10.dp)
                            .cornerRadius(5.dp)
                            .background(ColorProvider(accentColor))
                    ) {}
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    Column(
                        modifier = GlanceModifier
                            .defaultWeight()
                            .clickable(actionStartActivity(openAppIntent))
                    ) {
                        Text(
                            text = headerTitle,
                            style = TextStyle(
                                color = ColorProvider(textColor),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                        if (showDate) {
                            Text(
                                text = "$dateStr • ${activeTasks.size.toPersianDigits()}",
                                style = TextStyle(
                                    color = ColorProvider(subtleColor),
                                    fontSize = 10.sp
                                ),
                                maxLines = 1
                            )
                        }
                    }
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    Box(
                        modifier = GlanceModifier
                            .size(28.dp)
                            .cornerRadius(14.dp)
                            .background(ColorProvider(accentColor))
                            .clickable(actionStartActivity(addTaskIntent)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "+",
                            style = TextStyle(
                                color = ColorProvider(Color.White),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }

                Spacer(modifier = GlanceModifier.height(8.dp))

                if (activeTasks.isEmpty()) {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = context.getString(R.string.widget_no_tasks),
                            style = TextStyle(
                                color = ColorProvider(subtleColor),
                                fontSize = 11.sp
                            )
                        )
                    }
                } else {
                    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                        items(activeTasks, itemId = { it.id.toLong() }) { task ->
                            val editIntent = Intent(context, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                putExtra(WidgetPreferences.EXTRA_EDIT_TASK_ID, task.id)
                            }
                            Column(modifier = GlanceModifier.fillMaxWidth()) {
                                Row(
                                    modifier = GlanceModifier
                                        .fillMaxWidth()
                                        .background(ColorProvider(cardColor))
                                        .cornerRadius(10.dp)
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = GlanceModifier
                                            .size(22.dp)
                                            .cornerRadius(11.dp)
                                            .background(ColorProvider(accentColor.copy(alpha = 0.16f)))
                                            .clickable(
                                                actionRunCallback<ToggleTaskWidgetAction>(
                                                    actionParametersOf(TASK_ID_KEY to task.id)
                                                )
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "○",
                                            style = TextStyle(
                                                color = ColorProvider(accentColor),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        )
                                    }
                                    Spacer(modifier = GlanceModifier.width(8.dp))
                                    Column(
                                        modifier = GlanceModifier
                                            .defaultWeight()
                                            .clickable(actionStartActivity(editIntent))
                                    ) {
                                        Text(
                                            text = task.title,
                                            style = TextStyle(
                                                color = ColorProvider(textColor),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium
                                            ),
                                            maxLines = 1
                                        )
                                        task.reminderTime?.let { rt ->
                                            Text(
                                                text = "⏰ ${timeFormatter.format(Date(rt)).toPersianDigits()}",
                                                style = TextStyle(
                                                    color = ColorProvider(subtleColor),
                                                    fontSize = 9.sp
                                                ),
                                                maxLines = 1
                                            )
                                        }
                                    }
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

class ToggleTaskWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val taskId = parameters[CategoryTodoWidget.TASK_ID_KEY] ?: return
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).todoDao()
            val task = dao.getTaskById(taskId) ?: return@withContext
            val updated = task.copy(isCompleted = !task.isCompleted)
            dao.updateTask(updated)
            if (updated.isCompleted) {
                ReminderScheduler.cancel(context, task.id)
            } else if (updated.reminderTime != null) {
                ReminderScheduler.schedule(context, updated)
            }
            TodoWidgetUpdater.refreshAll(context)
        }
    }
}

class CategoryTodoWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CategoryTodoWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        appWidgetIds.forEach { WidgetPreferences.clearWidget(context, it) }
    }
}
