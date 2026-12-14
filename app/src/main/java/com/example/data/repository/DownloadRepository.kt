package com.example.data.repository

import com.example.core.network.CookieBridge
import com.example.core.storage.FileTypeClassifier
import com.example.data.local.db.DownloadDao
import com.example.data.local.db.DownloadEntity
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import com.example.domain.model.StreamFormat
import com.example.engine.download.QueueCoordinator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class DownloadRepository(
    private val downloadDao: DownloadDao,
    private val queueCoordinator: QueueCoordinator
) {
    val allDownloads: Flow<List<DownloadTask>> =
        downloadDao.observeAllDownloads().map { list -> list.map { it.toDomain() } }

    suspend fun enqueueDownload(
        url: String,
        suggestedFileName: String? = null,
        mimeType: String? = null,
        connectionsCount: Int = 8,
        wifiOnly: Boolean = false,
        scheduledAtMillis: Long? = null,
        speedLimitKBps: Int = 0,
        headers: Map<String, String> = emptyMap(),
        streamFormatOverride: StreamFormat? = null
    ): Long {
        val streamFormat = streamFormatOverride ?: FileTypeClassifier.detectStreamFormat(url, mimeType)
        val isAudioStream = mimeType?.startsWith("audio/", ignoreCase = true) == true ||
            suggestedFileName?.endsWith(".m4a", ignoreCase = true) == true
        val fileName = suggestedFileName?.takeIf { it.isNotBlank() }?.let {
            val sanitized = FileTypeClassifier.sanitizeFileName(it)
            if (streamFormat != StreamFormat.DIRECT) {
                val targetExt = if (isAudioStream) ".m4a" else ".mp4"
                if (!sanitized.endsWith(targetExt, ignoreCase = true)) {
                    sanitized.substringBeforeLast('.', sanitized) + targetExt
                } else sanitized
            } else sanitized
        } ?: FileTypeClassifier.resolveFileName(
            url = url,
            contentDisposition = null,
            mimeType = mimeType,
            streamFormat = streamFormat
        )

        val resolvedMime = when {
            streamFormat != StreamFormat.DIRECT -> {
                FileTypeClassifier.normalizeMimeType(mimeType, fileName)
                    .takeIf { it.startsWith("video/") || it.startsWith("audio/") }
                    ?: "video/mp4"
            }
            else -> FileTypeClassifier.normalizeMimeType(mimeType, fileName)
        }
        val type = FileTypeClassifier.classify(fileName, resolvedMime)
        val now = System.currentTimeMillis()
        val mergedHeaders = if (headers.isEmpty()) {
            CookieBridge.buildHeadersMap(url)
        } else {
            headers
        }

        val initialStatus = if (scheduledAtMillis != null && scheduledAtMillis > now) {
            DownloadStatus.SCHEDULED
        } else {
            DownloadStatus.QUEUED
        }

        val entity = DownloadEntity(
            url = url,
            fileName = fileName,
            mimeType = resolvedMime,
            downloadType = type.name,
            streamFormat = streamFormat.name,
            totalBytes = -1L,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            connectionsCount = connectionsCount.coerceIn(1, 16),
            supportsRange = false,
            status = initialStatus.name,
            wifiOnly = wifiOnly,
            scheduledAtMillis = scheduledAtMillis,
            speedLimitKBps = speedLimitKBps,
            outputUri = null,
            localTempPath = null,
            headersJson = CookieBridge.serializeHeaders(mergedHeaders),
            errorMessage = null,
            createdAt = now,
            updatedAt = now
        )

        val id = downloadDao.insertDownload(entity)
        queueCoordinator.enqueueTask(id)
        return id
    }

    suspend fun pause(taskId: Long) = queueCoordinator.pauseTask(taskId)
    suspend fun resume(taskId: Long) = queueCoordinator.resumeTask(taskId)
    suspend fun delete(taskId: Long) = queueCoordinator.cancelAndDeleteTask(taskId)
    suspend fun clearFinished() = downloadDao.clearFinishedDownloads()
    suspend fun recoverOnStartup() = queueCoordinator.recoverInterruptedDownloads()
}
