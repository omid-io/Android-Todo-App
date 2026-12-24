package com.example.util

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object GoogleDriveBackupManager {

    const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val BACKUP_FILE_NAME = "MyTasks_Backup.json"

    private const val PREFS_NAME = "todo_gdrive_prefs"
    private const val KEY_AUTO_BACKUP = "auto_backup_enabled"
    private const val KEY_LAST_BACKUP_AT = "last_backup_at"
    private const val KEY_LAST_STATUS = "last_status"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoBackupEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_BACKUP, false)

    fun setAutoBackupEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_BACKUP, enabled).apply()
        if (enabled) {
            GoogleDriveBackupWorker.schedule(context)
        } else {
            GoogleDriveBackupWorker.cancel(context)
        }
    }

    fun getLastBackupAt(context: Context): Long =
        prefs(context).getLong(KEY_LAST_BACKUP_AT, 0L)

    fun getLastStatus(context: Context): String =
        prefs(context).getString(KEY_LAST_STATUS, "") ?: ""

    private fun saveStatus(context: Context, status: String, timestamp: Long? = null) {
        val editor = prefs(context).edit().putString(KEY_LAST_STATUS, status)
        if (timestamp != null) editor.putLong(KEY_LAST_BACKUP_AT, timestamp)
        editor.apply()
    }

    fun buildAuthorizationRequest(): AuthorizationRequest {
        return AuthorizationRequest.Builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
    }

    suspend fun authorizeSilently(context: Context): AuthorizationResult =
        suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context)
                .authorize(buildAuthorizationRequest())
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resumeWithException(err)
                }
        }

    suspend fun uploadBackup(context: Context, accessToken: String): Result<Long> =
        withContext(Dispatchers.IO) {
            try {
                val json = BackupHelper.exportToJson(context)
                val existingId = findBackupFileId(accessToken)
                if (existingId != null) {
                    updateFileContent(accessToken, existingId, json)
                } else {
                    createMultipartBackupFile(accessToken, json)
                }
                val now = System.currentTimeMillis()
                saveStatus(context, "ok", now)
                Result.success(now)
            } catch (e: Exception) {
                saveStatus(context, e.localizedMessage ?: "upload_error")
                Result.failure(e)
            }
        }

    suspend fun restoreBackup(context: Context, accessToken: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val fileId = findBackupFileId(accessToken)
                    ?: return@withContext Result.failure(IllegalStateException("No backup file found in Drive"))
                val json = downloadFileContent(accessToken, fileId)
                BackupHelper.importFromJson(context, json)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun findBackupFileId(accessToken: String): String? {
        val query = "name = '$BACKUP_FILE_NAME' and trashed = false"
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://www.googleapis.com/drive/v3/files?q=$encoded&spaces=drive&fields=files(id,name,modifiedTime)&orderBy=modifiedTime%20desc&pageSize=1"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                connectTimeout = 12000
                readTimeout = 12000
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Drive list failed: HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val files = JSONObject(body).optJSONArray("files") ?: return null
            if (files.length() == 0) return null
            return files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() }
        } finally {
            conn?.disconnect()
        }
    }

    private fun createMultipartBackupFile(accessToken: String, json: String) {
        val boundary = "mytasks_boundary_${System.currentTimeMillis()}"
        val metadata = JSONObject()
            .put("name", BACKUP_FILE_NAME)
            .put("mimeType", "application/json")
            .toString()

        val bodyBuilder = StringBuilder()
        bodyBuilder.append("--").append(boundary).append("\r\n")
        bodyBuilder.append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
        bodyBuilder.append(metadata).append("\r\n")
        bodyBuilder.append("--").append(boundary).append("\r\n")
        bodyBuilder.append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
        bodyBuilder.append(json).append("\r\n")
        bodyBuilder.append("--").append(boundary).append("--\r\n")
        val payload = bodyBuilder.toString().toByteArray(Charsets.UTF_8)

        var conn: HttpURLConnection? = null
        try {
            conn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
                connectTimeout = 15000
                readTimeout = 15000
            }
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Drive create failed: HTTP $code")
        } finally {
            conn?.disconnect()
        }
    }

    private fun updateFileContent(accessToken: String, fileId: String, json: String) {
        val url = "https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media"
        val payload = json.toByteArray(Charsets.UTF_8)
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                connectTimeout = 15000
                readTimeout = 15000
            }
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Drive update failed: HTTP $code")
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadFileContent(accessToken: String, fileId: String): String {
        val url = "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                connectTimeout = 15000
                readTimeout = 15000
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Drive download failed: HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }
}
