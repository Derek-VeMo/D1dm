package com.example.data.local.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.model.BookmarkItem
import com.example.domain.model.DownloadSegment
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import com.example.domain.model.DownloadType
import com.example.domain.model.HistoryItem
import com.example.domain.model.PasswordItem
import com.example.domain.model.SegmentStatus
import com.example.domain.model.StreamFormat

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val fileName: String,
    val mimeType: String,
    val downloadType: String,
    val streamFormat: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val connectionsCount: Int,
    val supportsRange: Boolean,
    val status: String,
    val wifiOnly: Boolean,
    val scheduledAtMillis: Long?,
    val speedLimitKBps: Int,
    val outputUri: String?,
    val localTempPath: String?,
    val headersJson: String?,
    val errorMessage: String?,
    val createdAt: Long,
    val updatedAt: Long
) {
    fun toDomain(): DownloadTask = DownloadTask(
        id = id,
        url = url,
        fileName = fileName,
        mimeType = mimeType,
        downloadType = DownloadType.entries.firstOrNull { it.name == downloadType } ?: DownloadType.OTHER,
        streamFormat = StreamFormat.entries.firstOrNull { it.name == streamFormat } ?: StreamFormat.DIRECT,
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        speedBytesPerSec = speedBytesPerSec,
        connectionsCount = connectionsCount,
        supportsRange = supportsRange,
        status = DownloadStatus.entries.firstOrNull { it.name == status } ?: DownloadStatus.QUEUED,
        wifiOnly = wifiOnly,
        scheduledAtMillis = scheduledAtMillis,
        speedLimitKBps = speedLimitKBps,
        outputUri = outputUri,
        localTempPath = localTempPath,
        headersJson = headersJson,
        errorMessage = errorMessage,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    companion object {
        fun fromDomain(task: DownloadTask): DownloadEntity = DownloadEntity(
            id = task.id,
            url = task.url,
            fileName = task.fileName,
            mimeType = task.mimeType,
            downloadType = task.downloadType.name,
            streamFormat = task.streamFormat.name,
            totalBytes = task.totalBytes,
            downloadedBytes = task.downloadedBytes,
            speedBytesPerSec = task.speedBytesPerSec,
            connectionsCount = task.connectionsCount,
            supportsRange = task.supportsRange,
            status = task.status.name,
            wifiOnly = task.wifiOnly,
            scheduledAtMillis = task.scheduledAtMillis,
            speedLimitKBps = task.speedLimitKBps,
            outputUri = task.outputUri,
            localTempPath = task.localTempPath,
            headersJson = task.headersJson,
            errorMessage = task.errorMessage,
            createdAt = task.createdAt,
            updatedAt = task.updatedAt
        )
    }
}

@Entity(
    tableName = "download_segments",
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["downloadId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("downloadId")]
)
data class SegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val downloadId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long,
    val status: String
) {
    fun toDomain(): DownloadSegment = DownloadSegment(
        id = id,
        downloadId = downloadId,
        segmentIndex = segmentIndex,
        startByte = startByte,
        endByte = endByte,
        downloadedBytes = downloadedBytes,
        status = SegmentStatus.entries.firstOrNull { it.name == status } ?: SegmentStatus.PENDING
    )

    companion object {
        fun fromDomain(segment: DownloadSegment): SegmentEntity = SegmentEntity(
            id = segment.id,
            downloadId = segment.downloadId,
            segmentIndex = segment.segmentIndex,
            startByte = segment.startByte,
            endByte = segment.endByte,
            downloadedBytes = segment.downloadedBytes,
            status = segment.status.name
        )
    }
}

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val url: String,
    val createdAt: Long
) {
    fun toDomain(): BookmarkItem = BookmarkItem(id, title, url, createdAt)
}

@Entity(tableName = "history")
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val url: String,
    val visitedAt: Long
) {
    fun toDomain(): HistoryItem = HistoryItem(id, title, url, visitedAt)
}

@Entity(tableName = "browser_tabs")
data class TabEntity(
    @PrimaryKey val id: String,
    val title: String,
    val url: String,
    val position: Int,
    val updatedAt: Long
)

@Entity(tableName = "passwords")
data class PasswordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val siteName: String,
    val url: String,
    val username: String,
    val password: String,
    val notes: String,
    val updatedAt: Long
) {
    fun toDomain(): PasswordItem = PasswordItem(
        id = id,
        siteName = siteName,
        url = url,
        username = username,
        password = password,
        notes = notes,
        updatedAt = updatedAt
    )

    companion object {
        fun fromDomain(item: PasswordItem): PasswordEntity = PasswordEntity(
            id = item.id,
            siteName = item.siteName,
            url = item.url,
            username = item.username,
            password = item.password,
            notes = item.notes,
            updatedAt = item.updatedAt
        )
    }
}
