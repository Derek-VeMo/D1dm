package com.example.engine.browser

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
private data class PersistedFilterEntry(
    val id: String,
    val enabled: Boolean,
    val ruleCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val etag: String? = null
)

@Serializable
private data class PersistedFilterMetadata(
    val entries: List<PersistedFilterEntry> = emptyList()
)

/**
 * Manages disk-cached ABP/uBO/Brave filter lists, ETag-aware background updates,
 * runtime per-list toggles, and hot-reloading into [AdBlocker] without restarting.
 */
class FilterListManager(
    private val baseDir: File,
    private val okHttpClient: OkHttpClient,
    private val adBlocker: AdBlocker,
    private val urlOverrides: Map<FilterListId, String> = emptyMap(),
    private val maxLinesPerList: Int = DEFAULT_MAX_LINES_PER_LIST
) {
    constructor(
        context: Context,
        okHttpClient: OkHttpClient,
        adBlocker: AdBlocker
    ) : this(
        baseDir = File(context.filesDir, "adblock_lists"),
        okHttpClient = okHttpClient,
        adBlocker = adBlocker
    )

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }
    private val ioMutex = Mutex()
    private val etags = mutableMapOf<FilterListId, String>()

    private val _listsState = MutableStateFlow(defaultStates())
    val listsState: StateFlow<List<FilterListState>> = _listsState.asStateFlow()

    private val _isUpdating = MutableStateFlow(false)
    val isUpdating: StateFlow<Boolean> = _isUpdating.asStateFlow()

    suspend fun initializeFromCache(customRules: List<String>? = null): Boolean = withContext(Dispatchers.IO) {
        val nativeCache = File(baseDir, NativeAdBlockEngine.CACHE_VERSION_FILE)
        val loadedStates = ioMutex.withLock {
            ensureDir()
            readMetadataLocked().also { _listsState.value = it }
        }
        val nativeReady = adBlocker.tryLoadNativeBinaryCache(nativeCache)
        val (combinedRules, hasMissingEnabledCache) = ioMutex.withLock {
            val rules = loadEnabledRulesLocked(loadedStates)
            val missing = loadedStates.any { it.enabled && !listFile(it.id).exists() }
            rules to missing
        }
        adBlocker.reloadFilterPacks(
            packRules = combinedRules,
            customRules = customRules,
            nativeCacheFile = if (nativeReady) null else nativeCache,
            compileNative = !nativeReady
        )
        loadedStates.any { it.enabled && it.ruleCount > 0 } && !hasMissingEnabledCache
    }

    suspend fun hasMissingEnabledCaches(): Boolean = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            ensureDir()
            val states = readMetadataLocked()
            states.any { it.enabled && (!listFile(it.id).exists() || listFile(it.id).length() == 0L) }
        }
    }

    suspend fun toggleList(id: FilterListId, enabled: Boolean) = withContext(Dispatchers.IO) {
        if (_listsState.value.firstOrNull { it.id == id }?.enabled == enabled) return@withContext
        var shouldDownload = false
        val rulesAfterToggle = ioMutex.withLock {
            ensureDir()
            val updated = _listsState.value.map { st ->
                if (st.id == id) st.copy(enabled = enabled, lastError = null) else st
            }
            _listsState.value = updated
            writeMetadataLocked(updated)
            if (enabled && (!listFile(id).exists() || listFile(id).length() == 0L)) {
                shouldDownload = true
            }
            loadEnabledRulesLocked(updated)
        }
        adBlocker.reloadFilterPacks(
            packRules = rulesAfterToggle,
            nativeCacheFile = File(baseDir, NativeAdBlockEngine.CACHE_VERSION_FILE)
        )
        if (shouldDownload) {
            updateList(id)
        }
    }

    suspend fun updateAllEnabledLists(): Boolean = withContext(Dispatchers.IO) {
        _isUpdating.value = true
        var allSucceeded = true
        try {
            val enabledIds = _listsState.value.filter { it.enabled }.map { it.id }
            val results = coroutineScope {
                enabledIds.map { id ->
                    async { fetchAndPersistList(id) }
                }.awaitAll()
            }
            allSucceeded = results.all { it != null }
            if (results.any { it?.changed == true }) {
                val combined = ioMutex.withLock {
                    loadEnabledRulesLocked(_listsState.value)
                }
                adBlocker.reloadFilterPacks(
                    packRules = combined,
                    nativeCacheFile = File(baseDir, NativeAdBlockEngine.CACHE_VERSION_FILE)
                )
            }
        } finally {
            _isUpdating.value = false
        }
        allSucceeded
    }

    suspend fun updateList(id: FilterListId): Boolean = withContext(Dispatchers.IO) {
        _isUpdating.value = true
        try {
            val outcome = fetchAndPersistList(id)
            if (outcome?.changed == true) {
                val combined = ioMutex.withLock {
                    loadEnabledRulesLocked(_listsState.value)
                }
                adBlocker.reloadFilterPacks(
                    packRules = combined,
                    nativeCacheFile = File(baseDir, NativeAdBlockEngine.CACHE_VERSION_FILE)
                )
            }
            outcome != null
        } finally {
            _isUpdating.value = false
        }
    }

    private suspend fun fetchAndPersistList(id: FilterListId): FetchOutcome? {
        markListUpdating(id, true, null)
        val url = urlOverrides[id] ?: id.downloadUrl
        val cachedFile = listFile(id)
        val existingEtag = ioMutex.withLock {
            if (cachedFile.exists() && cachedFile.length() > 0L) etags[id] else null
        }

        val result = runCatching {
            val client = okHttpClient.newBuilder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS)
                .build()
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "D1dm-Shields/1.0")
            if (!existingEtag.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", existingEtag)
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                when (resp.code) {
                    304 -> {
                        val existingCount = countFileLines(cachedFile)
                        FetchOutcome.NotModified(existingCount, resp.header("ETag") ?: existingEtag)
                    }
                    in 200..299 -> {
                        val body = resp.body ?: error("Respuesta vacía")
                        ensureDir()
                        val tmpFile = File(baseDir, "${id.id}.txt.tmp")
                        var count = 0
                        body.charStream().buffered().use { reader ->
                            tmpFile.bufferedWriter().use { writer ->
                                while (count < maxLinesPerList) {
                                    val raw = reader.readLine() ?: break
                                    val line = raw.trim()
                                    if (!isFilterRuleLine(line)) continue
                                    writer.write(line)
                                    writer.newLine()
                                    count++
                                }
                            }
                        }
                        if (cachedFile.exists()) {
                            cachedFile.delete()
                        }
                        if (!tmpFile.renameTo(cachedFile)) {
                            tmpFile.copyTo(cachedFile, overwrite = true)
                            tmpFile.delete()
                        }
                        FetchOutcome.Updated(count, resp.header("ETag"))
                    }
                    else -> error("HTTP ${resp.code}")
                }
            }
        }

        return result.fold(
            onSuccess = { outcome ->
                ioMutex.withLock {
                    val now = System.currentTimeMillis()
                    if (!outcome.etag.isNullOrBlank()) {
                        etags[id] = outcome.etag
                    }
                    val updated = _listsState.value.map { st ->
                        if (st.id == id) {
                            st.copy(
                                ruleCount = outcome.ruleCount,
                                lastUpdatedMs = now,
                                isUpdating = false,
                                lastError = null
                            )
                        } else {
                            st
                        }
                    }
                    _listsState.value = updated
                    writeMetadataLocked(updated)
                }
                outcome
            },
            onFailure = { err ->
                markListUpdating(id, false, err.message ?: "Error al descargar")
                null
            }
        )
    }

    private fun markListUpdating(id: FilterListId, updating: Boolean, error: String?) {
        _listsState.update { list ->
            list.map { st ->
                if (st.id == id) st.copy(isUpdating = updating, lastError = error) else st
            }
        }
    }

    private fun loadEnabledRulesLocked(states: List<FilterListState>): List<String> {
        val combined = ArrayList<String>(4096)
        for (state in states) {
            if (!state.enabled) continue
            val file = listFile(state.id)
            if (!file.exists()) continue
            runCatching {
                file.bufferedReader().useLines { seq ->
                    var count = 0
                    for (line in seq) {
                        if (count >= maxLinesPerList) break
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            combined.add(trimmed)
                            count++
                        }
                    }
                }
            }
        }
        return combined
    }

    private fun readMetadataLocked(): List<FilterListState> {
        val metaFile = File(baseDir, METADATA_FILE)
        val persistedById = if (metaFile.exists()) {
            runCatching {
                val parsed = json.decodeFromString<PersistedFilterMetadata>(metaFile.readText())
                parsed.entries.associateBy { it.id }
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        return FilterListId.entries.map { id ->
            val saved = persistedById[id.id]
            val cachedFile = listFile(id)
            if (saved != null) {
                if (!saved.etag.isNullOrBlank()) {
                    etags[id] = saved.etag
                }
                val resolvedCount = if (saved.ruleCount > 0 || !cachedFile.exists()) {
                    saved.ruleCount
                } else {
                    countFileLines(cachedFile)
                }
                FilterListState(
                    id = id,
                    enabled = saved.enabled,
                    ruleCount = resolvedCount,
                    lastUpdatedMs = saved.lastUpdatedMs,
                    isUpdating = false,
                    lastError = null
                )
            } else {
                FilterListState(
                    id = id,
                    enabled = id.defaultEnabled,
                    ruleCount = if (cachedFile.exists()) countFileLines(cachedFile) else 0,
                    lastUpdatedMs = if (cachedFile.exists()) cachedFile.lastModified() else 0L
                )
            }
        }
    }

    private fun writeMetadataLocked(states: List<FilterListState>) {
        ensureDir()
        val payload = PersistedFilterMetadata(
            entries = states.map { st ->
                PersistedFilterEntry(
                    id = st.id.id,
                    enabled = st.enabled,
                    ruleCount = st.ruleCount,
                    lastUpdatedMs = st.lastUpdatedMs,
                    etag = etags[st.id]
                )
            }
        )
        val tmp = File(baseDir, "$METADATA_FILE.tmp")
        val dst = File(baseDir, METADATA_FILE)
        tmp.writeText(json.encodeToString(payload))
        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
    }

    private fun ensureDir() {
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
    }

    private fun listFile(id: FilterListId): File = File(baseDir, "${id.id}.txt")

    private fun countFileLines(file: File): Int {
        if (!file.exists()) return 0
        var count = 0
        runCatching {
            file.bufferedReader().useLines { seq ->
                seq.forEach { if (it.isNotBlank()) count++ }
            }
        }
        return count
    }

    private fun isFilterRuleLine(line: String): Boolean {
        if (line.isEmpty() || line.length > 1024) return false
        if (line.startsWith("!") || line.startsWith("[")) return false
        if (line.startsWith("#") && !line.startsWith("##") && !line.startsWith("#@#") && !line.startsWith("#?#")) {
            return false
        }
        return true
    }

    private sealed class FetchOutcome(
        val ruleCount: Int,
        val etag: String?,
        val changed: Boolean
    ) {
        class Updated(ruleCount: Int, etag: String?) : FetchOutcome(ruleCount, etag, changed = true)
        class NotModified(ruleCount: Int, etag: String?) : FetchOutcome(ruleCount, etag, changed = false)
    }

    companion object {
        const val DEFAULT_MAX_LINES_PER_LIST = 75_000
        private const val METADATA_FILE = "metadata.json"

        private fun defaultStates(): List<FilterListState> = FilterListId.entries.map { id ->
            FilterListState(
                id = id,
                enabled = id.defaultEnabled
            )
        }
    }
}
