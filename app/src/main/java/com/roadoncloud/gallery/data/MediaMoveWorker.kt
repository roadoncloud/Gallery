package com.roadoncloud.gallery.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf

/**
 * Moves already-authorized MediaStore items by updating RELATIVE_PATH in place.
 * The UI obtains createWriteRequest consent before enqueuing this worker.
 * Only a Room job ID is passed through WorkManager input data.
 */
class MediaMoveWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    private val jobs = GalleryDatabase.get(appContext).moveJobDao()
    private val resolver = appContext.contentResolver

    override suspend fun doWork(): Result {
        val jobId = inputData.getLong(KEY_JOB_ID, -1L)
        if (jobId <= 0L) return Result.failure()
        val job = jobs.getJob(jobId) ?: return Result.failure()
        val items = jobs.getItems(jobId)
        if (items.isEmpty()) {
            jobs.updateProgress(jobId, 0, 0, 0, "failed")
            return Result.failure()
        }
        createNotificationChannel()
        jobs.updateProgress(jobId, 0, 0, 0, "running")
        setForeground(foregroundInfo("正在准备移动 " + items.size + " 项媒体", 0, items.size))

        var completed = 0
        var succeeded = 0
        var failed = 0
        for (item in items) {
            if (isStopped) {
                jobs.updateProgress(jobId, completed, succeeded, failed, "interrupted")
                return Result.retry()
            }
            val uri = Uri.parse(item.uri)
            val moved = try {
                val currentPath = resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
                if (currentPath == null) false
                else if (normalize(currentPath) == normalize(job.targetPath)) true
                else {
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, normalize(job.targetPath)) }
                    resolver.update(uri, values, null, null) > 0
                }
            } catch (_: SecurityException) { false } catch (_: Exception) { false }
            completed++
            if (moved) { succeeded++; jobs.updateItem(item.id, "moved") }
            else { failed++; jobs.updateItem(item.id, "failed") }
            val status = if (completed == items.size) { if (failed == 0) "completed" else "partial" } else "running"
            jobs.updateProgress(jobId, completed, succeeded, failed, status)
            setProgress(workDataOf("completed" to completed, "total" to items.size, "succeeded" to succeeded, "failed" to failed))
            setForeground(foregroundInfo("正在移动：" + completed + "/" + items.size, completed, items.size))
        }
        return Result.success(workDataOf("job_id" to jobId, "succeeded" to succeeded, "failed" to failed))
    }

    private fun normalize(path: String): String = path.replace('\\', '/').trim('/') + "/"

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "文件移动", NotificationManager.IMPORTANCE_LOW).apply {
                description = "显示 Gallery 后台媒体移动进度"
            })
        }
    }

    private fun foregroundInfo(message: String, completed: Int, total: Int): ForegroundInfo {
        val notification: Notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Gallery 正在移动媒体")
            .setContentText(message)
            .setProgress(total, completed, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_JOB_ID = "move_job_id"
        private const val CHANNEL_ID = "gallery_media_moves"
        private const val NOTIFICATION_ID = 1401
    }
}