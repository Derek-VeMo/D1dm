package com.example.engine.download

import com.example.core.network.CookieBridge
import com.example.core.network.RateLimiter
import com.example.core.storage.DownloadStorage
import com.example.core.storage.FileTypeClassifier
import com.example.data.local.db.DownloadDao
import com.example.data.local.db.DownloadEntity
import com.example.data.local.db.SegmentEntity
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadType
import com.example.domain.model.StreamFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class SegmentedDownloaderTest {

    private lateinit var tempDir: File
    private lateinit var storage: TempDirDownloadStorage
    private lateinit var dao: InMemoryDownloadDao
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("d1dm_dl_test").toFile()
        storage = TempDirDownloadStorage(tempDir)
        dao = InMemoryDownloadDao()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `planSegments splits file into 16 contiguous segments when ranges supported`() {
        val total = 16L * 1024L * 1024L + 13L
        val segments = SegmentedDownloader.planSegments(
            downloadId = 1L,
            totalBytes = total,
            supportsRange = true,
            requestedConnections = 16,
            minSegmentSizeBytes = 1024L
        )
        assertEquals(16, segments.size)
        assertEquals(0L, segments.first().startByte)
        assertEquals(total - 1L, segments.last().endByte)
        var covered = 0L
        for (i in segments.indices) {
            if (i > 0) {
                assertEquals(segments[i - 1].endByte + 1L, segments[i].startByte)
            }
            covered += (segments[i].endByte - segments[i].startByte + 1L)
        }
        assertEquals(total, covered)
    }

    @Test
    fun `planSegments falls back to single connection when ranges unsupported`() {
        val segments = SegmentedDownloader.planSegments(
            downloadId = 1L,
            totalBytes = 10_000_000L,
            supportsRange = false,
            requestedConnections = 16
        )
        assertEquals(1, segments.size)
        assertEquals(0L, segments[0].startByte)
        assertEquals(9_999_999L, segments[0].endByte)
    }

    @Test
    fun `segmented download completes byte-accurate file across 8 connections`() = runBlocking {
        val payload = ByteArray(64 * 1024) { idx -> (idx % 251).toByte() }
        val rangeCalls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", payload.size)
                        .setHeader("Accept-Ranges", "bytes")
                        .setHeader("Content-Type", "application/octet-stream")
                }
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    rangeCalls.incrementAndGet()
                    val bounds = range.removePrefix("bytes=").split("-")
                    val start = bounds[0].toInt()
                    val end = bounds[1].toIntOrNull()?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                    val slice = payload.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .setHeader("Content-Length", slice.size)
                        .setBody(Buffer().write(slice))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size)
                    .setBody(Buffer().write(payload))
            }
        }

        val url = server.url("/sample.bin").toString()
        val id = dao.insertDownload(newEntity(url, "sample.bin", DownloadType.OTHER, connections = 8))

        val downloader = SegmentedDownloader(
            okHttpClient = CookieBridge.createSharedOkHttpClient(),
            downloadDao = dao,
            storageManager = storage,
            minSegmentSizeBytes = 1024L
        )

        val result = downloader.execute(
            taskId = id,
            maxConnectionsLimit = 8,
            speedLimitKBps = 0,
            shouldPause = { false }
        )

        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)
        val saved = dao.getById(id)!!
        assertEquals(DownloadStatus.COMPLETED.name, saved.status)
        assertTrue(saved.supportsRange)
        assertEquals(8, saved.connectionsCount)
        assertTrue(rangeCalls.get() >= 8)
        assertArrayEquals(payload, File(saved.outputUri!!).readBytes())
    }

    @Test
    fun `download falls back to 1 connection when server does not support ranges`() = runBlocking {
        val payload = ByteArray(16 * 1024) { idx -> ((idx * 7) % 256).toByte() }

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size)
                    .setHeader("Content-Type", "application/zip")
                    .apply {
                        if (request.method != "HEAD") setBody(Buffer().write(payload))
                    }
            }
        }

        val url = server.url("/archive.zip").toString()
        val id = dao.insertDownload(newEntity(url, "archive.zip", DownloadType.ARCHIVE, connections = 12))

        val downloader = SegmentedDownloader(
            okHttpClient = CookieBridge.createSharedOkHttpClient(),
            downloadDao = dao,
            storageManager = storage,
            minSegmentSizeBytes = 1024L
        )

        val result = downloader.execute(
            taskId = id,
            maxConnectionsLimit = 12,
            speedLimitKBps = 0,
            shouldPause = { false }
        )

        assertTrue(result.isSuccess)
        val saved = dao.getById(id)!!
        assertFalse(saved.supportsRange)
        assertEquals(1, saved.connectionsCount)
        assertArrayEquals(payload, File(saved.outputUri!!).readBytes())
    }

    @Test
    fun `paused download resumes from persisted segments without losing data`() = runBlocking {
        val payload = ByteArray(32 * 1024) { idx -> (idx % 199).toByte() }
        val pauseChecks = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", payload.size)
                        .setHeader("Accept-Ranges", "bytes")
                }
                val range = request.getHeader("Range") ?: ""
                val bounds = range.removePrefix("bytes=").split("-")
                val start = bounds[0].toInt()
                val end = bounds[1].toIntOrNull()?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                val slice = payload.copyOfRange(start, end + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setHeader("Content-Length", slice.size)
                    .setBody(Buffer().write(slice))
            }
        }

        val url = server.url("/resumable.mp4").toString()
        val id = dao.insertDownload(newEntity(url, "resumable.mp4", DownloadType.VIDEO, connections = 4))

        val downloader = SegmentedDownloader(
            okHttpClient = CookieBridge.createSharedOkHttpClient(),
            downloadDao = dao,
            storageManager = storage,
            minSegmentSizeBytes = 1024L
        )

        val firstRun = downloader.execute(
            taskId = id,
            maxConnectionsLimit = 4,
            speedLimitKBps = 0,
            shouldPause = { pauseChecks.incrementAndGet() > 2 }
        )
        assertTrue(firstRun.isFailure)
        assertEquals(DownloadStatus.PAUSED.name, dao.getById(id)!!.status)

        dao.updateStatus(id, DownloadStatus.QUEUED.name)
        val resumedRun = downloader.execute(
            taskId = id,
            maxConnectionsLimit = 4,
            speedLimitKBps = 0,
            shouldPause = { false }
        )
        assertTrue(resumedRun.isSuccess)
        val doneState = dao.getById(id)!!
        assertEquals(DownloadStatus.COMPLETED.name, doneState.status)
        assertArrayEquals(payload, File(doneState.outputUri!!).readBytes())
    }

    @Test
    fun `fileTypeClassifier categorizes types and resolves names accurately`() {
        assertEquals(DownloadType.VIDEO, FileTypeClassifier.classify("movie.mp4", "video/mp4"))
        assertEquals(DownloadType.AUDIO, FileTypeClassifier.classify("song.m4a", "audio/mp4"))
        assertEquals(DownloadType.DOCUMENT, FileTypeClassifier.classify("report.pdf", "application/pdf"))
        assertEquals(DownloadType.ARCHIVE, FileTypeClassifier.classify("pack.zip", "application/zip"))
        assertEquals(DownloadType.IMAGE, FileTypeClassifier.classify("photo.webp", "image/webp"))

        val dispName = FileTypeClassifier.parseContentDispositionFileName(
            """attachment; filename*=UTF-8''mi%20video.mp4"""
        )
        assertEquals("mi video.mp4", dispName)
        assertEquals(StreamFormat.HLS, FileTypeClassifier.detectStreamFormat("https://cdn.site/master.m3u8?token=1"))
        assertEquals(StreamFormat.DASH, FileTypeClassifier.detectStreamFormat("https://cdn.site/manifest.mpd"))
    }

    @Test
    fun `rateLimiter throttles throughput near configured limit`() = runBlocking {
        val limiter = RateLimiter(bytesPerSecond = 20_000L)
        val start = System.currentTimeMillis()
        repeat(4) {
            limiter.acquire(2_500)
        }
        val elapsed = System.currentTimeMillis() - start
        assertTrue("Expected throttling delay, took ${elapsed}ms", elapsed >= 300L)
    }

    @Test
    fun `segmented download completes cleanly when server caps 206 chunk responses`() = runBlocking {
        val payload = ByteArray(24 * 1024) { idx -> ((idx * 13 + 5) % 251).toByte() }

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", payload.size)
                        .setHeader("Accept-Ranges", "bytes")
                        .setHeader("Content-Type", "application/octet-stream")
                }
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val bounds = range.removePrefix("bytes=").split("-")
                    val start = bounds[0].toInt()
                    val requestedEnd = bounds[1].toIntOrNull()?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                    // Simulate CDN capping each 206 response to at most 1500 bytes
                    val cappedEnd = minOf(requestedEnd, start + 1499)
                    val slice = payload.copyOfRange(start, cappedEnd + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-$cappedEnd/${payload.size}")
                        .setHeader("Content-Length", slice.size)
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(400)
            }
        }

        val url = server.url("/capped_video.mp4").toString()
        val id = dao.insertDownload(newEntity(url, "capped_video.mp4", DownloadType.VIDEO, connections = 4))

        val downloader = SegmentedDownloader(
            okHttpClient = CookieBridge.createSharedOkHttpClient(),
            downloadDao = dao,
            storageManager = storage,
            minSegmentSizeBytes = 1024L
        )

        val result = downloader.execute(
            taskId = id,
            maxConnectionsLimit = 4,
            speedLimitKBps = 0,
            shouldPause = { false }
        )

        assertTrue("Expected success but got ${result.exceptionOrNull()}", result.isSuccess)
        val saved = dao.getById(id)!!
        assertEquals("video/mp4", saved.mimeType)
        assertArrayEquals(payload, File(saved.outputUri!!).readBytes())
    }

    @Test
    fun `normalizeMimeType strips codec parameters and infers from filename`() {
        assertEquals("video/mp4", FileTypeClassifier.normalizeMimeType("""video/mp4; codecs="avc1.640028"""", "clip.mp4"))
        assertEquals("video/mp4", FileTypeClassifier.normalizeMimeType("application/octet-stream", "clip.mp4"))
        assertEquals("audio/mp4", FileTypeClassifier.normalizeMimeType(null, "track.m4a"))
    }

    private fun newEntity(url: String, fileName: String, type: DownloadType, connections: Int) = DownloadEntity(
        url = url,
        fileName = fileName,
        mimeType = "application/octet-stream",
        downloadType = type.name,
        streamFormat = StreamFormat.DIRECT.name,
        totalBytes = -1L,
        downloadedBytes = 0L,
        speedBytesPerSec = 0L,
        connectionsCount = connections,
        supportsRange = false,
        status = DownloadStatus.QUEUED.name,
        wifiOnly = false,
        scheduledAtMillis = null,
        speedLimitKBps = 0,
        outputUri = null,
        localTempPath = null,
        headersJson = null,
        errorMessage = null,
        createdAt = 1L,
        updatedAt = 1L
    )
}

private class TempDirDownloadStorage(private val root: File) : DownloadStorage {
    override fun getTempPartFile(downloadId: Long): File =
        File(root, "parts/task_$downloadId.part").apply { parentFile?.mkdirs() }

    override fun getTempStreamDir(downloadId: Long): File =
        File(root, "streams/task_$downloadId").apply { mkdirs() }

    override fun cleanupTempFiles(downloadId: Long) {
        getTempPartFile(downloadId).delete()
        getTempStreamDir(downloadId).deleteRecursively()
    }

    override fun saveCompletedFile(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        type: DownloadType
    ): String {
        val dest = File(root, "completed/${type.folderName}/$fileName").apply { parentFile?.mkdirs() }
        sourceFile.copyTo(dest, overwrite = true)
        sourceFile.delete()
        return dest.absolutePath
    }
}

private class InMemoryDownloadDao : DownloadDao {
    private val rows = MutableStateFlow<List<DownloadEntity>>(emptyList())
    private val segments = mutableMapOf<Long, MutableList<SegmentEntity>>()
    private var nextId = 1L

    override fun observeAllDownloads(): Flow<List<DownloadEntity>> = rows
    override suspend fun getById(id: Long): DownloadEntity? = rows.value.firstOrNull { it.id == id }
    override fun observeById(id: Long): Flow<DownloadEntity?> = rows.map { l -> l.firstOrNull { it.id == id } }
    override suspend fun getByStatuses(statuses: List<String>): List<DownloadEntity> =
        rows.value.filter { it.status in statuses }
    override suspend fun countActiveDownloads(): Int =
        rows.value.count { it.status in setOf("PROBE", "DOWNLOADING", "MERGING") }

    override suspend fun insertDownload(entity: DownloadEntity): Long {
        val id = if (entity.id == 0L) nextId++ else entity.id
        rows.value = rows.value + entity.copy(id = id)
        return id
    }

    override suspend fun updateDownload(entity: DownloadEntity) {
        rows.value = rows.value.map { if (it.id == entity.id) entity else it }
    }

    override suspend fun updateStatus(id: Long, status: String, errorMessage: String?, updatedAt: Long) {
        rows.value = rows.value.map {
            if (it.id == id) it.copy(status = status, errorMessage = errorMessage, updatedAt = updatedAt) else it
        }
    }

    override suspend fun updateProgress(id: Long, downloadedBytes: Long, speedBytesPerSec: Long, updatedAt: Long) {
        rows.value = rows.value.map {
            if (it.id == id) it.copy(downloadedBytes = downloadedBytes, speedBytesPerSec = speedBytesPerSec, updatedAt = updatedAt) else it
        }
    }

    override suspend fun deleteDownloadById(id: Long) {
        rows.value = rows.value.filterNot { it.id == id }
    }

    override suspend fun clearFinishedDownloads() {
        rows.value = rows.value.filterNot { it.status in setOf("COMPLETED", "FAILED", "CANCELLED") }
    }

    override suspend fun getSegments(downloadId: Long): List<SegmentEntity> =
        segments[downloadId].orEmpty()

    override suspend fun insertSegments(segments: List<SegmentEntity>) {
        segments.firstOrNull()?.downloadId?.let { id ->
            this.segments[id] = segments.toMutableList()
        }
    }

    override suspend fun updateSegmentProgress(downloadId: Long, segmentIndex: Int, downloadedBytes: Long, status: String) {
        val list = segments[downloadId] ?: return
        val idx = list.indexOfFirst { it.segmentIndex == segmentIndex }
        if (idx >= 0) {
            list[idx] = list[idx].copy(downloadedBytes = downloadedBytes, status = status)
        }
    }

    override suspend fun deleteSegmentsForDownload(downloadId: Long) {
        segments.remove(downloadId)
    }
}
