package com.example.core.storage

import android.content.Context
import android.os.Environment
import com.example.BuildConfig
import com.example.data.local.db.DownloadDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class StorageCleanupReport(
    val freedBytes: Long,
    val deletedFilesCount: Int,
    val duplicatesRemovedCount: Int,
    val wasPostUpdateCleanup: Boolean,
    val timestampMillis: Long
)

/**
 * Cleans up leftover update APKs, stale temporary download fragments/streams,
 * cache leftovers, and duplicate files in app-private storage—automatically
 * after every app update and on manual request.
 */
class StorageCleanupManager(
    private val context: Context,
    private val downloadDao: DownloadDao
) {
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val _lastReport = MutableStateFlow<StorageCleanupReport?>(null)
    val lastReport: StateFlow<StorageCleanupReport?> = _lastReport.asStateFlow()

    suspend fun runStartupMaintenance(keepActiveUpdateApk: Boolean = false): StorageCleanupReport =
        withContext(Dispatchers.IO) {
            val prevVersion = prefs.getInt(KEY_LAST_VERSION_CODE, -1)
            val prevSha = prefs.getString(KEY_LAST_BUILD_SHA, null)
            val currentVersion = BuildConfig.VERSION_CODE
            val currentSha = BuildConfig.BUILD_SHA
            val updatedSinceLastRun = prevVersion != currentVersion || prevSha != currentSha

            val report = performCleanup(
                includeUpdateApks = !keepActiveUpdateApk,
                clearAllTempCaches = updatedSinceLastRun,
                wasPostUpdate = updatedSinceLastRun
            )

            prefs.edit()
                .putInt(KEY_LAST_VERSION_CODE, currentVersion)
                .putString(KEY_LAST_BUILD_SHA, currentSha)
                .putLong(KEY_LAST_CLEANUP_AT, report.timestampMillis)
                .putLong(KEY_LAST_FREED_BYTES, report.freedBytes)
                .apply()

            _lastReport.value = report
            report
        }

    suspend fun runManualCleanup(includeUpdateApks: Boolean = true): StorageCleanupReport =
        withContext(Dispatchers.IO) {
            val report = performCleanup(
                includeUpdateApks = includeUpdateApks,
                clearAllTempCaches = true,
                wasPostUpdate = false
            )
            prefs.edit()
                .putLong(KEY_LAST_CLEANUP_AT, report.timestampMillis)
                .putLong(KEY_LAST_FREED_BYTES, report.freedBytes)
                .apply()
            _lastReport.value = report
            report
        }

    private suspend fun performCleanup(
        includeUpdateApks: Boolean,
        clearAllTempCaches: Boolean,
        wasPostUpdate: Boolean
    ): StorageCleanupReport {
        var freedBytes = 0L
        var deletedCount = 0
        var duplicatesRemoved = 0

        val activeTaskIds = runCatching {
            downloadDao.getByStatuses(ACTIVE_OR_PAUSED_STATUSES).map { it.id }.toSet()
        }.getOrDefault(emptySet())

        // 1. Clean update APK files & temporary APK downloads
        if (includeUpdateApks) {
            val apkStats = cleanUpdateResidues()
            freedBytes += apkStats.freedBytes
            deletedCount += apkStats.deletedCount
        }

        // 2. Clean orphaned or already-completed temporary download parts/streams
        val orphanStats = cleanOrphanedDownloadTemps(activeTaskIds)
        freedBytes += orphanStats.freedBytes
        deletedCount += orphanStats.deletedCount

        // 3. Deduplicate identical files in app-private download directories
        val privateDownloadDirs = listOfNotNull(
            File(context.filesDir, "downloads"),
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        )
        val dedupeStats = deduplicateDirectories(privateDownloadDirs)
        freedBytes += dedupeStats.freedBytes
        deletedCount += dedupeStats.deletedCount
        duplicatesRemoved += dedupeStats.deletedCount

        // 4. Clean stale cache artifacts (preserve WebView persistent profile)
        val cacheStats = cleanCacheResidues(clearAllTempCaches)
        freedBytes += cacheStats.freedBytes
        deletedCount += cacheStats.deletedCount

        return StorageCleanupReport(
            freedBytes = freedBytes,
            deletedFilesCount = deletedCount,
            duplicatesRemovedCount = duplicatesRemoved,
            wasPostUpdateCleanup = wasPostUpdate,
            timestampMillis = System.currentTimeMillis()
        )
    }

    private fun cleanUpdateResidues(): CleanupStats {
        var freed = 0L
        var count = 0

        val updateDirs = listOfNotNull(
            File(context.cacheDir, "updates"),
            context.externalCacheDir?.let { File(it, "updates") }
        )
        for (dir in updateDirs) {
            val stats = deleteDirectoryContents(dir)
            freed += stats.freedBytes
            count += stats.deletedCount
        }

        val rootDirs = listOfNotNull(
            context.cacheDir,
            context.externalCacheDir,
            context.filesDir,
            context.getExternalFilesDir(null)
        )
        for (root in rootDirs) {
            root.listFiles()?.forEach { child ->
                if (child.isFile && isUpdateArtifactName(child.name)) {
                    val len = child.length()
                    if (child.delete()) {
                        freed += len
                        count++
                    }
                }
            }
        }
        return CleanupStats(freed, count)
    }

    private fun cleanOrphanedDownloadTemps(activeTaskIds: Set<Long>): CleanupStats {
        var freed = 0L
        var count = 0

        val partsDir = File(context.filesDir, "d1dm_parts")
        partsDir.listFiles()?.forEach { file ->
            val taskId = parseTaskIdFromName(file.name, prefix = "task_", suffix = ".part")
            if (taskId == null || taskId !in activeTaskIds) {
                val stats = deleteRecursivelyWithStats(file)
                freed += stats.freedBytes
                count += stats.deletedCount
            }
        }

        val streamsDir = File(context.filesDir, "d1dm_streams")
        streamsDir.listFiles()?.forEach { entry ->
            val taskId = parseTaskIdFromName(entry.name, prefix = "task_", suffix = "")
            if (taskId == null || taskId !in activeTaskIds) {
                val stats = deleteRecursivelyWithStats(entry)
                freed += stats.freedBytes
                count += stats.deletedCount
            }
        }

        return CleanupStats(freed, count)
    }

    private fun cleanCacheResidues(clearAllTempCaches: Boolean): CleanupStats {
        var freed = 0L
        var count = 0
        val cacheRoots = listOfNotNull(context.cacheDir, context.externalCacheDir)

        for (root in cacheRoots) {
            if (!root.exists()) continue
            root.listFiles()?.forEach { entry ->
                val name = entry.name.lowercase()
                val shouldClean = when {
                    name == "updates" -> false // already handled above based on keepActiveUpdateApk
                    entry.isFile && (name.endsWith(".tmp") || name.endsWith(".part")) -> true
                    clearAllTempCaches && name !in PROTECTED_CACHE_DIRS -> true
                    else -> false
                }
                if (shouldClean) {
                    val stats = deleteRecursivelyWithStats(entry)
                    freed += stats.freedBytes
                    count += stats.deletedCount
                }
            }
        }
        return CleanupStats(freed, count)
    }

    companion object {
        private const val PREFS_NAME = "d1dm_maintenance"
        private const val KEY_LAST_VERSION_CODE = "last_version_code"
        private const val KEY_LAST_BUILD_SHA = "last_build_sha"
        private const val KEY_LAST_CLEANUP_AT = "last_cleanup_at"
        private const val KEY_LAST_FREED_BYTES = "last_freed_bytes"

        private val ACTIVE_OR_PAUSED_STATUSES = listOf(
            "QUEUED", "SCHEDULED", "PROBE", "DOWNLOADING", "MERGING", "PAUSED"
        )
        private val PROTECTED_CACHE_DIRS = setOf("webview", "org.chromium.android_webview")

        internal data class CleanupStats(val freedBytes: Long, val deletedCount: Int)

        internal fun isUpdateArtifactName(name: String): Boolean {
            val lower = name.lowercase()
            return lower.endsWith(".apk") ||
                lower.endsWith(".apk.tmp") ||
                lower.endsWith(".apk.part")
        }

        internal fun parseTaskIdFromName(name: String, prefix: String, suffix: String): Long? {
            if (!name.startsWith(prefix)) return null
            if (suffix.isNotEmpty() && !name.endsWith(suffix)) return null
            val rawId = name.removePrefix(prefix).let {
                if (suffix.isNotEmpty()) it.removeSuffix(suffix) else it
            }
            return rawId.toLongOrNull()
        }

        internal fun deduplicateDirectories(directories: List<File>): CleanupStats {
            val allFiles = mutableListOf<File>()
            directories.forEach { dir ->
                if (dir.exists()) {
                    dir.walkTopDown().filter { it.isFile && it.length() > 0L }.forEach { allFiles.add(it) }
                }
            }
            if (allFiles.size <= 1) return CleanupStats(0L, 0)

            var freed = 0L
            var removed = 0

            // Group by size first so we only SHA-256 hash potential duplicates
            val bySize = allFiles.groupBy { it.length() }
            for ((_, sameSizeFiles) in bySize) {
                if (sameSizeFiles.size <= 1) continue
                val seenHashes = HashMap<String, File>()
                // Keep the canonical file (shortest filename without _(1) suffix, oldest modified)
                val ordered = sameSizeFiles.sortedWith(
                    compareBy<File> { DUPLICATE_SUFFIX_REGEX.containsMatchIn(it.nameWithoutExtension) }
                        .thenBy { it.name.length }
                        .thenBy { it.lastModified() }
                )
                for (file in ordered) {
                    val hash = computeSha256(file) ?: continue
                    val existing = seenHashes[hash]
                    if (existing == null) {
                        seenHashes[hash] = file
                    } else {
                        val size = file.length()
                        if (file.delete()) {
                            freed += size
                            removed++
                        }
                    }
                }
            }
            return CleanupStats(freed, removed)
        }

        private val DUPLICATE_SUFFIX_REGEX = Regex("""_\(\d+\)$| \(\d+\)$""")

        private fun computeSha256(file: File): String? = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n == -1) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()

        internal fun deleteDirectoryContents(dir: File): CleanupStats {
            if (!dir.exists() || !dir.isDirectory) return CleanupStats(0L, 0)
            var freed = 0L
            var count = 0
            dir.listFiles()?.forEach { child ->
                val stats = deleteRecursivelyWithStats(child)
                freed += stats.freedBytes
                count += stats.deletedCount
            }
            return CleanupStats(freed, count)
        }

        private fun deleteRecursivelyWithStats(target: File): CleanupStats {
            if (!target.exists()) return CleanupStats(0L, 0)
            if (target.isFile) {
                val len = target.length()
                return if (target.delete()) CleanupStats(len, 1) else CleanupStats(0L, 0)
            }
            var freed = 0L
            var count = 0
            target.listFiles()?.forEach { child ->
                val stats = deleteRecursivelyWithStats(child)
                freed += stats.freedBytes
                count += stats.deletedCount
            }
            target.delete()
            return CleanupStats(freed, count)
        }
    }
}
