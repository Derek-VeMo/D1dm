package com.example.engine.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.core.storage.ScopedStorageManager
import com.example.data.local.db.DownloadDao
import com.example.data.local.prefs.SettingsDataStore
import com.example.domain.model.DownloadStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

class QueueCoordinator(
    private val context: Context,
    private val downloadDao: DownloadDao,
    private val settingsDataStore: SettingsDataStore,
    private val storageManager: ScopedStorageManager
) {
    private val mutex = Mutex()
    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    suspend fun enqueueTask(taskId: Long) {
        val task = downloadDao.getById(taskId) ?: return
        PausedRegistry.clear(taskId)
        val now = System.currentTimeMillis()
        val scheduledAt = task.scheduledAtMillis

        if (scheduledAt != null && scheduledAt > now) {
            downloadDao.updateStatus(taskId, DownloadStatus.SCHEDULED.name)
            scheduleWorkRequest(
                taskId = taskId,
                wifiOnly = task.wifiOnly,
                delayMillis = scheduledAt - now
            )
            return
        }

        if (task.status != DownloadStatus.QUEUED.name) {
            downloadDao.updateStatus(taskId, DownloadStatus.QUEUED.name)
        }
        dispatchNextQueued()
    }

    suspend fun dispatchNextQueued() = mutex.withLock {
        val settings = settingsDataStore.settings.first()
        val activeCount = downloadDao.countActiveDownloads()
        val availableSlots = (settings.maxConcurrentDownloads - activeCount).coerceAtLeast(0)
        if (availableSlots <= 0) return@withLock

        val queued = downloadDao.getByStatuses(listOf(DownloadStatus.QUEUED.name))
        queued.take(availableSlots).forEach { entity ->
            scheduleWorkRequest(
                taskId = entity.id,
                wifiOnly = entity.wifiOnly,
                delayMillis = 0L
            )
        }
    }

    suspend fun pauseTask(taskId: Long) {
        PausedRegistry.markPaused(taskId)
        workManager.cancelUniqueWork(workName(taskId))
        downloadDao.updateStatus(taskId, DownloadStatus.PAUSED.name)
        dispatchNextQueued()
    }

    suspend fun resumeTask(taskId: Long) {
        PausedRegistry.clear(taskId)
        val entity = downloadDao.getById(taskId) ?: return
        downloadDao.updateDownload(
            entity.copy(
                status = DownloadStatus.QUEUED.name,
                errorMessage = null,
                scheduledAtMillis = null,
                updatedAt = System.currentTimeMillis()
            )
        )
        dispatchNextQueued()
    }

    suspend fun cancelAndDeleteTask(taskId: Long, removeTempFiles: Boolean = true) {
        PausedRegistry.markPaused(taskId)
        workManager.cancelUniqueWork(workName(taskId))
        if (removeTempFiles) {
            storageManager.cleanupTempFiles(taskId)
        }
        downloadDao.deleteDownloadById(taskId)
        dispatchNextQueued()
    }

    suspend fun recoverInterruptedDownloads() {
        val interrupted = downloadDao.getByStatuses(
            listOf(
                DownloadStatus.PROBE.name,
                DownloadStatus.DOWNLOADING.name,
                DownloadStatus.MERGING.name
            )
        )
        interrupted.forEach { entity ->
            downloadDao.updateStatus(entity.id, DownloadStatus.QUEUED.name)
        }
        dispatchNextQueued()
    }

    private fun scheduleWorkRequest(taskId: Long, wifiOnly: Boolean, delayMillis: Long) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .build()

        val builder = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(DownloadWorker.KEY_DOWNLOAD_ID to taskId))
            .addTag(TAG_ALL_DOWNLOADS)

        if (delayMillis > 0L) {
            builder.setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        } else {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }

        workManager.enqueueUniqueWork(
            workName(taskId),
            ExistingWorkPolicy.REPLACE,
            builder.build()
        )
    }

    companion object {
        const val TAG_ALL_DOWNLOADS = "d1dm_download_tag"
        fun workName(taskId: Long) = "d1dm_download_$taskId"
    }
}
