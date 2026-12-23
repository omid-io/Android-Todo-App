package com.example.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import com.example.R
import com.example.data.AppDatabase
import com.example.data.Category
import com.example.data.Task
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WidgetConfigActivity : ComponentActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)
        val isChecklistWidget = info?.provider?.className == TaskChecklistWidgetReceiver::class.java.name
        val prefs = getSharedPreferences("todo_prefs", Context.MODE_PRIVATE)
        val isDark = prefs.getBoolean("dark_theme", false)

        setContent {
            MyApplicationTheme(darkTheme = isDark) {
                var categories by remember { mutableStateOf<List<Category>>(emptyList()) }
                var tasks by remember { mutableStateOf<List<Task>>(emptyList()) }

                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) {
                        val dao = AppDatabase.getDatabase(this@WidgetConfigActivity).todoDao()
                        categories = dao.getCategoriesList()
                        tasks = dao.getAllTasksList().filter { !it.isCompleted }
                    }
                }

                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp)
                    ) {
                        Text(
                            text = stringResource(
                                if (isChecklistWidget) R.string.widget_config_task_title
                                else R.string.widget_config_category_title
                            ),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        if (!isChecklistWidget) {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                item {
                                    ConfigRow(
                                        title = stringResource(R.string.widget_all_tasks),
                                        dotColor = MaterialTheme.colorScheme.primary,
                                        onClick = { saveCategoryAndFinish(WidgetPreferences.ALL_CATEGORIES_ID) }
                                    )
                                }
                                items(categories, key = { it.id }) { cat ->
                                    val dotColor = try {
                                        Color(android.graphics.Color.parseColor(cat.colorHex))
                                    } catch (_: Exception) {
                                        MaterialTheme.colorScheme.primary
                                    }
                                    ConfigRow(
                                        title = cat.name,
                                        dotColor = dotColor,
                                        onClick = { saveCategoryAndFinish(cat.id) }
                                    )
                                }
                            }
                        } else {
                            if (tasks.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.widget_no_tasks),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(tasks, key = { it.id }) { task ->
                                        ConfigRow(
                                            title = task.title,
                                            dotColor = MaterialTheme.colorScheme.primary,
                                            onClick = { saveTaskAndFinish(task.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun saveCategoryAndFinish(categoryId: Int) {
        WidgetPreferences.setCategoryId(this, appWidgetId, categoryId)
        lifecycleScope.launch {
            val glanceId = try {
                GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            } catch (_: Exception) {
                null
            }
            if (glanceId != null) {
                CategoryTodoWidget().update(this@WidgetConfigActivity, glanceId)
            }
            finishWithSuccess()
        }
    }

    private fun saveTaskAndFinish(taskId: Int) {
        WidgetPreferences.setTaskId(this, appWidgetId, taskId)
        lifecycleScope.launch {
            val glanceId = try {
                GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            } catch (_: Exception) {
                null
            }
            if (glanceId != null) {
                TaskChecklistWidget().update(this@WidgetConfigActivity, glanceId)
            }
            finishWithSuccess()
        }
    }

    private fun finishWithSuccess() {
        val resultValue = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_OK, resultValue)
        finish()
    }
}

@androidx.compose.runtime.Composable
private fun ConfigRow(
    title: String,
    dotColor: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
