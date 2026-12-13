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
import com.example.engine.download.DownloadPausedException
import com.example.engine.download.StreamDownloadDelegate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

class HlsDashDownloader(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val storageManager: ScopedStorageManager
) : StreamDownloadDelegate {

    suspend fun probeVariants(
        url: String,
        format: StreamFormat,
        headers: Map<String, String>
    ): List<StreamVariant> = withContext(Dispatchers.IO) {
        runCatching {
            val body = fetchText(url, headers)
            when (format) {
                StreamFormat.HLS -> {
                    when (val parsed = HlsParser.parse(url, body)) {
                        is HlsParseResult.Master -> parsed.variants
                        is HlsParseResult.Media -> emptyList()
                    }
                }
                StreamFormat.DASH -> DashParser.parse(url, body).toStreamVariants()
                StreamFormat.DIRECT -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    override suspend fun downloadStream(
        task: DownloadTask,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onStatus: suspend (DownloadStatus) -> Unit,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, speedBps: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val workDir = storageManager.getTempStreamDir(task.id)
        val outputMp4 = File(workDir, "final_output.mp4")

        when (task.streamFormat) {
            StreamFormat.HLS -> downloadHls(
                manifestUrl = task.url,
                selectedVariantId = headers[HEADER_VARIANT_ID],
                headers = headers,
                workDir = workDir,
                outputMp4 = outputMp4,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onStatus = onStatus,
                onProgress = onProgress
            )
            StreamFormat.DASH -> downloadDash(
                manifestUrl = task.url,
                selectedVariantId = headers[HEADER_VARIANT_ID],
                headers = headers,
                workDir = workDir,
                outputMp4 = outputMp4,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onStatus = onStatus,
                onProgress = onProgress
            )
            StreamFormat.DIRECT -> throw IllegalArgumentException("Formato directo no usa StreamDownloadDelegate")
        }

        if (!outputMp4.exists() || outputMp4.length() == 0L) {
            throw IOException("El archivo MP4 resultante está vacío")
        }
        outputMp4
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
                if (!chosen.audioUrl.isNullOrBlank() && chosen.audioUrl != chosen.url) {
                    runCatching {
                        val audioText = fetchText(chosen.audioUrl, headers)
                        val audioParsed = HlsParser.parse(chosen.audioUrl, audioText)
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
        val keyCache = mutableMapOf<String, ByteArray>()

        val videoDir = File(workDir, "hls_video").apply { mkdirs() }
        val videoTrack = downloadHlsTrackSegments(
            playlist = videoPlaylist,
            trackDir = videoDir,
            headers = headers,
            rateLimiter = rateLimiter,
            keyCache = keyCache,
            shouldPause = shouldPause,
            onSegmentDone = { bytes ->
                val done = completedSegments.incrementAndGet()
                val totalDl = downloadedBytes.addAndGet(bytes)
                val estTotal = ((totalDl.toDouble() / done) * totalSegments).toLong().coerceAtLeast(totalDl)
                onProgress(totalDl, estTotal, 0L)
            }
        )

        var audioTrack: DownloadedHlsTrack? = null
        val activeAudioPlaylist = audioPlaylist
        if (activeAudioPlaylist != null && activeAudioPlaylist.segments.isNotEmpty()) {
            val audioDir = File(workDir, "hls_audio").apply { mkdirs() }
            audioTrack = downloadHlsTrackSegments(
                playlist = activeAudioPlaylist,
                trackDir = audioDir,
                headers = headers,
                rateLimiter = rateLimiter,
                keyCache = keyCache,
                shouldPause = shouldPause,
                onSegmentDone = { bytes ->
                    val done = completedSegments.incrementAndGet()
                    val totalDl = downloadedBytes.addAndGet(bytes)
                    val estTotal = ((totalDl.toDouble() / done) * totalSegments).toLong().coerceAtLeast(totalDl)
                    onProgress(totalDl, estTotal, 0L)
                }
            )
        }

        if (shouldPause()) throw DownloadPausedException()
        onStatus(DownloadStatus.MERGING)

        if (outputMp4.exists()) outputMp4.delete()

        val remuxed = when {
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

        if (!remuxed) {
            if (outputMp4.exists()) outputMp4.delete()
            muxToMp4WithMedia3(
                videoUri = Uri.fromFile(videoTrack.localM3u8),
                videoMimeType = MimeTypes.APPLICATION_M3U8,
                audioUri = audioTrack?.localM3u8?.let { Uri.fromFile(it) },
                audioMimeType = audioTrack?.localM3u8?.let { MimeTypes.APPLICATION_M3U8 },
                outputPath = outputMp4.absolutePath
            )
        }
    }

    private suspend fun downloadHlsTrackSegments(
        playlist: HlsMediaPlaylist,
        trackDir: File,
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
                val bytes = downloadBytes(initUrl, headers, rateLimiter)
                initFile.writeBytes(bytes)
            }
            initMapFiles[initUrl] = initFile
        }

        playlist.segments.mapNotNull { it.keyUrl }.distinct().forEach { keyUrl ->
            if (!keyCache.containsKey(keyUrl)) {
                keyCache[keyUrl] = downloadBytes(keyUrl, headers, rateLimiter)
            }
        }

        val semaphore = Semaphore(4)
        val segmentFiles = arrayOfNulls<File>(playlist.segments.size)

        coroutineScope {
            val jobs = playlist.segments.map { seg ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (shouldPause()) throw DownloadPausedException()
                        val ext = if (seg.initSegmentUrl != null) "m4s" else "ts"
                        val segFile = File(trackDir, "seg_${seg.index.toString().padStart(5, '0')}.$ext")
                        if (!segFile.exists() || segFile.length() == 0L) {
                            var data = downloadBytes(seg.url, headers, rateLimiter)
                            if (seg.keyUrl != null) {
                                val key = keyCache[seg.keyUrl]
                                    ?: throw IOException("No se encontró clave AES-128")
                                data = decryptAes128(data, key, seg.keyIvHex, seg.index)
                            }
                            segFile.writeBytes(data)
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

        val chosenVideo = if (!selectedVariantId.isNullOrBlank()) {
            manifest.videoTracks.firstOrNull { it.id == selectedVariantId }
        } else {
            null
        } ?: manifest.videoTracks.maxWithOrNull(
            compareBy<DashTrack> { it.height }.thenBy { it.bandwidth }
        )

        val audioOnlySelected = chosenVideo == null && selectedVariantId != null &&
            manifest.audioTracks.any { it.id == selectedVariantId }

        val chosenAudio = if (audioOnlySelected) {
            manifest.audioTracks.firstOrNull { it.id == selectedVariantId }
        } else {
            manifest.audioTracks.maxByOrNull { it.bandwidth }
        }

        if (chosenVideo == null && chosenAudio == null) {
            throw IOException("El manifiesto DASH no contiene pistas descargables")
        }

        val totalSegments = (chosenVideo?.segmentUrls?.size ?: 0) + (chosenAudio?.segmentUrls?.size ?: 0)
        val doneSegments = AtomicLong(0L)
        val downloadedBytes = AtomicLong(0L)

        var videoFile: File? = null
        if (chosenVideo != null) {
            videoFile = File(workDir, "dash_video.mp4")
            downloadDashTrackToFragmentedFile(
                track = chosenVideo,
                outFile = videoFile,
                tempDir = File(workDir, "dash_v_segs").apply { mkdirs() },
                headers = headers,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onSegmentDone = { bytes ->
                    val done = doneSegments.incrementAndGet()
                    val totalDl = downloadedBytes.addAndGet(bytes)
                    val estTotal = ((totalDl.toDouble() / done) * totalSegments.coerceAtLeast(1)).toLong()
                        .coerceAtLeast(totalDl)
                    onProgress(totalDl, estTotal, 0L)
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
                headers = headers,
                rateLimiter = rateLimiter,
                shouldPause = shouldPause,
                onSegmentDone = { bytes ->
                    val done = doneSegments.incrementAndGet()
                    val totalDl = downloadedBytes.addAndGet(bytes)
                    val estTotal = ((totalDl.toDouble() / done) * totalSegments.coerceAtLeast(1)).toLong()
                        .coerceAtLeast(totalDl)
                    onProgress(totalDl, estTotal, 0L)
                }
            )
        }

        if (shouldPause()) throw DownloadPausedException()
        onStatus(DownloadStatus.MERGING)

        if (outputMp4.exists()) outputMp4.delete()

        val primary = videoFile ?: audioFile ?: throw IOException("No hay pistas DASH para unir")
        val secondary = if (videoFile != null) audioFile else null

        val remuxed = Media3Mp4Remuxer.remuxMp4Files(
            primaryFile = primary,
            secondaryAudioFile = secondary,
            outputFile = outputMp4
        )

        if (!remuxed) {
            if (outputMp4.exists()) outputMp4.delete()
            when {
                videoFile != null && audioFile != null -> {
                    muxToMp4WithMedia3(
                        videoUri = Uri.fromFile(videoFile),
                        videoMimeType = MimeTypes.VIDEO_MP4,
                        audioUri = Uri.fromFile(audioFile),
                        audioMimeType = MimeTypes.AUDIO_MP4,
                        outputPath = outputMp4.absolutePath
                    )
                }
                videoFile != null -> {
                    muxToMp4WithMedia3(
                        videoUri = Uri.fromFile(videoFile),
                        videoMimeType = MimeTypes.VIDEO_MP4,
                        audioUri = null,
                        audioMimeType = null,
                        outputPath = outputMp4.absolutePath
                    )
                }
                audioFile != null -> {
                    muxToMp4WithMedia3(
                        videoUri = Uri.fromFile(audioFile),
                        videoMimeType = MimeTypes.AUDIO_MP4,
                        audioUri = null,
                        audioMimeType = null,
                        outputPath = outputMp4.absolutePath
                    )
                }
            }
        }
    }

    private suspend fun downloadDashTrackToFragmentedFile(
        track: DashTrack,
        outFile: File,
        tempDir: File,
        headers: Map<String, String>,
        rateLimiter: RateLimiter,
        shouldPause: () -> Boolean,
        onSegmentDone: suspend (Long) -> Unit
    ) {
        val initFile = track.initUrl?.let { initUrl ->
            val f = File(tempDir, "init.mp4")
            if (!f.exists() || f.length() == 0L) {
                f.writeBytes(downloadBytes(initUrl, headers, rateLimiter))
            }
            f
        }

        val semaphore = Semaphore(4)
        val segFiles = arrayOfNulls<File>(track.segmentUrls.size)

        coroutineScope {
            track.segmentUrls.mapIndexed { idx, segUrl ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (shouldPause()) throw DownloadPausedException()
                        val segFile = File(tempDir, "seg_${idx.toString().padStart(5, '0')}.m4s")
                        if (!segFile.exists() || segFile.length() == 0L) {
                            segFile.writeBytes(downloadBytes(segUrl, headers, rateLimiter))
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
        outputPath: String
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

            val primaryMediaItem = MediaItem.Builder()
                .setUri(videoUri)
                .setMimeType(videoMimeType)
                .build()
            val primaryEdited = EditedMediaItem.Builder(primaryMediaItem).build()

            if (audioUri != null && audioMimeType != null) {
                val videoOnlyEdited = EditedMediaItem.Builder(primaryMediaItem)
                    .setRemoveAudio(true)
                    .build()
                val audioMediaItem = MediaItem.Builder()
                    .setUri(audioUri)
                    .setMimeType(audioMimeType)
                    .build()
                val audioOnlyEdited = EditedMediaItem.Builder(audioMediaItem)
                    .setRemoveVideo(true)
                    .build()

                val videoSeq = EditedMediaItemSequence.Builder(listOf(videoOnlyEdited)).build()
                val audioSeq = EditedMediaItemSequence.Builder(listOf(audioOnlyEdited)).build()
                val composition = Composition.Builder(listOf(videoSeq, audioSeq)).build()
                transformer.start(composition, outputPath)
            } else {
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

    private suspend fun downloadBytes(
        url: String,
        headers: Map<String, String>,
        rateLimiter: RateLimiter
    ): ByteArray {
        val req = Request.Builder()
            .url(url)
            .applyHeaders(headers)
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} al descargar segmento")
            val body = resp.body ?: throw IOException("Segmento vacío")
            val bytes = body.bytes()
            rateLimiter.acquire(bytes.size)
            return bytes
        }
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

    companion object {
        const val HEADER_VARIANT_ID = "X-D1dm-Variant-Id"
    }
}
