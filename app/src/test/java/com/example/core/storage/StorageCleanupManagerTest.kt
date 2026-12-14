package com.example.core.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageCleanupManagerTest {

    private lateinit var context: Context
    private lateinit var dao: FakeCleanupDownloadDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dao = FakeCleanupDownloadDao()
    }

    @Test
    fun runStartupMaintenance_cleansUpdateApksOrphanedTempsAndDuplicates() = runBlocking {
        // Active task id=10 should keep its temp part, completed/orphaned id=20 & id=99 should be deleted
        dao.insertDownload(stubEntity(id = 10L, status = DownloadStatus.PAUSED.name))
        dao.insertDownload(stubEntity(id = 20L, status = DownloadStatus.COMPLETED.name))

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val staleApk = File(updatesDir, "d1dm-update.apk").apply { writeBytes(ByteArray(4096) { 1 }) }
        val staleTmp = File(updatesDir, "d1dm-update.apk.tmp").apply { writeBytes(ByteArray(1024) { 2 }) }
        val strayApk = File(context.cacheDir, "old_release.apk").apply { writeBytes(ByteArray(2048) { 3 }) }

        val partsDir = File(context.filesDir, "d1dm_parts").apply { mkdirs() }
        val activePart = File(partsDir, "task_10.part").apply { writeBytes(ByteArray(512) { 4 }) }
        val completedPart = File(partsDir, "task_20.part").apply { writeBytes(ByteArray(2048) { 5 }) }

        val streamsDir = File(context.filesDir, "d1dm_streams").apply { mkdirs() }
        val activeStream = File(streamsDir, "task_10").apply { mkdirs() }
        val activeStreamFile = File(activeStream, "dual_video.mp4").apply { writeBytes(ByteArray(256) { 6 }) }
        val orphanStream = File(streamsDir, "task_99").apply { mkdirs() }
        File(orphanStream, "dual_video.mp4").apply { writeBytes(ByteArray(4096) { 7 }) }

        val downloadsDir = File(context.filesDir, "downloads/D1dm/Videos").apply { mkdirs() }
        val payload = ByteArray(1500) { idx -> (idx % 127).toByte() }
        val original = File(downloadsDir, "clip.mp4").apply { writeBytes(payload) }
        val duplicate = File(downloadsDir, "clip_(1).mp4").apply { writeBytes(payload) }

        val manager = StorageCleanupManager(context, dao)
        val report = manager.runStartupMaintenance(keepActiveUpdateApk = false)

        assertTrue(report.wasPostUpdateCleanup)
        assertFalse("Update APK must be removed", staleApk.exists())
        assertFalse("Update temp APK must be removed", staleTmp.exists())
        assertFalse("Stray APK must be removed", strayApk.exists())
        assertFalse("Completed task part must be removed", completedPart.exists())
        assertFalse("Orphaned stream dir must be removed", orphanStream.exists())
        assertTrue("Active paused part must be preserved", activePart.exists())
        assertTrue("Active paused stream must be preserved", activeStreamFile.exists())
        assertTrue("Original download must be kept", original.exists())
        assertFalse("Exact duplicate file must be removed", duplicate.exists())
        assertEquals(1, report.duplicatesRemovedCount)
        assertTrue(report.freedBytes >= 4096 + 1024 + 2048 + 2048 + 4096 + 1500)
    }

    private fun stubEntity(id: Long, status: String) = DownloadEntity(
        id = id,
        url = "https://example.com/$id.mp4",
        fileName = "$id.mp4",
        mimeType = "video/mp4",
        downloadType = DownloadType.VIDEO.name,
        streamFormat = StreamFormat.DIRECT.name,
        totalBytes = 1000L,
        downloadedBytes = 500L,
        speedBytesPerSec = 0L,
        connectionsCount = 4,
        supportsRange = true,
        status = status,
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

private class FakeCleanupDownloadDao : DownloadDao {
    private val rows = MutableStateFlow<List<DownloadEntity>>(emptyList())

    override fun observeAllDownloads(): Flow<List<DownloadEntity>> = rows
    override suspend fun getById(id: Long): DownloadEntity? = rows.value.firstOrNull { it.id == id }
    override fun observeById(id: Long): Flow<DownloadEntity?> = rows.map { l -> l.firstOrNull { it.id == id } }
    override suspend fun getByStatuses(statuses: List<String>): List<DownloadEntity> =
        rows.value.filter { it.status in statuses }
    override suspend fun countActiveDownloads(): Int = 0
    override suspend fun insertDownload(entity: DownloadEntity): Long {
        rows.value = rows.value + entity
        return entity.id
    }
    override suspend fun updateDownload(entity: DownloadEntity) {}
    override suspend fun updateStatus(id: Long, status: String, errorMessage: String?, updatedAt: Long) {}
    override suspend fun updateProgress(id: Long, downloadedBytes: Long, speedBytesPerSec: Long, updatedAt: Long) {}
    override suspend fun deleteDownloadById(id: Long) {}
    override suspend fun clearFinishedDownloads() {}
    override suspend fun getSegments(downloadId: Long): List<SegmentEntity> = emptyList()
    override suspend fun insertSegments(segments: List<SegmentEntity>) {}
    override suspend fun updateSegmentProgress(downloadId: Long, segmentIndex: Int, downloadedBytes: Long, status: String) {}
    override suspend fun deleteSegmentsForDownload(downloadId: Long) {}
}
