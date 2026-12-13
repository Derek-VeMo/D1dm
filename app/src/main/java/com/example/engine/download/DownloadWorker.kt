package com.example.engine.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.D1dmApplication
import com.example.R
import com.example.data.local.db.DownloadDao
import com.example.domain.model.DownloadStatus
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getLong(KEY_DOWNLOAD_ID, -1L)
        if (taskId <= 0L) return Result.failure()

        val app = applicationContext as? D1dmApplication ?: return Result.failure()
        val container = app.container
        val dao = container.database.downloadDao()
        val settings = container.settingsRepository.settings.first()

        val task = dao.getById(taskId) ?: return Result.success()
        if (task.status == DownloadStatus.PAUSED.name || task.status == DownloadStatus.CANCELLED.name || task.status == DownloadStatus.COMPLETED.name) {
            return Result.success()
        }

        // Mark active and promote to foreground service
        setForeground(createForegroundInfo(task.fileName, 0, taskId))

        val pauseSignal = {
            isStopped || PausedRegistry.isPaused(taskId)
        }

        val outcome = container.segmentedDownloader.execute(
            taskId = taskId,
            maxConnectionsLimit = task.connectionsCount.takeIf { it > 0 } ?: settings.maxConnections,
            speedLimitKBps = settings.speedLimitKBps,
            shouldPause = pauseSignal
        )

        PausedRegistry.clear(taskId)
        container.queueCoordinator.dispatchNextQueued()

        return if (outcome.isSuccess) {
            Result.success()
        } else {
            val updated = dao.getById(taskId)
            if (updated?.status == DownloadStatus.PAUSED.name || updated?.status == DownloadStatus.CANCELLED.name) {
                Result.success()
            } else {
                Result.failure()
            }
        }
    }

    private fun createForegroundInfo(fileName: String, progressPercent: Int, taskId: Long): ForegroundInfo {
        ensureNotificationChannel(applicationContext)
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Descargando")
            .setContentText(fileName)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPercent.coerceIn(0, 100), progressPercent == 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Pausar", cancelIntent)
            .build()

        val notificationId = NOTIFICATION_BASE_ID + (taskId % 1000).toInt()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val CHANNEL_ID = "d1dm_downloads"
        private const val NOTIFICATION_BASE_ID = 4100

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "Descargas de D1dm",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Progreso de descargas activas"
                    }
                    manager.createNotificationChannel(channel)
                }
            }
        }
    }
}

object PausedRegistry {
    private val pausedIds = ConcurrentHashMap.newKeySet<Long>()

    fun markPaused(taskId: Long) {
        pausedIds.add(taskId)
    }

    fun clear(taskId: Long) {
        pausedIds.remove(taskId)
    }

    fun isPaused(taskId: Long): Boolean = pausedIds.contains(taskId)
}
