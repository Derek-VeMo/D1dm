package com.example.engine.download

import com.example.core.network.CookieBridge
import com.example.core.network.CookieBridge.applyHeaders
import com.example.core.network.RateLimiter
import com.example.core.storage.DownloadStorage
import com.example.core.storage.FileTypeClassifier
import com.example.data.local.db.DownloadDao
import com.example.data.local.db.SegmentEntity
import com.example.domain.model.DownloadSegment
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import com.example.domain.model.SegmentStatus
import com.example.domain.model.StreamFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

data class HttpProbeResult(
    val finalUrl: String,
    val contentLength: Long,
    val acceptsRanges: Boolean,
    val fileName: String?,
    val mimeType: String?
)

interface StreamDownloadDelegate {
    suspend fun downloadStream(
        task: DownloadTask,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onStatus: suspend (DownloadStatus) -> Unit,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, speedBps: Long) -> Unit
    ): File
}

class DownloadPausedException : CancellationException("Descarga pausada por el usuario")

class SegmentedDownloader(
    private val okHttpClient: OkHttpClient,
    private val downloadDao: DownloadDao,
    private val storageManager: DownloadStorage,
    private val streamDelegate: StreamDownloadDelegate? = null,
    private val minSegmentSizeBytes: Long = 128L * 1024L
) {

    suspend fun execute(
        taskId: Long,
        maxConnectionsLimit: Int,
        speedLimitKBps: Int,
        shouldPause: () -> Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        val initialEntity = downloadDao.getById(taskId)
            ?: return@withContext Result.failure(IllegalStateException("Descarga no encontrada"))
        val task = initialEntity.toDomain()
        if (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.CANCELLED) {
            return@withContext Result.failure(DownloadPausedException())
        }

        val headers = CookieBridge.deserializeHeaders(task.headersJson)
        val effectiveLimitKBps = if (task.speedLimitKBps > 0) task.speedLimitKBps else speedLimitKBps
        val rateLimiter = RateLimiter(effectiveLimitKBps.toLong() * 1024L)

        try {
            if (task.streamFormat != StreamFormat.DIRECT) {
                val delegate = streamDelegate
                    ?: throw IOException("Soporte de streaming no inicializado")
                downloadDao.updateStatus(taskId, DownloadStatus.DOWNLOADING.name)
                val mergedFile = delegate.downloadStream(
                    task = task,
                    headers = headers,
                    rateLimiter = rateLimiter,
                    shouldPause = shouldPause,
                    onStatus = { status ->
                        downloadDao.updateStatus(taskId, status.name)
                    },
                    onProgress = { downloaded, total, speed ->
                        val current = downloadDao.getById(taskId)
                        if (current != null) {
                            downloadDao.updateDownload(
                                current.copy(
                                    downloadedBytes = downloaded,
                                    totalBytes = total,
                                    speedBytesPerSec = speed,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                )
                if (!mergedFile.exists() || mergedFile.length() <= 0L) {
                    throw IOException("El archivo multimedia generado está vacío")
                }
                val finalMime = if (task.downloadType == com.example.domain.model.DownloadType.AUDIO) {
                    FileTypeClassifier.normalizeMimeType(task.mimeType, task.fileName)
                } else {
                    "video/mp4"
                }
                val finalLength = mergedFile.length()
                val outputUri = storageManager.saveCompletedFile(
                    sourceFile = mergedFile,
                    fileName = task.fileName,
                    mimeType = finalMime,
                    type = task.downloadType
                )
                storageManager.cleanupTempFiles(taskId)
                val doneEntity = downloadDao.getById(taskId)
                if (doneEntity != null) {
                    downloadDao.updateDownload(
                        doneEntity.copy(
                            status = DownloadStatus.COMPLETED.name,
                            mimeType = finalMime,
                            outputUri = outputUri,
                            speedBytesPerSec = 0L,
                            totalBytes = finalLength,
                            downloadedBytes = finalLength,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
                return@withContext Result.success(outputUri)
            }

            // Direct HTTP segmented / single-stream download
            val outputUri = executeDirectDownload(
                taskId = taskId,
                headers = headers,
                requestedConnections = maxConnectionsLimit.coerceIn(1, 16),
                rateLimiter = rateLimiter,
                shouldPause = shouldPause
            )
            Result.success(outputUri)
        } catch (paused: DownloadPausedException) {
            val latest = downloadDao.getById(taskId)
            if (latest != null && latest.status != DownloadStatus.CANCELLED.name) {
                downloadDao.updateDownload(
                    latest.copy(
                        status = DownloadStatus.PAUSED.name,
                        speedBytesPerSec = 0L,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            Result.failure(paused)
        } catch (cancelled: CancellationException) {
            val latest = downloadDao.getById(taskId)
            if (latest != null && latest.status != DownloadStatus.CANCELLED.name && latest.status != DownloadStatus.PAUSED.name) {
                downloadDao.updateDownload(
                    latest.copy(
                        status = DownloadStatus.PAUSED.name,
                        speedBytesPerSec = 0L,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            throw cancelled
        } catch (e: Exception) {
            val latest = downloadDao.getById(taskId)
            if (latest != null && latest.status != DownloadStatus.CANCELLED.name && latest.status != DownloadStatus.PAUSED.name) {
                downloadDao.updateDownload(
                    latest.copy(
                        status = DownloadStatus.FAILED.name,
                        speedBytesPerSec = 0L,
                        errorMessage = e.message ?: "Error de descarga",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            Result.failure(e)
        }
    }

    private suspend fun executeDirectDownload(
        taskId: Long,
        headers: Map<String, String>,
        requestedConnections: Int,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean
    ): String {
        var entity = downloadDao.getById(taskId)
            ?: throw IllegalStateException("Tarea eliminada")
        var existingSegments = downloadDao.getSegments(taskId).map { it.toDomain() }

        val tempFile = entity.localTempPath?.let { File(it) }
            ?: storageManager.getTempPartFile(taskId)

        if (existingSegments.isEmpty() || !tempFile.exists()) {
            downloadDao.updateStatus(taskId, DownloadStatus.PROBE.name)
            val probe = probe(entity.url, headers)

            val resolvedName = if (entity.fileName.isBlank() || entity.fileName.startsWith("archivo_")) {
                FileTypeClassifier.resolveFileName(
                    url = probe.finalUrl,
                    contentDisposition = null,
                    mimeType = probe.mimeType,
                    streamFormat = StreamFormat.DIRECT
                ).let { probe.fileName ?: it }
            } else {
                entity.fileName
            }
            val resolvedMime = FileTypeClassifier.normalizeMimeType(
                mimeType = probe.mimeType ?: entity.mimeType,
                fileName = resolvedName
            )
            val resolvedType = FileTypeClassifier.classify(resolvedName, resolvedMime)

            val planned = planSegments(
                downloadId = taskId,
                totalBytes = probe.contentLength,
                supportsRange = probe.acceptsRanges,
                requestedConnections = requestedConnections,
                minSegmentSizeBytes = minSegmentSizeBytes
            )

            tempFile.parentFile?.mkdirs()
            if (probe.contentLength > 0) {
                RandomAccessFile(tempFile, "rw").use { raf ->
                    raf.setLength(probe.contentLength)
                }
            } else if (!tempFile.exists()) {
                tempFile.createNewFile()
            }

            downloadDao.deleteSegmentsForDownload(taskId)
            downloadDao.insertSegments(planned.map { SegmentEntity.fromDomain(it) })

            entity = entity.copy(
                url = probe.finalUrl,
                fileName = resolvedName,
                mimeType = resolvedMime,
                downloadType = resolvedType.name,
                totalBytes = probe.contentLength,
                downloadedBytes = 0L,
                connectionsCount = planned.size,
                supportsRange = probe.acceptsRanges,
                localTempPath = tempFile.absolutePath,
                status = DownloadStatus.DOWNLOADING.name,
                errorMessage = null,
                updatedAt = System.currentTimeMillis()
            )
            downloadDao.updateDownload(entity)
            existingSegments = planned
        } else {
            // Resuming existing download from persisted segment offsets
            val alreadyDownloaded = existingSegments.sumOf { it.downloadedBytes }
            entity = entity.copy(
                status = DownloadStatus.DOWNLOADING.name,
                downloadedBytes = alreadyDownloaded,
                errorMessage = null,
                updatedAt = System.currentTimeMillis()
            )
            downloadDao.updateDownload(entity)
        }

        val totalDownloaded = AtomicLong(existingSegments.sumOf { it.downloadedBytes })
        val bytesWindow = AtomicLong(0L)

        // Launch progress & speed ticker
        coroutineScope {
            val pendingOrIncomplete = existingSegments.filter { seg ->
                seg.status != SegmentStatus.COMPLETED ||
                    (seg.endByte >= 0 && (seg.startByte + seg.downloadedBytes) <= seg.endByte)
            }
            if (pendingOrIncomplete.isNotEmpty()) {
                val jobs = pendingOrIncomplete.map { segment ->
                    async(Dispatchers.IO) {
                        downloadSegment(
                            taskId = taskId,
                            url = entity.url,
                            headers = headers,
                            tempFile = tempFile,
                            segment = segment,
                            supportsRange = entity.supportsRange,
                            rateLimiter = rateLimiter,
                            totalDownloaded = totalDownloaded,
                            bytesWindow = bytesWindow,
                            shouldPause = shouldPause
                        )
                    }
                }

                // Speed & DB progress monitor coroutine
                var lastTickTime = System.currentTimeMillis()
                while (jobs.any { it.isActive }) {
                    if (shouldPause()) {
                        throw DownloadPausedException()
                    }
                    kotlinx.coroutines.delay(500L)
                    val now = System.currentTimeMillis()
                    val elapsedMs = (now - lastTickTime).coerceAtLeast(1L)
                    val windowBytes = bytesWindow.getAndSet(0L)
                    val speedBps = (windowBytes * 1000L) / elapsedMs
                    lastTickTime = now
                    downloadDao.updateProgress(
                        id = taskId,
                        downloadedBytes = totalDownloaded.get(),
                        speedBytesPerSec = speedBps,
                        updatedAt = now
                    )
                }

                jobs.awaitAll()
            }
        }

        if (shouldPause()) {
            throw DownloadPausedException()
        }

        val finalEntity = downloadDao.getById(taskId) ?: entity
        val actualFileLen = tempFile.length()
        if (actualFileLen <= 0L) {
            throw IOException("El archivo descargado está vacío")
        }
        if (finalEntity.totalBytes > 0L && actualFileLen != finalEntity.totalBytes) {
            throw IOException("Descarga incompleta ($actualFileLen / ${finalEntity.totalBytes} bytes)")
        }

        val resolvedTotal = if (finalEntity.totalBytes > 0) finalEntity.totalBytes else actualFileLen
        val finalMime = FileTypeClassifier.normalizeMimeType(finalEntity.mimeType, finalEntity.fileName)
        val outputUri = storageManager.saveCompletedFile(
            sourceFile = tempFile,
            fileName = finalEntity.fileName,
            mimeType = finalMime,
            type = FileTypeClassifier.classify(finalEntity.fileName, finalMime)
        )
        storageManager.cleanupTempFiles(taskId)

        downloadDao.updateDownload(
            finalEntity.copy(
                mimeType = finalMime,
                totalBytes = resolvedTotal,
                downloadedBytes = resolvedTotal,
                speedBytesPerSec = 0L,
                status = DownloadStatus.COMPLETED.name,
                outputUri = outputUri,
                localTempPath = null,
                errorMessage = null,
                updatedAt = System.currentTimeMillis()
            )
        )
        return outputUri
    }

    private suspend fun downloadSegment(
        taskId: Long,
        url: String,
        headers: Map<String, String>,
        tempFile: File,
        segment: DownloadSegment,
        supportsRange: Boolean,
        rateLimiter: RateLimiter,
        totalDownloaded: AtomicLong,
        bytesWindow: AtomicLong,
        shouldPause: () -> Boolean
    ) {
        var writePos = segment.startByte + segment.downloadedBytes
        var segDownloaded = segment.downloadedBytes
        if (segment.endByte >= 0 && writePos > segment.endByte) {
            downloadDao.updateSegmentProgress(
                taskId,
                segment.segmentIndex,
                segment.downloadedBytes,
                SegmentStatus.COMPLETED.name
            )
            return
        }

        downloadDao.updateSegmentProgress(
            taskId,
            segment.segmentIndex,
            segment.downloadedBytes,
            SegmentStatus.DOWNLOADING.name
        )

        val useRange = supportsRange && segment.endByte >= 0
        var activeUseRange = useRange
        var continuationHops = 0
        var zeroProgressHops = 0
        val buffer = ByteArray(16 * 1024)
        var lastDbSave = System.currentTimeMillis()

        FileChannel.open(
            tempFile.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE
        ).use { channel ->
            try {
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    if (shouldPause()) {
                        throw DownloadPausedException()
                    }

                    val requestBuilder = Request.Builder()
                        .url(url)
                        .applyHeaders(headers)
                    if (activeUseRange) {
                        requestBuilder.header("Range", "bytes=$writePos-${segment.endByte}")
                    }

                    var shouldContinue = false
                    okHttpClient.newCall(requestBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful && resp.code != 206) {
                            downloadDao.updateSegmentProgress(
                                taskId,
                                segment.segmentIndex,
                                segDownloaded,
                                SegmentStatus.PENDING.name
                            )
                            throw IOException("HTTP ${resp.code} en segmento ${segment.segmentIndex}")
                        }

                        val serverReturnedPartial = resp.code == 206
                        if (activeUseRange && !serverReturnedPartial) {
                            if (segment.segmentIndex > 0) {
                                throw IOException("El servidor ignoró el encabezado Range")
                            }
                            // Server ignored Range on segment 0 and is sending full 200 OK stream
                            totalDownloaded.addAndGet(-segDownloaded)
                            segDownloaded = 0L
                            writePos = 0L
                            activeUseRange = false
                        }

                        val body = resp.body ?: throw IOException("Cuerpo vacío del servidor")
                        val responseContentLen = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        var bytesThisHop = 0L
                        val inputStream = body.byteStream()

                        while (true) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            if (shouldPause()) {
                                throw DownloadPausedException()
                            }
                            val read = inputStream.read(buffer)
                            if (read == -1) break
                            if (read == 0) continue

                            rateLimiter.acquire(read)

                            val maxAllowed = if (activeUseRange && serverReturnedPartial && segment.endByte >= 0) {
                                ((segment.endByte - writePos) + 1).toInt().coerceAtMost(read)
                            } else {
                                read
                            }
                            if (maxAllowed <= 0) break

                            val byteBuf = ByteBuffer.wrap(buffer, 0, maxAllowed)
                            while (byteBuf.hasRemaining()) {
                                writePos += channel.write(byteBuf, writePos)
                            }

                            segDownloaded += maxAllowed
                            bytesThisHop += maxAllowed
                            totalDownloaded.addAndGet(maxAllowed.toLong())
                            bytesWindow.addAndGet(maxAllowed.toLong())

                            val now = System.currentTimeMillis()
                            if (now - lastDbSave >= 1000L) {
                                downloadDao.updateSegmentProgress(
                                    taskId,
                                    segment.segmentIndex,
                                    segDownloaded,
                                    SegmentStatus.DOWNLOADING.name
                                )
                                lastDbSave = now
                            }

                            if (activeUseRange && serverReturnedPartial && segment.endByte >= 0 && writePos > segment.endByte) {
                                break
                            }
                        }

                        if (activeUseRange && segment.endByte >= 0) {
                            if (writePos <= segment.endByte) {
                                continuationHops++
                                if (bytesThisHop == 0L) zeroProgressHops++ else zeroProgressHops = 0
                                if (continuationHops > 32 || zeroProgressHops >= 3) {
                                    downloadDao.updateSegmentProgress(
                                        taskId,
                                        segment.segmentIndex,
                                        segDownloaded,
                                        SegmentStatus.PENDING.name
                                    )
                                    throw IOException("Segmento ${segment.segmentIndex} incompleto ($writePos/${segment.endByte + 1})")
                                }
                                shouldContinue = true
                            }
                        } else if (responseContentLen > 0L && writePos < responseContentLen) {
                            downloadDao.updateSegmentProgress(
                                taskId,
                                segment.segmentIndex,
                                segDownloaded,
                                SegmentStatus.PENDING.name
                            )
                            throw IOException("Descarga interrumpida ($writePos / $responseContentLen bytes)")
                        }
                    }

                    if (!shouldContinue) break
                }
            } catch (cancelled: CancellationException) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    downloadDao.updateSegmentProgress(
                        taskId,
                        segment.segmentIndex,
                        segDownloaded,
                        SegmentStatus.PENDING.name
                    )
                }
                throw cancelled
            }
        }

        kotlin.coroutines.coroutineContext.ensureActive()
        if (activeUseRange && segment.endByte >= 0 && writePos <= segment.endByte) {
            downloadDao.updateSegmentProgress(
                taskId,
                segment.segmentIndex,
                segDownloaded,
                SegmentStatus.PENDING.name
            )
            throw IOException("Segmento ${segment.segmentIndex} incompleto")
        }

        downloadDao.updateSegmentProgress(
            taskId,
            segment.segmentIndex,
            segDownloaded,
            SegmentStatus.COMPLETED.name
        )
    }

    fun probe(url: String, headers: Map<String, String> = emptyMap()): HttpProbeResult {
        val headRequest = Request.Builder()
            .url(url)
            .head()
            .applyHeaders(headers)
            .build()

        var headLength = -1L
        var headRanges = false
        var headMime: String? = null
        var headFileName: String? = null
        var finalUrl = url

        runCatching {
            okHttpClient.newCall(headRequest).execute().use { resp ->
                if (resp.isSuccessful) {
                    finalUrl = resp.request.url.toString()
                    headLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    headRanges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                    headMime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    headFileName = FileTypeClassifier.parseContentDispositionFileName(
                        resp.header("Content-Disposition")
                    )
                }
            }
        }

        if (headLength > 0 && headRanges) {
            return HttpProbeResult(
                finalUrl = finalUrl,
                contentLength = headLength,
                acceptsRanges = true,
                fileName = headFileName,
                mimeType = headMime
            )
        }

        // Probe with Range: bytes=0-0 to reliably verify server range support and total size
        val rangeRequest = Request.Builder()
            .url(finalUrl)
            .get()
            .header("Range", "bytes=0-0")
            .applyHeaders(headers)
            .build()

        okHttpClient.newCall(rangeRequest).execute().use { resp ->
            val resolvedUrl = resp.request.url.toString()
            val mime = resp.header("Content-Type")?.substringBefore(';')?.trim() ?: headMime
            val dispName = FileTypeClassifier.parseContentDispositionFileName(
                resp.header("Content-Disposition")
            ) ?: headFileName

            if (resp.code == 206) {
                val contentRange = resp.header("Content-Range")
                val totalFromRange = parseContentRangeTotal(contentRange)
                val length = totalFromRange.takeIf { it > 0 } ?: headLength
                return HttpProbeResult(
                    finalUrl = resolvedUrl,
                    contentLength = length,
                    acceptsRanges = true,
                    fileName = dispName,
                    mimeType = mime
                )
            }

            if (resp.isSuccessful) {
                val length = resp.header("Content-Length")?.toLongOrNull() ?: headLength
                val accepts = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                return HttpProbeResult(
                    finalUrl = resolvedUrl,
                    contentLength = length,
                    acceptsRanges = accepts && length > 0,
                    fileName = dispName,
                    mimeType = mime
                )
            }

            throw IOException("No se pudo conectar al servidor (HTTP ${resp.code})")
        }
    }

    companion object {
        fun parseContentRangeTotal(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val slashPart = header.substringAfter('/', "").trim()
            return if (slashPart == "*" || slashPart.isEmpty()) -1L else slashPart.toLongOrNull() ?: -1L
        }

        fun planSegments(
            downloadId: Long,
            totalBytes: Long,
            supportsRange: Boolean,
            requestedConnections: Int,
            minSegmentSizeBytes: Long = 128L * 1024L
        ): List<DownloadSegment> {
            val clamped = requestedConnections.coerceIn(1, 16)
            if (!supportsRange || totalBytes <= 0L || clamped == 1 || totalBytes < minSegmentSizeBytes * 2) {
                return listOf(
                    DownloadSegment(
                        downloadId = downloadId,
                        segmentIndex = 0,
                        startByte = 0L,
                        endByte = if (totalBytes > 0L) totalBytes - 1L else -1L,
                        downloadedBytes = 0L,
                        status = SegmentStatus.PENDING
                    )
                )
            }

            val maxBySize = (totalBytes / minSegmentSizeBytes).toInt().coerceAtLeast(1)
            val count = min(clamped, maxBySize)
            val baseSize = totalBytes / count
            val remainder = totalBytes % count

            val segments = ArrayList<DownloadSegment>(count)
            var cursor = 0L
            for (i in 0 until count) {
                val size = baseSize + if (i < remainder) 1L else 0L
                val end = cursor + size - 1L
                segments.add(
                    DownloadSegment(
                        downloadId = downloadId,
                        segmentIndex = i,
                        startByte = cursor,
                        endByte = end,
                        downloadedBytes = 0L,
                        status = SegmentStatus.PENDING
                    )
                )
                cursor = end + 1L
            }
            return segments
        }
    }
}
