package com.example.engine.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import com.example.core.network.CookieBridge.applyHeaders
import com.example.core.network.RateLimiter
import com.example.core.storage.ScopedStorageManager
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import com.example.engine.download.DownloadPausedException
import com.example.engine.download.StreamDownloadDelegate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil

data class StreamProbeResult(
    val variants: List<StreamVariant>,
    val subtitles: List<SubtitleTrack> = emptyList()
)

class HlsDashDownloader(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val storageManager: ScopedStorageManager
) : StreamDownloadDelegate {

    suspend fun probeDetails(
        url: String,
        format: StreamFormat,
        headers: Map<String, String>
    ): StreamProbeResult = withContext(Dispatchers.IO) {
        runCatching {
            val body = fetchText(url, headers)
            when (format) {
                StreamFormat.HLS -> {
                    when (val parsed = HlsParser.parse(url, body)) {
                        is HlsParseResult.Master -> StreamProbeResult(parsed.variants, parsed.subtitles)
                        is HlsParseResult.Media -> StreamProbeResult(emptyList())
                    }
                }
                StreamFormat.DASH -> {
                    val manifest = DashParser.parse(url, body)
                    StreamProbeResult(manifest.toStreamVariants(), manifest.subtitleTracks)
                }
                StreamFormat.DIRECT, StreamFormat.DUAL_MP4 -> StreamProbeResult(emptyList())
            }
        }.getOrDefault(StreamProbeResult(emptyList()))
    }

    suspend fun probeVariants(
        url: String,
        format: StreamFormat,
        headers: Map<String, String>
    ): List<StreamVariant> = probeDetails(url, format, headers).variants

    override suspend fun downloadStream(
        task: DownloadTask,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onStatus: suspend (DownloadStatus) -> Unit,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, speedBps: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val workDir = storageManager.getTempStreamDir(task.id)
        val audioOnly = headers[HEADER_AUDIO_ONLY] == "true" ||
            task.fileName.endsWith(".m4a", ignoreCase = true)
        val outputFile = File(workDir, if (audioOnly) "final_output.m4a" else "final_output.mp4")
        val clipStartMs = headers[HEADER_CLIP_START_MS]?.toLongOrNull()?.takeIf { it >= 0L }
        val clipEndMs = headers[HEADER_CLIP_END_MS]?.toLongOrNull()?.takeIf { it > 0L }
        val overrideAudioUrl = headers[HEADER_AUDIO_VARIANT_URL]?.takeIf { it.isNotBlank() }

        when (task.streamFormat) {
            StreamFormat.HLS -> downloadHls(
                manifestUrl = task.url,
                selectedVariantId = headers[HEADER_VARIANT_ID],
                overrideAudioUrl = overrideAudioUrl,
                audioOnly = audioOnly,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs,
                connectionsCount = task.connectionsCount,
                headers = headers,
                workDir = workDir,
                outputMp4 = outputFile,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onStatus = onStatus,
                onProgress = onProgress
            )
            StreamFormat.DASH -> downloadDash(
                manifestUrl = task.url,
                selectedVariantId = headers[HEADER_VARIANT_ID],
                overrideAudioTrackId = overrideAudioUrl,
                audioOnly = audioOnly,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs,
                connectionsCount = task.connectionsCount,
                headers = headers,
                workDir = workDir,
                outputMp4 = outputFile,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onStatus = onStatus,
                onProgress = onProgress
            )
            StreamFormat.DUAL_MP4 -> downloadDualMp4(
                videoUrl = task.url,
                audioUrl = overrideAudioUrl ?: headers[HEADER_AUDIO_URL],
                audioOnly = audioOnly,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs,
                connectionsCount = task.connectionsCount,
                headers = headers,
                workDir = workDir,
                outputMp4 = outputFile,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onStatus = onStatus,
                onProgress = onProgress
            )
            StreamFormat.DIRECT -> throw IllegalArgumentException("Formato directo no usa StreamDownloadDelegate")
        }

        if (!outputFile.exists() || outputFile.length() == 0L) {
            throw IOException("El archivo resultante está vacío")
        }
        outputFile
    }

    private data class DownloadedHlsTrack(
        val localM3u8: File,
        val segments: List<HlsSegmentInput>,
        val isFmp4: Boolean,
        val combinedFmp4File: File?
    )

    private suspend fun downloadHls(
        manifestUrl: String,
        selectedVariantId: String?,
        overrideAudioUrl: String?,
        audioOnly: Boolean,
        clipStartMs: Long?,
        clipEndMs: Long?,
        connectionsCount: Int,
        headers: Map<String, String>,
        workDir: File,
        outputMp4: File,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onStatus: suspend (DownloadStatus) -> Unit,
        onProgress: suspend (Long, Long, Long) -> Unit
    ) {
        val initialText = fetchText(manifestUrl, headers)
        var videoPlaylist: HlsMediaPlaylist
        var audioPlaylist: HlsMediaPlaylist? = null

        when (val parsed = HlsParser.parse(manifestUrl, initialText)) {
            is HlsParseResult.Master -> {
                val chosen = if (!selectedVariantId.isNullOrBlank()) {
                    parsed.variants.firstOrNull { it.url == selectedVariantId }
                } else {
                    null
                } ?: parsed.variants.firstOrNull { !it.isAudioOnly } ?: parsed.variants.firstOrNull()
                    ?: throw IOException("No se encontraron variantes de calidad en el HLS")

                val videoText = fetchText(chosen.url, headers)
                val videoParsed = HlsParser.parse(chosen.url, videoText)
                videoPlaylist = when (videoParsed) {
                    is HlsParseResult.Media -> videoParsed.playlist
                    is HlsParseResult.Master -> throw IOException("Master playlist anidado no soportado")
                }
                val resolvedAudioUrl = overrideAudioUrl ?: chosen.audioUrl
                if (!resolvedAudioUrl.isNullOrBlank() && resolvedAudioUrl != chosen.url) {
                    runCatching {
                        val audioText = fetchText(resolvedAudioUrl, headers)
                        val audioParsed = HlsParser.parse(resolvedAudioUrl, audioText)
                        if (audioParsed is HlsParseResult.Media && audioParsed.playlist.segments.isNotEmpty()) {
                            audioPlaylist = audioParsed.playlist
                        }
                    }
                }
            }
            is HlsParseResult.Media -> {
                videoPlaylist = parsed.playlist
            }
        }

        if (videoPlaylist.segments.isEmpty()) {
            throw IOException("La lista HLS no contiene segmentos")
        }

        val totalSegments = videoPlaylist.segments.size + (audioPlaylist?.segments?.size ?: 0)
        val completedSegments = AtomicLong(0L)
        val downloadedBytes = AtomicLong(0L)
        val speedMeter = SpeedMeter()
        val keyCache = mutableMapOf<String, ByteArray>()
        val workers = connectionsCount.coerceIn(1, 16)

        val videoDir = File(workDir, "hls_video").apply { mkdirs() }
        val videoTrack = downloadHlsTrackSegments(
            playlist = videoPlaylist,
            trackDir = videoDir,
            workers = workers,
            headers = headers,
            rateLimiter = rateLimiter,
            keyCache = keyCache,
            shouldPause = shouldPause,
            onSegmentDone = { bytes ->
                val done = completedSegments.incrementAndGet()
                val totalDl = downloadedBytes.addAndGet(bytes)
                val estTotal = ((totalDl.toDouble() / done) * totalSegments).toLong().coerceAtLeast(totalDl)
                val speed = speedMeter.addAndMeasure(bytes)
                onProgress(totalDl, estTotal, speed)
            }
        )

        var audioTrack: DownloadedHlsTrack? = null
        val activeAudioPlaylist = audioPlaylist
        if (activeAudioPlaylist != null && activeAudioPlaylist.segments.isNotEmpty()) {
            val audioDir = File(workDir, "hls_audio").apply { mkdirs() }
            audioTrack = downloadHlsTrackSegments(
                playlist = activeAudioPlaylist,
                trackDir = audioDir,
                workers = (workers / 2).coerceIn(1, 6),
                headers = headers,
                rateLimiter = rateLimiter,
                keyCache = keyCache,
                shouldPause = shouldPause,
                onSegmentDone = { bytes ->
                    val done = completedSegments.incrementAndGet()
                    val totalDl = downloadedBytes.addAndGet(bytes)
                    val estTotal = ((totalDl.toDouble() / done) * totalSegments).toLong().coerceAtLeast(totalDl)
                    val speed = speedMeter.addAndMeasure(bytes)
                    onProgress(totalDl, estTotal, speed)
                }
            )
        }

        if (shouldPause()) throw DownloadPausedException()
        onStatus(DownloadStatus.MERGING)

        if (outputMp4.exists()) outputMp4.delete()

        val canFastRemux = !audioOnly && clipStartMs == null && clipEndMs == null
        val remuxed = if (canFastRemux) {
            when {
                videoTrack.combinedFmp4File != null && (audioTrack == null || audioTrack.combinedFmp4File != null) -> {
                    Media3Mp4Remuxer.remuxMp4Files(
                        primaryFile = videoTrack.combinedFmp4File,
                        secondaryAudioFile = audioTrack?.combinedFmp4File,
                        outputFile = outputMp4
                    )
                }
                !videoTrack.isFmp4 && (audioTrack == null || !audioTrack.isFmp4) -> {
                    Media3Mp4Remuxer.remuxTsSegments(
                        videoSegments = videoTrack.segments,
                        audioSegments = audioTrack?.segments,
                        outputFile = outputMp4
                    )
                }
                else -> false
            }
        } else {
            false
        }

        if (!remuxed) {
            if (outputMp4.exists()) outputMp4.delete()
            muxToMp4WithMedia3(
                videoUri = if (audioOnly && audioTrack != null) Uri.fromFile(audioTrack.localM3u8) else Uri.fromFile(videoTrack.localM3u8),
                videoMimeType = MimeTypes.APPLICATION_M3U8,
                audioUri = if (audioOnly) null else audioTrack?.localM3u8?.let { Uri.fromFile(it) },
                audioMimeType = if (audioOnly) null else audioTrack?.localM3u8?.let { MimeTypes.APPLICATION_M3U8 },
                outputPath = outputMp4.absolutePath,
                audioOnly = audioOnly,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs
            )
        }
    }

    private suspend fun downloadHlsTrackSegments(
        playlist: HlsMediaPlaylist,
        trackDir: File,
        workers: Int,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        keyCache: MutableMap<String, ByteArray>,
        shouldPause: () -> Boolean,
        onSegmentDone: suspend (Long) -> Unit
    ): DownloadedHlsTrack {
        val initMapFiles = mutableMapOf<String, File>()
        playlist.segments.mapNotNull { it.initSegmentUrl }.distinct().forEachIndexed { idx, initUrl ->
            val initFile = File(trackDir, "init_$idx.mp4")
            if (!initFile.exists() || initFile.length() == 0L) {
                downloadToFileWithRetry(initUrl, initFile, headers, rateLimiter, shouldPause)
            }
            initMapFiles[initUrl] = initFile
        }

        playlist.segments.mapNotNull { it.keyUrl }.distinct().forEach { keyUrl ->
            if (!keyCache.containsKey(keyUrl)) {
                keyCache[keyUrl] = downloadBytesWithRetry(keyUrl, headers, rateLimiter, shouldPause)
            }
        }

        val semaphore = Semaphore(workers.coerceIn(1, 16))
        val segmentFiles = arrayOfNulls<File>(playlist.segments.size)

        coroutineScope {
            val jobs = playlist.segments.map { seg ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (shouldPause()) throw DownloadPausedException()
                        val ext = if (seg.initSegmentUrl != null) "m4s" else "ts"
                        val segFile = File(trackDir, "seg_${seg.index.toString().padStart(5, '0')}.$ext")
                        if (!segFile.exists() || segFile.length() == 0L) {
                            if (seg.keyUrl != null) {
                                var data = downloadBytesWithRetry(seg.url, headers, rateLimiter, shouldPause)
                                val key = keyCache[seg.keyUrl]
                                    ?: throw IOException("No se encontró clave AES-128")
                                data = decryptAes128(data, key, seg.keyIvHex, seg.index)
                                val tmp = File(trackDir, "${segFile.name}.tmp")
                                tmp.writeBytes(data)
                                if (!tmp.renameTo(segFile)) {
                                    segFile.writeBytes(data)
                                    tmp.delete()
                                }
                            } else {
                                downloadToFileWithRetry(seg.url, segFile, headers, rateLimiter, shouldPause)
                            }
                        }
                        segmentFiles[seg.index] = segFile
                        onSegmentDone(segFile.length())
                    }
                }
            }
            jobs.awaitAll()
        }

        val orderedSegments = segmentFiles.mapNotNull { it }
        val hlsSegmentInputs = playlist.segments.mapNotNull { seg ->
            segmentFiles[seg.index]?.let { file ->
                HlsSegmentInput(file = file, discontinuityBefore = seg.discontinuityBefore)
            }
        }
        val maxDur = playlist.segments.maxOfOrNull { ceil(it.durationSec).toInt() }?.coerceAtLeast(1) ?: 10

        val localM3u8 = File(trackDir, "local_playlist.m3u8")
        val sb = StringBuilder()
        sb.appendLine("#EXTM3U")
        sb.appendLine("#EXT-X-VERSION:6")
        sb.appendLine("#EXT-X-TARGETDURATION:$maxDur")
        sb.appendLine("#EXT-X-MEDIA-SEQUENCE:0")

        var lastInitUrl: String? = null
        playlist.segments.forEach { seg ->
            if (seg.discontinuityBefore) {
                sb.appendLine("#EXT-X-DISCONTINUITY")
            }
            if (seg.initSegmentUrl != null && seg.initSegmentUrl != lastInitUrl) {
                val initFile = initMapFiles[seg.initSegmentUrl]
                if (initFile != null) {
                    sb.appendLine("""#EXT-X-MAP:URI="${Uri.fromFile(initFile)}"""")
                }
                lastInitUrl = seg.initSegmentUrl
            }
            val file = segmentFiles[seg.index]!!
            sb.appendLine("#EXTINF:${seg.durationSec.coerceAtLeast(0.1)},")
            sb.appendLine(Uri.fromFile(file).toString())
        }
        sb.appendLine("#EXT-X-ENDLIST")
        localM3u8.writeText(sb.toString())

        val distinctInits = initMapFiles.values.toList()
        val isFmp4 = playlist.segments.any { it.initSegmentUrl != null }
        val combinedFmp4 = if (distinctInits.size == 1 && orderedSegments.isNotEmpty()) {
            File(trackDir, "combined_fmp4.mp4").also { out ->
                FileOutputStream(out).use { fos ->
                    distinctInits.first().inputStream().use { it.copyTo(fos) }
                    orderedSegments.forEach { segFile ->
                        segFile.inputStream().use { it.copyTo(fos) }
                    }
                }
            }
        } else {
            null
        }

        return DownloadedHlsTrack(
            localM3u8 = localM3u8,
            segments = hlsSegmentInputs,
            isFmp4 = isFmp4,
            combinedFmp4File = combinedFmp4
        )
    }

    private suspend fun downloadDash(
        manifestUrl: String,
        selectedVariantId: String?,
        overrideAudioTrackId: String?,
        audioOnly: Boolean,
        clipStartMs: Long?,
        clipEndMs: Long?,
        connectionsCount: Int,
        headers: Map<String, String>,
        workDir: File,
        outputMp4: File,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onStatus: suspend (DownloadStatus) -> Unit,
        onProgress: suspend (Long, Long, Long) -> Unit
    ) {
        val mpdXml = fetchText(manifestUrl, headers)
        val manifest = DashParser.parse(manifestUrl, mpdXml)

        val chosenVideo = if (audioOnly) {
            null
        } else {
            if (!selectedVariantId.isNullOrBlank()) {
                manifest.videoTracks.firstOrNull { it.id == selectedVariantId }
            } else {
                null
            } ?: manifest.videoTracks.maxWithOrNull(
                compareBy<DashTrack> { it.height }.thenBy { it.bandwidth }
            )
        }

        val audioOnlySelected = chosenVideo == null && selectedVariantId != null &&
            manifest.audioTracks.any { it.id == selectedVariantId }

        val chosenAudio = when {
            !overrideAudioTrackId.isNullOrBlank() ->
                manifest.audioTracks.firstOrNull { it.id == overrideAudioTrackId }
            audioOnlySelected ->
                manifest.audioTracks.firstOrNull { it.id == selectedVariantId }
            else -> null
        } ?: manifest.audioTracks.maxByOrNull { it.bandwidth }

        if (chosenVideo == null && chosenAudio == null) {
            throw IOException("El manifiesto DASH no contiene pistas descargables")
        }

        val totalSegments = (chosenVideo?.segmentUrls?.size ?: 0) + (chosenAudio?.segmentUrls?.size ?: 0)
        val doneSegments = AtomicLong(0L)
        val downloadedBytes = AtomicLong(0L)
        val speedMeter = SpeedMeter()
        val workers = connectionsCount.coerceIn(1, 16)

        var videoFile: File? = null
        if (chosenVideo != null) {
            videoFile = File(workDir, "dash_video.mp4")
            downloadDashTrackToFragmentedFile(
                track = chosenVideo,
                outFile = videoFile,
                tempDir = File(workDir, "dash_v_segs").apply { mkdirs() },
                workers = workers,
                headers = headers,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onSegmentDone = { bytes ->
                    val done = doneSegments.incrementAndGet()
                    val totalDl = downloadedBytes.addAndGet(bytes)
                    val estTotal = ((totalDl.toDouble() / done) * totalSegments.coerceAtLeast(1)).toLong()
                        .coerceAtLeast(totalDl)
                    val speed = speedMeter.addAndMeasure(bytes)
                    onProgress(totalDl, estTotal, speed)
                }
            )
        }

        var audioFile: File? = null
        if (chosenAudio != null) {
            audioFile = File(workDir, "dash_audio.mp4")
            downloadDashTrackToFragmentedFile(
                track = chosenAudio,
                outFile = audioFile,
                tempDir = File(workDir, "dash_a_segs").apply { mkdirs() },
                workers = (workers / 2).coerceIn(1, 6),
                headers = headers,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onSegmentDone = { bytes ->
                    val done = doneSegments.incrementAndGet()
                    val totalDl = downloadedBytes.addAndGet(bytes)
                    val estTotal = ((totalDl.toDouble() / done) * totalSegments.coerceAtLeast(1)).toLong()
                        .coerceAtLeast(totalDl)
                    val speed = speedMeter.addAndMeasure(bytes)
                    onProgress(totalDl, estTotal, speed)
                }
            )
        }

        if (shouldPause()) throw DownloadPausedException()
        onStatus(DownloadStatus.MERGING)

        if (outputMp4.exists()) outputMp4.delete()

        val primary = videoFile ?: audioFile ?: throw IOException("No hay pistas DASH para unir")
        val secondary = if (videoFile != null) audioFile else null

        val canFastRemux = !audioOnly && clipStartMs == null && clipEndMs == null
        val remuxed = if (canFastRemux) {
            Media3Mp4Remuxer.remuxMp4Files(
                primaryFile = primary,
                secondaryAudioFile = secondary,
                outputFile = outputMp4
            )
        } else {
            false
        }

        if (!remuxed) {
            if (outputMp4.exists()) outputMp4.delete()
            when {
                videoFile != null && audioFile != null -> {
                    muxToMp4WithMedia3(
                        videoUri = Uri.fromFile(videoFile),
                        videoMimeType = MimeTypes.VIDEO_MP4,
                        audioUri = Uri.fromFile(audioFile),
                        audioMimeType = MimeTypes.AUDIO_MP4,
                        outputPath = outputMp4.absolutePath,
                        audioOnly = audioOnly,
                        clipStartMs = clipStartMs,
                        clipEndMs = clipEndMs
                    )
                }
                videoFile != null -> {
                    muxToMp4WithMedia3(
                        videoUri = Uri.fromFile(videoFile),
                        videoMimeType = MimeTypes.VIDEO_MP4,
                        audioUri = null,
                        audioMimeType = null,
                        outputPath = outputMp4.absolutePath,
                        audioOnly = audioOnly,
                        clipStartMs = clipStartMs,
                        clipEndMs = clipEndMs
                    )
                }
                audioFile != null -> {
                    muxToMp4WithMedia3(
                        videoUri = Uri.fromFile(audioFile),
                        videoMimeType = MimeTypes.AUDIO_MP4,
                        audioUri = null,
                        audioMimeType = null,
                        outputPath = outputMp4.absolutePath,
                        audioOnly = true,
                        clipStartMs = clipStartMs,
                        clipEndMs = clipEndMs
                    )
                }
            }
        }
    }

    private suspend fun downloadDashTrackToFragmentedFile(
        track: DashTrack,
        outFile: File,
        tempDir: File,
        workers: Int,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onSegmentDone: suspend (Long) -> Unit
    ) {
        val initFile = track.initUrl?.let { initUrl ->
            val f = File(tempDir, "init.mp4")
            if (!f.exists() || f.length() == 0L) {
                downloadToFileWithRetry(initUrl, f, headers, rateLimiter, shouldPause)
            }
            f
        }

        val semaphore = Semaphore(workers.coerceIn(1, 16))
        val segFiles = arrayOfNulls<File>(track.segmentUrls.size)

        coroutineScope {
            track.segmentUrls.mapIndexed { idx, segUrl ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (shouldPause()) throw DownloadPausedException()
                        val segFile = File(tempDir, "seg_${idx.toString().padStart(5, '0')}.m4s")
                        if (!segFile.exists() || segFile.length() == 0L) {
                            downloadToFileWithRetry(segUrl, segFile, headers, rateLimiter, shouldPause)
                        }
                        segFiles[idx] = segFile
                        onSegmentDone(segFile.length())
                    }
                }
            }.awaitAll()
        }

        FileOutputStream(outFile).use { fos ->
            initFile?.inputStream()?.use { it.copyTo(fos) }
            segFiles.forEach { file ->
                file?.inputStream()?.use { it.copyTo(fos) }
            }
        }
    }


    @OptIn(UnstableApi::class)
    private suspend fun muxToMp4WithMedia3(
        videoUri: Uri,
        videoMimeType: String,
        audioUri: Uri?,
        audioMimeType: String?,
        outputPath: String,
        audioOnly: Boolean = false,
        clipStartMs: Long? = null,
        clipEndMs: Long? = null
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(exportException)
                    }
                }
            }

            val transformer = Transformer.Builder(context.applicationContext)
                .setMuxerFactory(InAppMp4Muxer.Factory())
                .setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET)
                .addListener(listener)
                .build()

            fun applyClipping(builder: MediaItem.Builder): MediaItem.Builder {
                if (clipStartMs != null || clipEndMs != null) {
                    val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                    if (clipStartMs != null && clipStartMs > 0L) {
                        clipBuilder.setStartPositionMs(clipStartMs)
                    }
                    if (clipEndMs != null && clipEndMs > (clipStartMs ?: 0L)) {
                        clipBuilder.setEndPositionMs(clipEndMs)
                    }
                    builder.setClippingConfiguration(clipBuilder.build())
                }
                return builder
            }

            val primaryMediaItem = applyClipping(
                MediaItem.Builder()
                    .setUri(videoUri)
                    .setMimeType(videoMimeType)
            ).build()

            if (audioOnly) {
                val audioInputUri = audioUri ?: videoUri
                val audioInputMime = audioMimeType ?: videoMimeType
                val audioOnlyItem = applyClipping(
                    MediaItem.Builder()
                        .setUri(audioInputUri)
                        .setMimeType(audioInputMime)
                ).build()
                val audioEdited = EditedMediaItem.Builder(audioOnlyItem)
                    .setRemoveVideo(true)
                    .build()
                transformer.start(audioEdited, outputPath)
            } else if (audioUri != null && audioMimeType != null) {
                val videoOnlyEdited = EditedMediaItem.Builder(primaryMediaItem)
                    .setRemoveAudio(true)
                    .build()
                val audioMediaItem = applyClipping(
                    MediaItem.Builder()
                        .setUri(audioUri)
                        .setMimeType(audioMimeType)
                ).build()
                val audioOnlyEdited = EditedMediaItem.Builder(audioMediaItem)
                    .setRemoveVideo(true)
                    .build()

                val videoSeq = EditedMediaItemSequence.Builder(listOf(videoOnlyEdited)).build()
                val audioSeq = EditedMediaItemSequence.Builder(listOf(audioOnlyEdited)).build()
                val composition = Composition.Builder(listOf(videoSeq, audioSeq)).build()
                transformer.start(composition, outputPath)
            } else {
                val primaryEdited = EditedMediaItem.Builder(primaryMediaItem).build()
                transformer.start(primaryEdited, outputPath)
            }

            continuation.invokeOnCancellation {
                transformer.cancel()
            }
        }
    }

    private fun fetchText(url: String, headers: Map<String, String>): String {
        val req = Request.Builder()
            .url(url)
            .applyHeaders(headers)
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} al leer $url")
            return resp.body?.string() ?: throw IOException("Manifiesto vacío")
        }
    }

    private class SpeedMeter {
        private val startMs = System.currentTimeMillis()
        private val totalBytes = AtomicLong(0L)
        private val windowBytes = AtomicLong(0L)
        private val lastTickMs = AtomicLong(startMs)
        @Volatile
        private var smoothedBps: Long = 0L

        fun addAndMeasure(bytes: Long): Long {
            val total = totalBytes.addAndGet(bytes)
            val win = windowBytes.addAndGet(bytes)
            val now = System.currentTimeMillis()
            val prev = lastTickMs.get()
            val elapsed = now - prev
            if (elapsed >= 350L && lastTickMs.compareAndSet(prev, now)) {
                val instantBps = (windowBytes.getAndSet(0L) * 1000L) / elapsed.coerceAtLeast(1L)
                smoothedBps = if (smoothedBps == 0L) {
                    instantBps
                } else {
                    ((smoothedBps * 6L) + (instantBps * 4L)) / 10L
                }
            } else if (smoothedBps == 0L) {
                val totalElapsed = (now - startMs).coerceAtLeast(1L)
                smoothedBps = (total * 1000L) / totalElapsed
            } else if (win < 0L) {
                return smoothedBps
            }
            return smoothedBps
        }
    }

    private fun isRetryableStatus(code: Int): Boolean =
        code == 429 || code == 500 || code == 502 || code == 503 || code == 504

    private suspend fun downloadBytesWithRetry(
        url: String,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        maxAttempts: Int = 3
    ): ByteArray {
        var lastError: Exception? = null
        for (attempt in 0 until maxAttempts) {
            if (shouldPause()) throw DownloadPausedException()
            try {
                val req = Request.Builder()
                    .url(url)
                    .applyHeaders(headers)
                    .build()
                var retryNeeded = false
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val ex = IOException("HTTP ${resp.code} al descargar segmento")
                        if (isRetryableStatus(resp.code) && attempt < maxAttempts - 1) {
                            lastError = ex
                            retryNeeded = true
                            return@use
                        }
                        throw ex
                    }
                    val body = resp.body ?: throw IOException("Segmento vacío")
                    val bytes = body.bytes()
                    rateLimiter.acquire(bytes.size)
                    return bytes
                }
                if (retryNeeded) {
                    delay(350L shl attempt)
                }
            } catch (e: DownloadPausedException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt < maxAttempts - 1) {
                    delay(350L shl attempt)
                }
            }
        }
        throw lastError ?: IOException("No se pudo descargar el segmento")
    }

    private suspend fun downloadToFileWithRetry(
        url: String,
        destFile: File,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        maxAttempts: Int = 3
    ) {
        val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
        var lastError: Exception? = null
        for (attempt in 0 until maxAttempts) {
            if (shouldPause()) throw DownloadPausedException()
            try {
                if (tmpFile.exists()) tmpFile.delete()
                val req = Request.Builder()
                    .url(url)
                    .applyHeaders(headers)
                    .build()
                var retryNeeded = false
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val ex = IOException("HTTP ${resp.code} al descargar segmento")
                        if (isRetryableStatus(resp.code) && attempt < maxAttempts - 1) {
                            lastError = ex
                            retryNeeded = true
                            return@use
                        }
                        throw ex
                    }
                    val body = resp.body ?: throw IOException("Segmento vacío")
                    FileOutputStream(tmpFile).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        val ins = body.byteStream()
                        while (true) {
                            if (shouldPause()) throw DownloadPausedException()
                            val n = ins.read(buf)
                            if (n == -1) break
                            if (n == 0) continue
                            rateLimiter.acquire(n)
                            fos.write(buf, 0, n)
                        }
                    }
                }
                if (retryNeeded) {
                    delay(350L shl attempt)
                    continue
                }
                if (tmpFile.length() == 0L) {
                    throw IOException("Segmento vacío")
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.inputStream().use { ins ->
                        FileOutputStream(destFile).use { fos -> ins.copyTo(fos) }
                    }
                    tmpFile.delete()
                }
                return
            } catch (e: DownloadPausedException) {
                tmpFile.delete()
                throw e
            } catch (e: IOException) {
                tmpFile.delete()
                lastError = e
                if (attempt < maxAttempts - 1) {
                    delay(350L shl attempt)
                }
            }
        }
        tmpFile.delete()
        throw lastError ?: IOException("No se pudo descargar el segmento")
    }

    private fun decryptAes128(
        encrypted: ByteArray,
        key: ByteArray,
        ivHex: String?,
        sequenceNumber: Int
    ): ByteArray {
        val iv = ByteArray(16)
        if (!ivHex.isNullOrBlank()) {
            val clean = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            for (i in 0 until 16) {
                iv[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } else {
            // Big-endian media sequence number as IV per RFC 8216
            var seq = sequenceNumber.toLong()
            for (i in 15 downTo 8) {
                iv[i] = (seq and 0xFF).toByte()
                seq = seq shr 8
            }
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encrypted)
    }

    private suspend fun downloadDualMp4(
        videoUrl: String,
        audioUrl: String?,
        audioOnly: Boolean,
        clipStartMs: Long?,
        clipEndMs: Long?,
        connectionsCount: Int,
        headers: Map<String, String>,
        workDir: File,
        outputMp4: File,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onStatus: suspend (DownloadStatus) -> Unit,
        onProgress: suspend (Long, Long, Long) -> Unit
    ) {
        val targetVideoUrl = if (audioOnly && !audioUrl.isNullOrBlank()) null else videoUrl
        val videoFile = targetVideoUrl?.let { File(workDir, "dual_video.mp4") }
        val audioFile = audioUrl?.takeIf { it.isNotBlank() }?.let { File(workDir, "dual_audio.mp4") }

        val videoLen = if (targetVideoUrl != null) probeLength(targetVideoUrl, headers) else 0L
        val audioLen = if (audioUrl != null && audioFile != null) probeLength(audioUrl, headers) else 0L
        val combinedTotal = (if (videoLen > 0L) videoLen else 0L) + (if (audioLen > 0L) audioLen else 0L)
        val downloadedBytes = AtomicLong(0L)
        val windowBytes = AtomicLong(0L)
        val lastProgressTick = AtomicLong(System.currentTimeMillis())

        suspend fun reportChunkBytes(delta: Long) {
            val totalDl = downloadedBytes.addAndGet(delta)
            windowBytes.addAndGet(delta)
            val now = System.currentTimeMillis()
            val prev = lastProgressTick.get()
            if (now - prev >= 450L && lastProgressTick.compareAndSet(prev, now)) {
                val elapsedMs = (now - prev).coerceAtLeast(1L)
                val speed = (windowBytes.getAndSet(0L) * 1000L) / elapsedMs
                onProgress(totalDl, combinedTotal.coerceAtLeast(totalDl), speed)
            }
        }

        coroutineScope {
            val videoJob = if (targetVideoUrl != null && videoFile != null) {
                async(Dispatchers.IO) {
                    downloadTrackFile(
                        url = targetVideoUrl,
                        outFile = videoFile,
                        knownLength = videoLen,
                        chunks = connectionsCount.coerceIn(1, 6),
                        headers = headers,
                        rateLimiter = rateLimiter,
                        shouldPause = shouldPause,
                        onBytes = { reportChunkBytes(it) }
                    )
                }
            } else null
            val audioJob = if (audioUrl != null && audioFile != null) {
                async(Dispatchers.IO) {
                    downloadTrackFile(
                        url = audioUrl,
                        outFile = audioFile,
                        knownLength = audioLen,
                        chunks = 2,
                        headers = headers,
                        rateLimiter = rateLimiter,
                        shouldPause = shouldPause,
                        onBytes = { reportChunkBytes(it) }
                    )
                }
            } else null

            videoJob?.await()
            audioJob?.await()
        }

        if (shouldPause()) throw DownloadPausedException()
        onProgress(downloadedBytes.get(), combinedTotal.coerceAtLeast(downloadedBytes.get()), 0L)
        onStatus(DownloadStatus.MERGING)

        if (outputMp4.exists()) outputMp4.delete()
        val canFastRemux = !audioOnly && clipStartMs == null && clipEndMs == null && videoFile != null
        val remuxed = if (canFastRemux && videoFile != null) {
            Media3Mp4Remuxer.remuxMp4Files(
                primaryFile = videoFile,
                secondaryAudioFile = audioFile,
                outputFile = outputMp4
            )
        } else {
            false
        }
        if (!remuxed) {
            if (outputMp4.exists()) outputMp4.delete()
            val primaryFile = videoFile ?: audioFile ?: throw IOException("No hay pistas para procesar")
            muxToMp4WithMedia3(
                videoUri = Uri.fromFile(primaryFile),
                videoMimeType = if (videoFile != null) MimeTypes.VIDEO_MP4 else MimeTypes.AUDIO_MP4,
                audioUri = if (videoFile != null) audioFile?.let { Uri.fromFile(it) } else null,
                audioMimeType = if (videoFile != null && audioFile != null) MimeTypes.AUDIO_MP4 else null,
                outputPath = outputMp4.absolutePath,
                audioOnly = audioOnly,
                clipStartMs = clipStartMs,
                clipEndMs = clipEndMs
            )
        }
    }

    private fun probeLength(url: String, headers: Map<String, String>): Long {
        val headReq = Request.Builder()
            .url(url)
            .head()
            .applyHeaders(headers)
            .build()
        val fromHead = runCatching {
            okHttpClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) resp.header("Content-Length")?.toLongOrNull() ?: -1L else -1L
            }
        }.getOrDefault(-1L)
        if (fromHead > 0L) return fromHead

        val rangeReq = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=0-0")
            .applyHeaders(headers)
            .build()
        return runCatching {
            okHttpClient.newCall(rangeReq).execute().use { resp ->
                if (resp.code == 206) {
                    val contentRange = resp.header("Content-Range")
                    val slashPart = contentRange?.substringAfter('/', "")?.trim()
                    if (!slashPart.isNullOrEmpty() && slashPart != "*") {
                        slashPart.toLongOrNull() ?: -1L
                    } else -1L
                } else if (resp.isSuccessful) {
                    resp.header("Content-Length")?.toLongOrNull() ?: -1L
                } else {
                    -1L
                }
            }
        }.getOrDefault(-1L)
    }

    private suspend fun downloadTrackFile(
        url: String,
        outFile: File,
        knownLength: Long,
        chunks: Int,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onBytes: suspend (Long) -> Unit
    ) {
        if (knownLength > 512_000L && chunks > 1) {
            val partFiles = ArrayList<File>(chunks)
            val chunkSize = knownLength / chunks
            val usedRanges = runCatching {
                coroutineScope {
                    (0 until chunks).map { idx ->
                        val start = idx * chunkSize
                        val end = if (idx == chunks - 1) knownLength - 1L else ((idx + 1) * chunkSize) - 1L
                        val partFile = File(outFile.parentFile, "${outFile.name}.part$idx")
                        partFiles.add(partFile)
                        async(Dispatchers.IO) {
                            downloadExactByteRange(
                                url = url,
                                outFile = partFile,
                                start = start,
                                end = end,
                                headers = headers,
                                rateLimiter = rateLimiter,
                                shouldPause = shouldPause,
                                onBytes = onBytes
                            )
                        }
                    }.awaitAll()
                }
            }
            if (usedRanges.isSuccess) {
                FileOutputStream(outFile).use { fos ->
                    partFiles.forEach { part ->
                        part.inputStream().use { it.copyTo(fos) }
                        part.delete()
                    }
                }
                if (outFile.length() == knownLength) {
                    return
                }
                outFile.delete()
            } else {
                partFiles.forEach { it.delete() }
                if (usedRanges.exceptionOrNull() is DownloadPausedException) {
                    throw usedRanges.exceptionOrNull()!!
                }
            }
        }

        // Single-stream fallback with Content-Length verification & Range continuation if needed
        var totalWritten = 0L
        var expectedLen = knownLength
        var useRangeResume = false
        var hops = 0
        if (outFile.exists()) outFile.delete()

        while (true) {
            val reqBuilder = Request.Builder().url(url).applyHeaders(headers)
            if (useRangeResume) {
                val endTarget = if (expectedLen > 0L) (expectedLen - 1L).toString() else ""
                reqBuilder.header("Range", "bytes=$totalWritten-$endTarget")
            }

            var needMore = false
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    throw IOException("HTTP ${resp.code} al descargar pista")
                }
                if (useRangeResume && resp.code != 206) {
                    throw IOException("El servidor no permitió reanudar la pista (${resp.code})")
                }
                if (!useRangeResume) {
                    val headerLen = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (headerLen > 0L) expectedLen = headerLen
                }
                val body = resp.body ?: throw IOException("Respuesta vacía")
                var bytesThisHop = 0L
                FileOutputStream(outFile, useRangeResume).use { fos ->
                    val buf = ByteArray(16 * 1024)
                    val ins = body.byteStream()
                    while (true) {
                        if (shouldPause()) throw DownloadPausedException()
                        val n = ins.read(buf)
                        if (n == -1) break
                        if (n == 0) continue
                        rateLimiter.acquire(n)
                        fos.write(buf, 0, n)
                        totalWritten += n
                        bytesThisHop += n
                        onBytes(n.toLong())
                    }
                }

                if (expectedLen > 0L && totalWritten < expectedLen) {
                    hops++
                    if (bytesThisHop <= 0L || hops > 16) {
                        throw IOException("Pista incompleta ($totalWritten / $expectedLen bytes)")
                    }
                    useRangeResume = true
                    needMore = true
                }
            }
            if (!needMore) break
        }

        if (outFile.length() <= 0L || (expectedLen > 0L && outFile.length() != expectedLen)) {
            throw IOException("Archivo de pista inválido (${outFile.length()} / $expectedLen bytes)")
        }
    }

    private suspend fun downloadExactByteRange(
        url: String,
        outFile: File,
        start: Long,
        end: Long,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onBytes: suspend (Long) -> Unit
    ) {
        val expectedBytes = (end - start) + 1L
        var cursor = start
        var hops = 0
        if (outFile.exists()) outFile.delete()

        while (cursor <= end) {
            if (shouldPause()) throw DownloadPausedException()
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=$cursor-$end")
                .applyHeaders(headers)
                .build()

            var bytesThisHop = 0L
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.code != 206) {
                    throw IOException("Range no soportado (${resp.code})")
                }
                val body = resp.body ?: throw IOException("Cuerpo vacío")
                FileOutputStream(outFile, cursor > start).use { fos ->
                    val buf = ByteArray(16 * 1024)
                    val ins = body.byteStream()
                    while (cursor <= end) {
                        if (shouldPause()) throw DownloadPausedException()
                        val n = ins.read(buf)
                        if (n == -1) break
                        if (n == 0) continue
                        val maxAllowed = ((end - cursor) + 1L).coerceAtMost(n.toLong()).toInt()
                        if (maxAllowed <= 0) break
                        rateLimiter.acquire(maxAllowed)
                        fos.write(buf, 0, maxAllowed)
                        cursor += maxAllowed
                        bytesThisHop += maxAllowed
                        onBytes(maxAllowed.toLong())
                    }
                }
            }

            if (cursor <= end) {
                hops++
                if (bytesThisHop <= 0L || hops > 24) {
                    throw IOException("Fragmento de pista incompleto ($cursor / ${end + 1})")
                }
            }
        }

        if (outFile.length() != expectedBytes) {
            throw IOException("Tamaño de fragmento inesperado (${outFile.length()} != $expectedBytes)")
        }
    }

    companion object {
        const val HEADER_VARIANT_ID = "X-D1dm-Variant-Id"
        const val HEADER_AUDIO_URL = "X-D1dm-Audio-Url"
        const val HEADER_AUDIO_VARIANT_URL = "X-D1dm-Audio-Variant-Url"
        const val HEADER_AUDIO_ONLY = "X-D1dm-Audio-Only"
        const val HEADER_CLIP_START_MS = "X-D1dm-Clip-Start-Ms"
        const val HEADER_CLIP_END_MS = "X-D1dm-Clip-End-Ms"
    }
}
