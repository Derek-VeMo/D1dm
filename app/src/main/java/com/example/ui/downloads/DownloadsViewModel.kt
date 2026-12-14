package com.example.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.network.CookieBridge
import com.example.core.storage.FileTypeClassifier
import com.example.core.storage.ScopedStorageManager
import com.example.data.repository.DownloadRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.DownloadContainer
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import com.example.domain.model.MediaCandidate
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import com.example.engine.media.HlsDashDownloader
import com.example.engine.media.YouTubeExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DownloadFilter(val label: String) {
    ALL("Todas"),
    ACTIVE("Activas"),
    SCHEDULED("Programadas"),
    COMPLETED("Completadas")
}

data class DownloadsUiState(
    val downloads: List<DownloadTask> = emptyList(),
    val selectedFilter: DownloadFilter = DownloadFilter.ALL,
    val settings: AppSettings = AppSettings(),
    val showNewDownloadDialog: Boolean = false,
    val isExtractingYouTube: Boolean = false,
    val youtubeCandidatePrompt: MediaCandidate? = null,
    val youtubeErrorMessage: String? = null
) {
    val filteredDownloads: List<DownloadTask>
        get() = when (selectedFilter) {
            DownloadFilter.ALL -> downloads
            DownloadFilter.ACTIVE -> downloads.filter {
                it.status.isActive || it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.PAUSED
            }
            DownloadFilter.SCHEDULED -> downloads.filter { it.status == DownloadStatus.SCHEDULED }
            DownloadFilter.COMPLETED -> downloads.filter { it.status == DownloadStatus.COMPLETED }
        }
}

class DownloadsViewModel(
    private val downloadRepository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    val storageManager: ScopedStorageManager,
    private val youTubeExtractor: YouTubeExtractor? = null
) : ViewModel() {

    private val _filter = MutableStateFlow(DownloadFilter.ALL)
    private val _showNewDialog = MutableStateFlow(false)
    private val _isExtractingYouTube = MutableStateFlow(false)
    private val _youtubeCandidatePrompt = MutableStateFlow<MediaCandidate?>(null)
    private val _youtubeError = MutableStateFlow<String?>(null)

    val uiState: StateFlow<DownloadsUiState> = combine(
        downloadRepository.allDownloads,
        _filter,
        settingsRepository.settings,
        _showNewDialog,
        _isExtractingYouTube,
        _youtubeCandidatePrompt,
        _youtubeError
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val list = values[0] as List<DownloadTask>
        val filter = values[1] as DownloadFilter
        val settings = values[2] as AppSettings
        val showDialog = values[3] as Boolean
        val extractingYt = values[4] as Boolean
        val ytCandidate = values[5] as MediaCandidate?
        val ytError = values[6] as String?
        DownloadsUiState(
            downloads = list,
            selectedFilter = filter,
            settings = settings,
            showNewDownloadDialog = showDialog,
            isExtractingYouTube = extractingYt,
            youtubeCandidatePrompt = ytCandidate,
            youtubeErrorMessage = ytError
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DownloadsUiState()
    )

    fun setFilter(filter: DownloadFilter) {
        _filter.value = filter
    }

    fun openNewDownloadDialog() {
        _youtubeError.value = null
        _showNewDialog.value = true
    }

    fun closeNewDownloadDialog() {
        _showNewDialog.value = false
    }

    fun dismissYouTubePrompt() {
        _youtubeCandidatePrompt.value = null
        _youtubeError.value = null
    }

    fun startNewDownload(
        url: String,
        fileName: String?,
        connections: Int,
        wifiOnly: Boolean,
        scheduledAtMillis: Long?,
        speedLimitKBps: Int
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        val extractor = youTubeExtractor
        if (extractor != null && YouTubeExtractor.isYouTubeUrl(cleanUrl)) {
            _showNewDialog.value = false
            _isExtractingYouTube.value = true
            _youtubeError.value = null
            viewModelScope.launch {
                val candidate = extractor.extractCandidate(cleanUrl, "downloads")
                _isExtractingYouTube.value = false
                if (candidate != null) {
                    _youtubeCandidatePrompt.value = if (!fileName.isNullOrBlank()) {
                        candidate.copy(title = fileName)
                    } else candidate
                } else {
                    _youtubeError.value = "No se pudieron extraer las calidades de este video de YouTube."
                }
            }
            return
        }

        viewModelScope.launch {
            downloadRepository.enqueueDownload(
                url = cleanUrl,
                suggestedFileName = fileName?.takeIf { it.isNotBlank() },
                connectionsCount = connections,
                wifiOnly = wifiOnly,
                scheduledAtMillis = scheduledAtMillis,
                speedLimitKBps = speedLimitKBps
            )
            _showNewDialog.value = false
        }
    }

    fun enqueueYouTubeVariant(
        candidate: MediaCandidate,
        chosenVariant: StreamVariant?,
        containerOverride: DownloadContainer? = null,
        selectedAudioVariant: StreamVariant? = null,
        clipStartMs: Long? = null,
        clipEndMs: Long? = null
    ) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            val resolvedVariant = chosenVariant ?: candidate.variants.firstOrNull()
            val wantAudioOnly = resolvedVariant?.isAudioOnly == true || containerOverride == DownloadContainer.M4A
            val hasTrim = (clipStartMs != null && clipStartMs > 0L) || (clipEndMs != null && clipEndMs > 0L)

            var resolvedFormat = resolvedVariant?.formatOverride ?: candidate.format
            var targetUrl = resolvedVariant?.url ?: candidate.url

            if (wantAudioOnly && selectedAudioVariant != null &&
                selectedAudioVariant.formatOverride == StreamFormat.DIRECT &&
                !hasTrim
            ) {
                targetUrl = selectedAudioVariant.url
                resolvedFormat = StreamFormat.DIRECT
            } else if ((hasTrim || wantAudioOnly) && resolvedFormat == StreamFormat.DIRECT) {
                resolvedFormat = StreamFormat.DUAL_MP4
            }

            val mergedExtra = candidate.headers + (resolvedVariant?.headers.orEmpty())
            val extraHeaders = withContext(Dispatchers.IO) {
                CookieBridge.buildHeadersMap(
                    url = targetUrl,
                    referer = candidate.sourcePageUrl,
                    extraHeaders = mergedExtra
                ).toMutableMap()
            }

            if (resolvedVariant != null) {
                if (resolvedFormat == StreamFormat.DUAL_MP4 && !resolvedVariant.audioUrl.isNullOrBlank()) {
                    extraHeaders[HlsDashDownloader.HEADER_AUDIO_URL] = selectedAudioVariant?.url ?: resolvedVariant.audioUrl
                } else if (resolvedFormat == StreamFormat.HLS || resolvedFormat == StreamFormat.DASH) {
                    extraHeaders[HlsDashDownloader.HEADER_VARIANT_ID] = resolvedVariant.url
                    if (selectedAudioVariant != null) {
                        extraHeaders[HlsDashDownloader.HEADER_AUDIO_VARIANT_URL] = selectedAudioVariant.url
                    }
                }
            }
            if (wantAudioOnly && resolvedFormat != StreamFormat.DIRECT) {
                extraHeaders[HlsDashDownloader.HEADER_AUDIO_ONLY] = "true"
            }
            if (clipStartMs != null && clipStartMs >= 0L && hasTrim) {
                extraHeaders[HlsDashDownloader.HEADER_CLIP_START_MS] = clipStartMs.toString()
            }
            if (clipEndMs != null && clipEndMs > 0L && hasTrim) {
                extraHeaders[HlsDashDownloader.HEADER_CLIP_END_MS] = clipEndMs.toString()
            }

            val resolvedMime = when {
                wantAudioOnly -> "audio/mp4"
                else -> resolvedVariant?.mimeType ?: candidate.mimeType
            }
            val baseName = candidate.title.substringBeforeLast('.', candidate.title)
            val suggestedFileName = when {
                wantAudioOnly -> {
                    val audioExt = if (resolvedFormat == StreamFormat.DIRECT) {
                        FileTypeClassifier.extensionFromMime(selectedAudioVariant?.mimeType ?: resolvedMime) ?: "m4a"
                    } else "m4a"
                    "$baseName.$audioExt"
                }
                resolvedFormat != StreamFormat.DIRECT -> "$baseName.mp4"
                else -> candidate.title
            }

            downloadRepository.enqueueDownload(
                url = targetUrl,
                suggestedFileName = suggestedFileName,
                mimeType = resolvedMime,
                connectionsCount = settings.maxConnections,
                wifiOnly = settings.wifiOnlyDefault,
                speedLimitKBps = settings.speedLimitKBps,
                headers = extraHeaders,
                streamFormatOverride = resolvedFormat
            )
            _youtubeCandidatePrompt.value = null
        }
    }

    fun enqueueSubtitleDownload(candidate: MediaCandidate, subtitle: SubtitleTrack) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            val baseName = candidate.title.substringBeforeLast('.', candidate.title)
            val langTag = subtitle.languageCode.ifBlank { "sub" }
            val ext = if (subtitle.mimeType.contains("subrip", true)) "srt" else "vtt"
            val headers = withContext(Dispatchers.IO) {
                CookieBridge.buildHeadersMap(
                    url = subtitle.url,
                    referer = candidate.sourcePageUrl,
                    extraHeaders = candidate.headers
                )
            }
            downloadRepository.enqueueDownload(
                url = subtitle.url,
                suggestedFileName = "${baseName}_$langTag.$ext",
                mimeType = subtitle.mimeType,
                connectionsCount = 1,
                wifiOnly = settings.wifiOnlyDefault,
                speedLimitKBps = settings.speedLimitKBps,
                headers = headers,
                streamFormatOverride = StreamFormat.DIRECT
            )
            _youtubeCandidatePrompt.value = null
        }
    }

    fun pauseDownload(id: Long) {
        viewModelScope.launch { downloadRepository.pause(id) }
    }

    fun resumeDownload(id: Long) {
        viewModelScope.launch { downloadRepository.resume(id) }
    }

    fun deleteDownload(id: Long) {
        viewModelScope.launch { downloadRepository.delete(id) }
    }

    fun clearFinished() {
        viewModelScope.launch { downloadRepository.clearFinished() }
    }

    companion object {
        fun factory(
            downloadRepository: DownloadRepository,
            settingsRepository: SettingsRepository,
            storageManager: ScopedStorageManager,
            youTubeExtractor: YouTubeExtractor? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DownloadsViewModel(
                    downloadRepository = downloadRepository,
                    settingsRepository = settingsRepository,
                    storageManager = storageManager,
                    youTubeExtractor = youTubeExtractor
                ) as T
            }
        }
    }
}
