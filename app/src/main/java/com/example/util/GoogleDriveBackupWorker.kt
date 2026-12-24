package com.example.util

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class GoogleDriveBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!GoogleDriveBackupManager.isAutoBackupEnabled(applicationContext)) {
            return Result.success()
        }
        return try {
            val authResult = GoogleDriveBackupManager.authorizeSilently(applicationContext)
            if (authResult.hasResolution()) {
                // Consent expired or not yet granted; user will re-authorize from Settings
                Result.success()
            } else {
                val token = authResult.accessToken
                if (token.isNullOrBlank()) {
                    Result.success()
                } else {
                    val upload = GoogleDriveBackupManager.uploadBackup(applicationContext, token)
                    if (upload.isSuccess) Result.success() else Result.retry()
                }
            }
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "mytasks_gdrive_daily_backup"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<GoogleDriveBackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }
    }
}
