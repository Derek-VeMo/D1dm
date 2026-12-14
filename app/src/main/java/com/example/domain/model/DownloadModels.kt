package com.example.domain.model

enum class DownloadStatus {
    QUEUED,
    SCHEDULED,
    PROBE,
    DOWNLOADING,
    MERGING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean
        get() = this == PROBE || this == DOWNLOADING || this == MERGING

    val isTerminal: Boolean
        get() = this == COMPLETED || this == CANCELLED
}

enum class SegmentStatus {
    PENDING,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

enum class DownloadType(val folderName: String, val displayLabel: String) {
    VIDEO("Video", "Video"),
    AUDIO("Audio", "Audio"),
    IMAGE("Imagenes", "Imágenes"),
    DOCUMENT("Documentos", "Documentos"),
    ARCHIVE("Comprimidos", "Comprimidos"),
    OTHER("Otros", "Otros")
}

enum class StreamFormat {
    DIRECT,
    HLS,
    DASH,
    DUAL_MP4
}

data class DownloadSegment(
    val id: Long = 0,
    val downloadId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0,
    val status: SegmentStatus = SegmentStatus.PENDING
) {
    val totalSegmentBytes: Long
        get() = if (endByte >= startByte && startByte >= 0) (endByte - startByte + 1) else -1L
}

data class DownloadTask(
    val id: Long = 0,
    val url: String,
    val fileName: String,
    val mimeType: String,
    val downloadType: DownloadType,
    val streamFormat: StreamFormat = StreamFormat.DIRECT,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val connectionsCount: Int = 1,
    val supportsRange: Boolean = false,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val wifiOnly: Boolean = false,
    val scheduledAtMillis: Long? = null,
    val speedLimitKBps: Int = 0,
    val outputUri: String? = null,
    val localTempPath: String? = null,
    val headersJson: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}
