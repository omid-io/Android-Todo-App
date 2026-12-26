package com.example.ui

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.Keep
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.AppDatabase
import com.example.data.Category
import com.example.data.Subtask
import com.example.data.Task
import com.example.data.TodoRepository
import com.example.util.BackupData
import com.example.util.BackupHelper
import com.example.util.GoogleDriveBackupManager
import com.example.util.JalaliCalendar
import com.example.util.ReminderScheduler
import com.example.util.SoundManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TodoViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: TodoRepository
    private val sharedPrefs = application.getSharedPreferences("todo_prefs", Context.MODE_PRIVATE)

    private val _isDarkTheme = MutableStateFlow(false)
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    private val _appLanguage = MutableStateFlow("system")
    val appLanguage: StateFlow<String> = _appLanguage.asStateFlow()

    val categories: StateFlow<List<Category>>
    val tasks: StateFlow<List<Task>>
    val subtasks: StateFlow<List<Subtask>>

    init {
        val database = AppDatabase.getDatabase(application)
        repository = TodoRepository(database.todoDao(), application)

        categories = repository.categories.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        tasks = repository.tasks.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        subtasks = repository.subtasks.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        _isDarkTheme.value = sharedPrefs.getBoolean("dark_theme", false)
        _appLanguage.value = sharedPrefs.getString("app_language", "system") ?: "system"
        viewModelScope.launch {
            repository.seedDefaultCategoriesIfEmpty()
        }
    }

    fun toggleTheme() {
        SoundManager.playTap()
        val newValue = !_isDarkTheme.value
        _isDarkTheme.value = newValue
        sharedPrefs.edit().putBoolean("dark_theme", newValue).apply()
    }

    fun setLanguage(language: String) {
        SoundManager.playTap()
        _appLanguage.value = language
        sharedPrefs.edit().putString("app_language", language).apply()
    }

    fun addTask(
        title: String,
        description: String,
        categoryId: Int,
        reminderTime: Long?,
        repeatType: String?,
        subtasksList: List<String>
    ) {
        viewModelScope.launch {
            val task = Task(
                title = title,
                description = description,
                categoryId = categoryId,
                reminderTime = reminderTime,
                repeatType = repeatType
            )
            repository.insertTask(task, subtasksList)
        }
    }

    fun editTask(
        taskId: Int,
        title: String,
        description: String,
        categoryId: Int,
        reminderTime: Long?,
        repeatType: String?,
        subtasksList: List<Subtask>
    ) {
        viewModelScope.launch {
            val existingTask = tasks.value.find { it.id == taskId } ?: return@launch
            val updatedTask = existingTask.copy(
                title = title,
                description = description,
                categoryId = categoryId,
                reminderTime = reminderTime,
                repeatType = repeatType
            )
            repository.updateTask(updatedTask)

            val oldSubtasks = subtasks.value.filter { it.taskId == taskId }
            val newIds = subtasksList.map { it.id }.filter { it != 0 }.toSet()

            for (old in oldSubtasks) {
                if (old.id !in newIds) {
                    repository.deleteSubtask(old)
                }
            }

            for (newSub in subtasksList) {
                if (newSub.id == 0) {
                    repository.insertSubtask(newSub)
                } else {
                    val old = oldSubtasks.find { it.id == newSub.id }
                    if (old != null && old.title != newSub.title) {
                        repository.updateSubtask(newSub)
                    }
                }
            }
        }
    }

    fun updateTask(task: Task) {
        viewModelScope.launch {
            repository.updateTask(task)
        }
    }

    fun toggleTaskCompleted(task: Task) {
        viewModelScope.launch {
            repository.toggleTaskCompleted(task)
        }
    }

    private var lastDeletedTask: Pair<Task, List<Subtask>>? = null

    fun deleteTask(task: Task) {
        viewModelScope.launch {
            val taskSubs = subtasks.value.filter { it.taskId == task.id }
            lastDeletedTask = task to taskSubs
            repository.deleteTask(task)
        }
    }

    fun undoDeleteTask() {
        val snapshot = lastDeletedTask ?: return
        lastDeletedTask = null
        viewModelScope.launch {
            val (task, subs) = snapshot
            repository.insertTask(task.copy(id = 0), subs.map { it.title })
        }
    }

    fun addSubtask(taskId: Int, title: String) {
        viewModelScope.launch {
            val sub = Subtask(taskId = taskId, title = title)
            repository.insertSubtask(sub)
        }
    }

    fun toggleSubtaskCompleted(subtask: Subtask) {
        viewModelScope.launch {
            repository.toggleSubtaskCompleted(subtask)
        }
    }

    fun deleteSubtask(subtask: Subtask) {
        viewModelScope.launch {
            repository.deleteSubtask(subtask)
        }
    }

    fun addCategory(name: String, colorHex: String) {
        viewModelScope.launch {
            val cat = Category(name = name, colorHex = colorHex)
            repository.insertCategory(cat)
            SoundManager.playTap()
        }
    }

    fun updateCategory(category: Category) {
        viewModelScope.launch {
            repository.updateCategory(category)
            SoundManager.playTap()
        }
    }


    fun updateAllCategoryOrders(orderedList: List<Category>) {
        viewModelScope.launch {
            val updated = orderedList.mapIndexed { i, cat ->
                cat.copy(orderIndex = i)
            }
            repository.updateCategories(updated)
        }
    }

    fun reorderCategories(fromIndex: Int, toIndex: Int) {
        viewModelScope.launch {
            val list = categories.value.filter { it.id != -1 }.toMutableList()
            if (fromIndex in list.indices && toIndex in list.indices && fromIndex != toIndex) {
                val item = list.removeAt(fromIndex)
                list.add(toIndex, item)
                val updated = list.mapIndexed { i, cat ->
                    cat.copy(orderIndex = i)
                }
                repository.updateCategories(updated)
                SoundManager.playTap()
            }
        }
    }

    fun deleteCategory(category: Category) {
        viewModelScope.launch {
            repository.deleteCategory(category)
        }
    }

    // --- Backup & Restore (Local + Google Drive) ---
    fun exportBackup() {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val json = BackupHelper.exportToJson(app)
                
                val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "MyTasks_Backup_$timeStamp.json"
                
                withContext(Dispatchers.IO) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val contentValues = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                        val resolver = app.contentResolver
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                            ?: throw Exception("Failed to create MediaStore entry in Downloads")
                        resolver.openOutputStream(uri)?.use { stream ->
                            stream.write(json.toByteArray(Charsets.UTF_8))
                        }
                    } else {
                        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        if (!downloadsDir.exists()) downloadsDir.mkdirs()
                        val file = File(downloadsDir, fileName)
                        file.writeText(json, Charsets.UTF_8)
                    }
                }
                
                SoundManager.playSuccess()
                Toast.makeText(
                    app,
                    "${app.getString(R.string.backup_success)}\n$fileName",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(getApplication(), getApplication<Application>().getString(R.string.backup_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun importBackup(json: String) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = BackupHelper.importFromJson(app, json)
            if (result.isSuccess) {
                SoundManager.playSuccess()
                Toast.makeText(app, app.getString(R.string.restore_success), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(app, app.getString(R.string.restore_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val _isDriveBusy = MutableStateFlow(false)
    val isDriveBusy: StateFlow<Boolean> = _isDriveBusy.asStateFlow()

    private val _lastDriveBackupAt = MutableStateFlow(GoogleDriveBackupManager.getLastBackupAt(application))
    val lastDriveBackupAt: StateFlow<Long> = _lastDriveBackupAt.asStateFlow()

    private val _isDriveAutoBackupEnabled = MutableStateFlow(GoogleDriveBackupManager.isAutoBackupEnabled(application))
    val isDriveAutoBackupEnabled: StateFlow<Boolean> = _isDriveAutoBackupEnabled.asStateFlow()

    fun setDriveAutoBackupEnabled(enabled: Boolean) {
        val app = getApplication<Application>()
        GoogleDriveBackupManager.setAutoBackupEnabled(app, enabled)
        _isDriveAutoBackupEnabled.value = enabled
    }

    fun performDriveBackupWithToken(accessToken: String) {
        if (_isDriveBusy.value) return
        val app = getApplication<Application>()
        _isDriveBusy.value = true
        viewModelScope.launch {
            val res = GoogleDriveBackupManager.uploadBackup(app, accessToken)
            _isDriveBusy.value = false
            if (res.isSuccess) {
                _lastDriveBackupAt.value = res.getOrDefault(System.currentTimeMillis())
                SoundManager.playSuccess()
                Toast.makeText(app, app.getString(R.string.gdrive_backup_success), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(app, app.getString(R.string.gdrive_backup_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun performDriveRestoreWithToken(accessToken: String) {
        if (_isDriveBusy.value) return
        val app = getApplication<Application>()
        _isDriveBusy.value = true
        viewModelScope.launch {
            val res = GoogleDriveBackupManager.restoreBackup(app, accessToken)
            _isDriveBusy.value = false
            if (res.isSuccess) {
                SoundManager.playSuccess()
                Toast.makeText(app, app.getString(R.string.gdrive_restore_success), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(app, app.getString(R.string.gdrive_restore_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val _updateCheckResult = MutableStateFlow<UpdateCheckResult?>(null)
    val updateCheckResult: StateFlow<UpdateCheckResult?> = _updateCheckResult.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _isSyncingCloud = MutableStateFlow(false)
    val isSyncingCloud: StateFlow<Boolean> = _isSyncingCloud.asStateFlow()

    private val _cloudServerUrl = MutableStateFlow(com.example.util.CloudSyncManager.getServerUrl(application))
    val cloudServerUrl: StateFlow<String> = _cloudServerUrl.asStateFlow()

    private val _cloudApiToken = MutableStateFlow(com.example.util.CloudSyncManager.getApiToken(application))
    val cloudApiToken: StateFlow<String> = _cloudApiToken.asStateFlow()

    private val _cloudWebPin = MutableStateFlow(com.example.util.CloudSyncManager.getWebPin(application))
    val cloudWebPin: StateFlow<String> = _cloudWebPin.asStateFlow()

    private val _cloudWebPinDirty = MutableStateFlow(com.example.util.CloudSyncManager.isWebPinDirty(application))
    val cloudWebPinDirty: StateFlow<Boolean> = _cloudWebPinDirty.asStateFlow()

    private val _lastCloudSyncAt = MutableStateFlow(com.example.util.CloudSyncManager.getLastSyncAt(application))
    val lastCloudSyncAt: StateFlow<Long> = _lastCloudSyncAt.asStateFlow()

    private val _isCloudAutoSyncEnabled = MutableStateFlow(com.example.util.CloudSyncManager.isAutoSyncEnabled(application))
    val isCloudAutoSyncEnabled: StateFlow<Boolean> = _isCloudAutoSyncEnabled.asStateFlow()

    private val _cloudServerInfo = MutableStateFlow<com.example.util.CloudServerInfo?>(null)
    val cloudServerInfo: StateFlow<com.example.util.CloudServerInfo?> = _cloudServerInfo.asStateFlow()

    private val _cloudLastError = MutableStateFlow<String?>(null)
    val cloudLastError: StateFlow<String?> = _cloudLastError.asStateFlow()

    private val _pendingIncomingSyncPayload = MutableStateFlow<com.example.util.SyncSharePayload?>(null)
    val pendingIncomingSyncPayload: StateFlow<com.example.util.SyncSharePayload?> = _pendingIncomingSyncPayload.asStateFlow()

    private val _pendingCfOAuthCode = MutableStateFlow<Pair<String, String?>?>(null)
    val pendingCfOAuthCode: StateFlow<Pair<String, String?>?> = _pendingCfOAuthCode.asStateFlow()

    fun setIncomingSyncPayload(payload: com.example.util.SyncSharePayload?) {
        _pendingIncomingSyncPayload.value = payload
    }

    fun setPendingCfOAuthCode(code: String?, state: String?) {
        _pendingCfOAuthCode.value = if (!code.isNullOrBlank()) (code to state) else null
    }

    fun setCloudAutoSyncEnabled(enabled: Boolean) {
        val app = getApplication<Application>()
        com.example.util.CloudSyncManager.setAutoSyncEnabled(app, enabled)
        _isCloudAutoSyncEnabled.value = enabled
    }

    fun disconnectCloudSync() {
        val app = getApplication<Application>()
        com.example.util.CloudSyncManager.disconnect(app)
        _cloudServerUrl.value = ""
        _cloudApiToken.value = ""
        _cloudWebPin.value = ""
        _cloudWebPinDirty.value = false
        _lastCloudSyncAt.value = 0L
        _cloudServerInfo.value = null
        _cloudLastError.value = null
        Toast.makeText(app, app.getString(R.string.cloud_sync_disconnected), Toast.LENGTH_SHORT).show()
    }

    fun refreshCloudServerInfo() {
        val app = getApplication<Application>()
        if (!com.example.util.CloudSyncManager.isConfigured(app)) return
        viewModelScope.launch {
            val res = com.example.util.CloudSyncManager.fetchServerInfo(app)
            if (res.isSuccess) {
                _cloudServerInfo.value = res.getOrNull()
                _cloudLastError.value = null
            } else {
                _cloudLastError.value = res.exceptionOrNull()?.message
            }
        }
    }

    fun setCloudWebPin(pin: String) {
        val app = getApplication<Application>()
        val clean = pin.trim()
        if (clean.length < 4) return
        com.example.util.CloudSyncManager.setWebPin(app, clean)
        _cloudWebPin.value = clean
        _cloudWebPinDirty.value = true
        if (com.example.util.CloudSyncManager.isConfigured(app)) {
            viewModelScope.launch {
                val res = com.example.util.CloudSyncManager.pushWebPinIfNeeded(app)
                if (res.isSuccess) {
                    _cloudWebPinDirty.value = com.example.util.CloudSyncManager.isWebPinDirty(app)
                    Toast.makeText(app, app.getString(R.string.cloud_web_pin_saved_synced), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(app, app.getString(R.string.cloud_web_pin_saved_pending), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun syncWithCloud(serverUrl: String, apiToken: String, onComplete: ((Boolean) -> Unit)? = null) {
        if (_isSyncingCloud.value) return
        val app = getApplication<Application>()
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanToken = apiToken.trim()
        if (!cleanUrl.startsWith("http") || cleanToken.isBlank()) {
            _cloudLastError.value = app.getString(R.string.cloud_sync_not_configured)
            Toast.makeText(app, app.getString(R.string.cloud_sync_not_configured), Toast.LENGTH_SHORT).show()
            onComplete?.invoke(false)
            return
        }
        _isSyncingCloud.value = true
        _cloudLastError.value = null
        viewModelScope.launch {
            val testRes = com.example.util.CloudSyncManager.testConnection(cleanUrl, cleanToken)
            if (testRes.isFailure) {
                _isSyncingCloud.value = false
                _cloudLastError.value = testRes.exceptionOrNull()?.message ?: app.getString(R.string.cloud_sync_failed)
                Toast.makeText(app, app.getString(R.string.cloud_sync_failed), Toast.LENGTH_LONG).show()
                onComplete?.invoke(false)
                return@launch
            }
            com.example.util.CloudSyncManager.saveConfig(app, cleanUrl, cleanToken)
            val pin = com.example.util.CloudSyncManager.ensureWebPin(app)
            _cloudWebPin.value = pin
            _cloudServerUrl.value = cleanUrl
            _cloudApiToken.value = cleanToken
            _cloudServerInfo.value = testRes.getOrNull()

            com.example.util.CloudSyncManager.pushWebPinIfNeeded(app, cleanUrl, cleanToken)
            _cloudWebPinDirty.value = com.example.util.CloudSyncManager.isWebPinDirty(app)

            val result = com.example.util.CloudSyncManager.syncNow(app)
            _isSyncingCloud.value = false
            if (result.isSuccess) {
                _lastCloudSyncAt.value = com.example.util.CloudSyncManager.getLastSyncAt(app)
                _cloudLastError.value = null
                refreshCloudServerInfo()
                SoundManager.playSuccess()
                Toast.makeText(app, app.getString(R.string.cloud_sync_success), Toast.LENGTH_SHORT).show()
                onComplete?.invoke(true)
            } else {
                _cloudLastError.value = result.exceptionOrNull()?.message ?: app.getString(R.string.cloud_sync_failed)
                Toast.makeText(app, app.getString(R.string.cloud_sync_failed), Toast.LENGTH_LONG).show()
                onComplete?.invoke(false)
            }
        }
    }

    fun applyProvisionedCloudSync(serverUrl: String, apiToken: String) {
        val app = getApplication<Application>()
        val pin = com.example.util.CloudSyncManager.ensureWebPin(app)
        _cloudWebPin.value = pin
        _cloudWebPinDirty.value = com.example.util.CloudSyncManager.isWebPinDirty(app)
        syncWithCloud(serverUrl, apiToken)
    }

    fun clearUpdateResult() {
        _updateCheckResult.value = null
    }

    fun checkForUpdates(isManual: Boolean = true) {
        if (_isCheckingUpdate.value) return
        _isCheckingUpdate.value = true
        _updateCheckResult.value = null

        viewModelScope.launch(Dispatchers.IO) {
            var connection: java.net.HttpURLConnection? = null
            try {
                val currentVersionName = com.example.BuildConfig.VERSION_NAME
                val url = java.net.URL("https://api.github.com/repos/omid-io/Android-Todo-App/releases/latest")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "MyTasks-Android-App")
                    setRequestProperty("Accept", "application/vnd.github.v3+json")
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                connection = conn

                if (conn.responseCode == 200) {
                    val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(responseText)
                    val tagName = json.optString("tag_name", "").trim()
                    val remoteVersion = tagName.removePrefix("v").removePrefix("V").trim()
                    val body = json.optString("body", "")
                    val htmlUrl = json.optString("html_url", "https://github.com/omid-io/Android-Todo-App/releases/latest")
                    
                    var apkDownloadUrl = htmlUrl
                    val assets = json.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val assetObj = assets.getJSONObject(i)
                            val name = assetObj.optString("name", "")
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                apkDownloadUrl = assetObj.optString("browser_download_url", htmlUrl)
                                break
                            }
                        }
                    }

                    val isNewer = isVersionGreater(remoteVersion, currentVersionName)
                    withContext(Dispatchers.Main) {
                        _isCheckingUpdate.value = false
                        if (isNewer) {
                            _updateCheckResult.value = UpdateCheckResult.NewVersionAvailable(
                                latestVersion = remoteVersion,
                                releaseNotes = body,
                                downloadUrl = apkDownloadUrl
                            )
                        } else {
                            if (isManual) {
                                _updateCheckResult.value = UpdateCheckResult.UpToDate(currentVersionName)
                                Toast.makeText(
                                    getApplication(),
                                    getApplication<Application>().getString(R.string.latest_version_installed, currentVersionName),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        _isCheckingUpdate.value = false
                        if (isManual) {
                            _updateCheckResult.value = UpdateCheckResult.Error("HTTP ${conn.responseCode}")
                            Toast.makeText(
                                getApplication(),
                                getApplication<Application>().getString(R.string.check_update_failed),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    _isCheckingUpdate.value = false
                    if (isManual) {
                        _updateCheckResult.value = UpdateCheckResult.Error(e.localizedMessage ?: "Error")
                        Toast.makeText(
                            getApplication(),
                            getApplication<Application>().getString(R.string.check_update_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun isVersionGreater(remote: String, local: String): Boolean {
        try {
            val remoteParts = remote.split(".").mapNotNull { it.toIntOrNull() }
            val localParts = local.split(".").mapNotNull { it.toIntOrNull() }
            val maxLen = maxOf(remoteParts.size, localParts.size)
            for (i in 0 until maxLen) {
                val r = remoteParts.getOrElse(i) { 0 }
                val l = localParts.getOrElse(i) { 0 }
                if (r > l) return true
                if (r < l) return false
            }
            return false
        } catch (e: Exception) {
            return remote != local
        }
    }
}

sealed class UpdateCheckResult {
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class NewVersionAvailable(
        val latestVersion: String,
        val releaseNotes: String,
        val downloadUrl: String
    ) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}
