package com.example.ui.browser

import android.util.Patterns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.network.CookieBridge
import com.example.core.storage.FileTypeClassifier
import com.example.data.repository.BrowserRepository
import com.example.data.repository.DownloadRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.BookmarkItem
import com.example.domain.model.BrowserTab
import com.example.domain.model.HistoryItem
import com.example.domain.model.MediaCandidate
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.engine.browser.AdBlocker
import com.example.engine.browser.MediaSniffer
import com.example.engine.download.SegmentedDownloader
import com.example.engine.media.HlsDashDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.UUID

data class PendingDownloadPrompt(
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val headers: Map<String, String> = emptyMap(),
    val streamFormat: StreamFormat = StreamFormat.DIRECT
)

data class AdBlockStats(
    val blockedAds: Int = 0,
    val blockedPopups: Int = 0
)

data class BrowserUiState(
    val tabs: List<BrowserTab> = emptyList(),
    val activeTabId: String = "",
    val settings: AppSettings = AppSettings(),
    val isCurrentBookmarked: Boolean = false,
    val pendingDownloadPrompt: PendingDownloadPrompt? = null,
    val probingVariantsForUrl: String? = null
) {
    val activeTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
}

class BrowserViewModel(
    private val browserRepository: BrowserRepository,
    private val downloadRepository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    val adBlocker: AdBlocker,
    val mediaSniffer: MediaSniffer,
    private val hlsDashDownloader: HlsDashDownloader,
    private val segmentedDownloader: SegmentedDownloader
) : ViewModel() {

    private val _tabs = MutableStateFlow<List<BrowserTab>>(emptyList())
    private val _activeTabId = MutableStateFlow("")
    private val _addressInput = MutableStateFlow("")
    val addressInput: StateFlow<String> = _addressInput

    private val _adStats = MutableStateFlow(AdBlockStats())
    val adStats: StateFlow<AdBlockStats> = _adStats

    private val _pendingPrompt = MutableStateFlow<PendingDownloadPrompt?>(null)
    private val _probingUrl = MutableStateFlow<String?>(null)
    private val _navigationRequests = MutableStateFlow<Pair<String, String>?>(null)
    val navigationRequests: StateFlow<Pair<String, String>?> = _navigationRequests

    @Volatile
    var adBlockEnabledFlag: Boolean = true
        private set

    @Volatile
    var blockPopupsFlag: Boolean = true
        private set

    private var lastPersistedSignature: List<Triple<String, String, String>> = emptyList()

    val bookmarks: StateFlow<List<BookmarkItem>> = browserRepository.bookmarks
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val history: StateFlow<List<HistoryItem>> = browserRepository.history
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val detectedMedia: StateFlow<List<MediaCandidate>> = combine(
        _activeTabId,
        mediaSniffer.candidatesByTab
    ) { activeId, mediaMap ->
        mediaMap[activeId].orEmpty()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val isCurrentBookmarked = combine(_tabs, _activeTabId) { tabs, activeId ->
        tabs.firstOrNull { it.id == activeId }?.url.orEmpty()
    }.flatMapLatest { url ->
        if (url.isBlank() || url == HOME_URL) flowOf(false)
        else browserRepository.observeIsBookmarked(url)
    }

    val uiState: StateFlow<BrowserUiState> = combine(
        _tabs,
        _activeTabId,
        settingsRepository.settings,
        isCurrentBookmarked,
        _pendingPrompt,
        _probingUrl
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val tabs = values[0] as List<BrowserTab>
        val activeId = values[1] as String
        val settings = values[2] as AppSettings
        val bookmarked = values[3] as Boolean
        val prompt = values[4] as PendingDownloadPrompt?
        val probing = values[5] as String?

        adBlockEnabledFlag = settings.adBlockEnabled
        blockPopupsFlag = settings.blockPopups

        BrowserUiState(
            tabs = tabs,
            activeTabId = activeId,
            settings = settings,
            isCurrentBookmarked = bookmarked,
            pendingDownloadPrompt = prompt,
            probingVariantsForUrl = probing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = BrowserUiState()
    )

    init {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            adBlockEnabledFlag = settings.adBlockEnabled
            blockPopupsFlag = settings.blockPopups
        }
        viewModelScope.launch {
            val saved = browserRepository.loadSavedTabs()
            if (saved.isNotEmpty()) {
                _tabs.value = saved
                _activeTabId.value = saved.first().id
                _addressInput.value = if (saved.first().url == HOME_URL) "" else saved.first().url
                lastPersistedSignature = saved.filter { !it.isIncognito }.map { Triple(it.id, it.url, it.title) }
            } else {
                createTab(isIncognito = false)
            }
        }
    }

    fun createTab(isIncognito: Boolean, initialUrl: String = HOME_URL) {
        val newTab = BrowserTab(
            id = UUID.randomUUID().toString(),
            title = if (isIncognito) "Incógnito" else "Inicio",
            url = initialUrl,
            isIncognito = isIncognito
        )
        _tabs.update { it + newTab }
        _activeTabId.value = newTab.id
        _addressInput.value = if (initialUrl == HOME_URL) "" else initialUrl
        persistNormalTabs()
        if (initialUrl != HOME_URL) {
            _navigationRequests.value = newTab.id to initialUrl
        }
    }

    fun selectTab(tabId: String) {
        val target = _tabs.value.firstOrNull { it.id == tabId } ?: return
        _activeTabId.value = tabId
        _addressInput.value = if (target.url == HOME_URL) "" else target.url
    }

    fun closeTab(tabId: String, onWebViewCleanup: (String, Boolean) -> Unit = { _, _ -> }) {
        val currentList = _tabs.value
        val closing = currentList.firstOrNull { it.id == tabId } ?: return
        mediaSniffer.clearTab(tabId)
        onWebViewCleanup(tabId, closing.isIncognito)

        val remaining = currentList.filterNot { it.id == tabId }
        if (remaining.isEmpty()) {
            val fresh = BrowserTab(
                id = UUID.randomUUID().toString(),
                title = "Inicio",
                url = HOME_URL,
                isIncognito = false
            )
            _tabs.value = listOf(fresh)
            _activeTabId.value = fresh.id
            _addressInput.value = ""
        } else {
            _tabs.value = remaining
            if (_activeTabId.value == tabId) {
                val next = remaining.last()
                _activeTabId.value = next.id
                _addressInput.value = if (next.url == HOME_URL) "" else next.url
            }
        }
        persistNormalTabs()
    }

    fun updateAddressInput(value: String) {
        _addressInput.value = value
    }

    fun submitAddressOrSearch(rawInput: String = _addressInput.value) {
        val active = uiState.value.activeTab ?: return
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        val resolvedUrl = resolveUserInputToUrl(trimmed, uiState.value.settings.searchEngine.searchTemplate)
        navigateTabTo(active.id, resolvedUrl)
    }

    fun navigateTabTo(tabId: String, url: String) {
        mediaSniffer.clearTab(tabId)
        _tabs.update { list ->
            list.map {
                if (it.id == tabId) it.copy(url = url, isLoading = url != HOME_URL) else it
            }
        }
        if (_activeTabId.value == tabId) {
            _addressInput.value = if (url == HOME_URL) "" else url
        }
        persistNormalTabs()
        if (url != HOME_URL) {
            _navigationRequests.value = tabId to url
        }
    }

    fun toggleDesktopModeForActiveTab() {
        val active = uiState.value.activeTab ?: return
        val newMode = !active.isDesktopMode
        _tabs.update { list ->
            list.map {
                if (it.id == active.id) it.copy(isDesktopMode = newMode) else it
            }
        }
        persistNormalTabs()
        if (active.url != HOME_URL) {
            _navigationRequests.value = active.id to active.url
        }
    }

    fun consumeNavigationRequest() {
        _navigationRequests.value = null
    }

    fun onPageUpdated(
        tabId: String,
        url: String,
        title: String?,
        isLoading: Boolean,
        progress: Int,
        canGoBack: Boolean,
        canGoForward: Boolean,
        recordHistoryOnFinish: Boolean = false
    ) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        val cleanTitle = title?.takeIf { it.isNotBlank() } ?: tab.title
        val changed = tab.url != url ||
            tab.title != cleanTitle ||
            tab.isLoading != isLoading ||
            tab.canGoBack != canGoBack ||
            tab.canGoForward != canGoForward ||
            (progress == 100 && tab.progress != 100) ||
            kotlin.math.abs(tab.progress - progress) >= 10

        if (changed) {
            _tabs.update { list ->
                list.map {
                    if (it.id == tabId) {
                        it.copy(
                            url = url,
                            title = cleanTitle,
                            isLoading = isLoading,
                            progress = progress,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward
                        )
                    } else it
                }
            }
        }
        if (_activeTabId.value == tabId && url != HOME_URL && tab.url != url && _addressInput.value != url) {
            _addressInput.value = url
        }
        if (recordHistoryOnFinish && !tab.isIncognito && url != HOME_URL) {
            viewModelScope.launch {
                browserRepository.recordHistory(cleanTitle, url)
            }
            persistNormalTabs()
        }
    }

    fun toggleBookmarkForCurrent() {
        val tab = uiState.value.activeTab ?: return
        if (tab.url.isBlank() || tab.url == HOME_URL) return
        viewModelScope.launch {
            if (uiState.value.isCurrentBookmarked) {
                browserRepository.removeBookmarkByUrl(tab.url)
            } else {
                browserRepository.addBookmark(tab.title, tab.url)
            }
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch { browserRepository.removeBookmarkById(id) }
    }

    fun deleteHistoryItem(id: Long) {
        viewModelScope.launch { browserRepository.deleteHistoryItem(id) }
    }

    fun clearHistory() {
        viewModelScope.launch { browserRepository.clearHistory() }
    }

    fun incrementBlockedAd() {
        _adStats.update { it.copy(blockedAds = it.blockedAds + 1) }
    }

    fun incrementBlockedPopup() {
        _adStats.update { it.copy(blockedPopups = it.blockedPopups + 1) }
    }

    fun promptDownload(
        url: String,
        contentDisposition: String? = null,
        mimeType: String? = null
    ) {
        val pageUrl = uiState.value.activeTab?.url.orEmpty()
        val format = FileTypeClassifier.detectStreamFormat(url, mimeType)
        val fileName = FileTypeClassifier.resolveFileName(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            streamFormat = format
        )
        _pendingPrompt.value = PendingDownloadPrompt(
            url = url,
            fileName = fileName,
            mimeType = mimeType,
            headers = CookieBridge.buildHeadersMap(url, referer = pageUrl),
            streamFormat = format
        )
    }

    fun dismissDownloadPrompt() {
        _pendingPrompt.value = null
    }

    fun startDownloadFromPrompt(
        url: String,
        fileName: String,
        mimeType: String?,
        connections: Int,
        wifiOnly: Boolean,
        scheduledAtMillis: Long?,
        speedLimitKBps: Int,
        headers: Map<String, String>,
        streamFormat: StreamFormat
    ) {
        viewModelScope.launch {
            downloadRepository.enqueueDownload(
                url = url,
                suggestedFileName = fileName,
                mimeType = mimeType,
                connectionsCount = connections,
                wifiOnly = wifiOnly,
                scheduledAtMillis = scheduledAtMillis,
                speedLimitKBps = speedLimitKBps,
                headers = headers,
                streamFormatOverride = streamFormat
            )
            _pendingPrompt.value = null
        }
    }

    fun clearDetectedMedia() {
        val tabId = _activeTabId.value
        if (tabId.isNotBlank()) {
            mediaSniffer.clearTab(tabId)
        }
    }

    fun clearShortOrGifMedia() {
        val tabId = _activeTabId.value
        if (tabId.isNotBlank()) {
            mediaSniffer.clearShortOrGif(tabId)
        }
    }

    fun probeCandidateMetadata(candidate: MediaCandidate) {
        val tabId = _activeTabId.value
        if (candidate.format != StreamFormat.DIRECT) {
            if (candidate.variants.isNotEmpty()) return
            viewModelScope.launch {
                _probingUrl.value = candidate.url
                val headers = withContext(Dispatchers.IO) {
                    CookieBridge.buildHeadersMap(
                        url = candidate.url,
                        referer = candidate.sourcePageUrl,
                        extraHeaders = candidate.headers
                    )
                }
                val variants = hlsDashDownloader.probeVariants(
                    url = candidate.url,
                    format = candidate.format,
                    headers = headers
                )
                mediaSniffer.updateCandidateMetadata(
                    tabId,
                    candidate.copy(headers = headers, variants = variants)
                )
                _probingUrl.value = null
            }
        } else if (candidate.sizeBytes < 0L) {
            viewModelScope.launch {
                val headers = withContext(Dispatchers.IO) {
                    CookieBridge.buildHeadersMap(
                        url = candidate.url,
                        referer = candidate.sourcePageUrl,
                        extraHeaders = candidate.headers
                    )
                }
                val probe = withContext(Dispatchers.IO) {
                    runCatching { segmentedDownloader.probe(candidate.url, headers) }.getOrNull()
                } ?: return@launch
                val mime = probe.mimeType ?: candidate.mimeType
                val isAudio = mime.startsWith("audio/", ignoreCase = true)
                val isGifOrTiny = mime.equals("image/gif", true) ||
                    mime.equals("image/webp", true) ||
                    (!isAudio && probe.contentLength in 1L..500_000L && !candidate.isPlaying && candidate.durationSec < 12.0)
                mediaSniffer.updateCandidateMetadata(
                    tabId,
                    candidate.copy(
                        headers = headers,
                        sizeBytes = probe.contentLength,
                        mimeType = mime,
                        title = fileNameHintIfNeeded(candidate.title, probe.fileName),
                        isShortOrGif = candidate.isShortOrGif || isGifOrTiny,
                        isPlaying = if (candidate.isShortOrGif || isGifOrTiny) false else candidate.isPlaying
                    )
                )
            }
        }
    }

    private fun fileNameHintIfNeeded(currentTitle: String, probedName: String?): String {
        if (!probedName.isNullOrBlank() && currentTitle.startsWith("media_d1dm")) {
            return probedName
        }
        return currentTitle
    }

    fun enqueueDetectedMedia(candidate: MediaCandidate, chosenVariant: StreamVariant? = null) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            val targetUrl = candidate.url
            val extraHeaders = withContext(Dispatchers.IO) {
                CookieBridge.buildHeadersMap(
                    url = targetUrl,
                    referer = candidate.sourcePageUrl,
                    extraHeaders = candidate.headers
                ).toMutableMap()
            }

            if (chosenVariant != null && candidate.format != StreamFormat.DIRECT) {
                // Keep master manifest URL so separate audio tracks remain accessible alongside selected variant
                extraHeaders[HlsDashDownloader.HEADER_VARIANT_ID] = chosenVariant.url
            }

            downloadRepository.enqueueDownload(
                url = targetUrl,
                suggestedFileName = candidate.title,
                mimeType = candidate.mimeType,
                connectionsCount = settings.maxConnections,
                wifiOnly = settings.wifiOnlyDefault,
                speedLimitKBps = settings.speedLimitKBps,
                headers = extraHeaders,
                streamFormatOverride = candidate.format
            )
        }
    }

    private fun persistNormalTabs() {
        val snapshot = _tabs.value
        val signature = snapshot.filter { !it.isIncognito }.map { Triple(it.id, it.url, it.title) }
        if (signature == lastPersistedSignature) return
        lastPersistedSignature = signature
        viewModelScope.launch {
            browserRepository.saveNormalTabs(snapshot)
        }
    }

    companion object {
        const val HOME_URL = "about:d1dm"

        fun resolveUserInputToUrl(input: String, searchTemplate: String): String {
            var trimmed = input.trim()
            if (trimmed.equals("youtube.com", true) || trimmed.equals("www.youtube.com", true) || trimmed.equals("youtu.be", true)) {
                trimmed = "https://m.youtube.com"
            } else if (trimmed.startsWith("http://youtube.com", true) || trimmed.startsWith("https://youtube.com", true) ||
                trimmed.startsWith("http://www.youtube.com", true) || trimmed.startsWith("https://www.youtube.com", true)) {
                trimmed = trimmed.replace("youtube.com", "m.youtube.com", true)
            }
            if (trimmed.startsWith("http://", true) ||
                trimmed.startsWith("https://", true) ||
                trimmed.startsWith("about:", true)
            ) {
                return trimmed
            }
            if (!trimmed.contains(' ') && Patterns.WEB_URL.matcher(trimmed).matches()) {
                if (trimmed.equals("youtube.com", true) || trimmed.equals("www.youtube.com", true)) {
                    return "https://m.youtube.com"
                }
                return "https://$trimmed"
            }
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            return searchTemplate.replace("%s", encoded)
        }

        fun factory(
            browserRepository: BrowserRepository,
            downloadRepository: DownloadRepository,
            settingsRepository: SettingsRepository,
            adBlocker: AdBlocker,
            mediaSniffer: MediaSniffer,
            hlsDashDownloader: HlsDashDownloader,
            segmentedDownloader: SegmentedDownloader
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BrowserViewModel(
                    browserRepository = browserRepository,
                    downloadRepository = downloadRepository,
                    settingsRepository = settingsRepository,
                    adBlocker = adBlocker,
                    mediaSniffer = mediaSniffer,
                    hlsDashDownloader = hlsDashDownloader,
                    segmentedDownloader = segmentedDownloader
                ) as T
            }
        }
    }
}
