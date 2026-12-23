package com.example.widget

import android.content.Context

object WidgetPreferences {
    private const val PREFS_NAME = "todo_widget_prefs"
    private const val KEY_CATEGORY_PREFIX = "widget_cat_"
    private const val KEY_TASK_PREFIX = "widget_task_"

    const val ALL_CATEGORIES_ID = -100

    const val EXTRA_OPEN_ADD_TASK = "extra_open_add_task"
    const val EXTRA_CATEGORY_ID = "extra_category_id"
    const val EXTRA_EDIT_TASK_ID = "extra_edit_task_id"

    fun setCategoryId(context: Context, appWidgetId: Int, categoryId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CATEGORY_PREFIX + appWidgetId, categoryId)
            .apply()
    }

    fun getCategoryId(context: Context, appWidgetId: Int): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_CATEGORY_PREFIX + appWidgetId, ALL_CATEGORIES_ID)
    }

    fun setTaskId(context: Context, appWidgetId: Int, taskId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_TASK_PREFIX + appWidgetId, taskId)
            .apply()
    }

    fun getTaskId(context: Context, appWidgetId: Int): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_TASK_PREFIX + appWidgetId, -1)
    }

    fun clearWidget(context: Context, appWidgetId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_CATEGORY_PREFIX + appWidgetId)
            .remove(KEY_TASK_PREFIX + appWidgetId)
            .apply()
    }
}
