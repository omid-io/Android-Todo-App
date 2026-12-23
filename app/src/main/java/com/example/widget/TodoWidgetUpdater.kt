package com.example.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object TodoWidgetUpdater {

    suspend fun refreshAll(context: Context) {
        val appContext = context.applicationContext
        try {
            CategoryTodoWidget().updateAll(appContext)
        } catch (_: Exception) {
        }
        try {
            TaskChecklistWidget().updateAll(appContext)
        } catch (_: Exception) {
        }
    }

    fun refreshAllAsync(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            refreshAll(appContext)
        }
    }
}
