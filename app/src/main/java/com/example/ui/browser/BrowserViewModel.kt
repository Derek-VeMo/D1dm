package com.example.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.network.CookieBridge
import com.example.core.storage.FileTypeClassifier
import com.example.data.repository.BrowserRepository
import com.example.data.repository.DownloadRepository
import com.example.data.repository.PasswordRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AdBlockBackendKind
import com.example.domain.model.AppSettings
import com.example.domain.model.BlockingStrengthMode
import com.example.domain.model.BookmarkItem
import com.example.domain.model.BrowserTab
import com.example.domain.model.DownloadContainer
import com.example.domain.model.HistoryItem
import com.example.domain.model.MediaCandidate
import com.example.domain.model.OmnibarPosition
import com.example.domain.model.PasswordItem
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import com.example.engine.browser.AdBlocker
import com.example.engine.browser.BlockedRequestLogEntry
import com.example.engine.browser.MediaSniffer
import com.example.engine.browser.PageMediaExtractor
import com.example.engine.browser.TabShieldStats
import com.example.engine.download.SegmentedDownloader
import com.example.engine.media.HlsDashDownloader
import com.example.engine.media.YouTubeExtractResult
import com.example.engine.media.YouTubeExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.UUID

data class PendingDownloadPrompt(
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val headers: Map<String, String> = emptyMap(),
    val streamFormat: StreamFormat = StreamFormat.DIRECT
)

data class PendingSaveCredential(
    val pageUrl: String,
    val siteTitle: String,
    val username: String,
    val password: String,
    val isUpdate: Boolean
)

sealed interface YouTubeUiState {
    data object Idle : YouTubeUiState
    data class Extracting(val videoId: String) : YouTubeUiState
    data class Ready(val videoId: String) : YouTubeUiState
    data class Failed(val videoId: String, val reason: String) : YouTubeUiState
}

data class AdBlockStats(
    val blockedAds: Int = 0,
    val blockedPopups: Int = 0
)

data class WebPageError(
    val url: String,
    val errorCode: Int,
    val description: String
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
    private val segmentedDownloader: SegmentedDownloader,
    private val youTubeExtractor: YouTubeExtractor? = null,
    private val passwordRepository: PasswordRepository? = null
) : ViewModel() {

    private data class YouTubeBridgeSnapshot(
        val videoId: String,
        val visitorData: String? = null,
        val playerJson: String? = null,
        val playerJsUrl: String? = null
    )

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

    private val _backgroundLoadRequests = MutableStateFlow<BrowserTab?>(null)
    val backgroundLoadRequests: StateFlow<BrowserTab?> = _backgroundLoadRequests

    private val _linkContext = MutableStateFlow<LinkContextTarget?>(null)
    val linkContext: StateFlow<LinkContextTarget?> = _linkContext

    private val _previewUrl = MutableStateFlow<String?>(null)
    val previewUrl: StateFlow<String?> = _previewUrl

    private val _youTubeStateByTab = MutableStateFlow<Map<String, YouTubeUiState>>(emptyMap())
    val activeYouTubeState: StateFlow<YouTubeUiState> = combine(
        _activeTabId,
        _youTubeStateByTab
    ) { activeId, map ->
        map[activeId] ?: YouTubeUiState.Idle
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = YouTubeUiState.Idle
    )

    private val _autofillByTab = MutableStateFlow<Map<String, List<PasswordItem>>>(emptyMap())
    val autofillSuggestions: StateFlow<List<PasswordItem>> = combine(
        _activeTabId,
        _autofillByTab
    ) { activeId, map ->
        map[activeId].orEmpty()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _pendingSaveCredential = MutableStateFlow<PendingSaveCredential?>(null)
    val pendingSaveCredential: StateFlow<PendingSaveCredential?> = _pendingSaveCredential

    private val _pageErrorsByTab = MutableStateFlow<Map<String, WebPageError>>(emptyMap())
    val activePageError: StateFlow<WebPageError?> = combine(
        _activeTabId,
        _pageErrorsByTab
    ) { activeId, map ->
        map[activeId]
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = null
    )

    val activeAdBlockBackend: StateFlow<AdBlockBackendKind> = adBlocker.activeBackend

    private val lastExtractedYouTubeByTab = mutableMapOf<String, String>()
    private val activeExtractVideoIdByTab = mutableMapOf<String, String>()
    private val ytExtractJobsByTab = mutableMapOf<String, Job>()
    private val ytSnapshotsByTab = mutableMapOf<String, YouTubeBridgeSnapshot>()

    @Volatile
    var adBlockEnabledFlag: Boolean = true
        private set

    @Volatile
    var blockPopupsFlag: Boolean = true
        private set

    @Volatile
    var incognitoMedia3pCookiesFlag: Boolean = true
        private set

    @Volatile
    var autoDetectJsonMediaFlag: Boolean = true
        private set

    @Volatile
    private var searchTemplate: String = AppSettings().searchEngine.searchTemplate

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

    val pausedDomains: StateFlow<Set<String>> = adBlocker.pausedDomains
    val incognitoPausedByTab: StateFlow<Map<String, Set<String>>> = adBlocker.incognitoPausedByTab

    val activeTabShieldLogs: StateFlow<List<BlockedRequestLogEntry>> = combine(
        _activeTabId,
        adBlocker.logsByTab
    ) { activeId, logsMap ->
        logsMap[activeId].orEmpty()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val activeTabShieldStats: StateFlow<TabShieldStats> = combine(
        _activeTabId,
        adBlocker.statsByTab
    ) { activeId, statsMap ->
        statsMap[activeId] ?: TabShieldStats()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TabShieldStats()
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
        incognitoMedia3pCookiesFlag = settings.incognitoAllowMediaThirdPartyCookies
        autoDetectJsonMediaFlag = settings.autoDetectJsonMedia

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
            settingsRepository.settings.collect { settings ->
                adBlockEnabledFlag = settings.adBlockEnabled
                blockPopupsFlag = settings.blockPopups
                incognitoMedia3pCookiesFlag = settings.incognitoAllowMediaThirdPartyCookies
                autoDetectJsonMediaFlag = settings.autoDetectJsonMedia
                searchTemplate = settings.searchEngine.searchTemplate
                adBlocker.abpEngine.blockingStrength = settings.blockingStrength
            }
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

    fun createTab(
        isIncognito: Boolean,
        initialUrl: String = HOME_URL,
        openBelowActive: Boolean = initialUrl != HOME_URL,
        onWebViewCleanup: (String, Boolean) -> Unit = { _, _ -> }
    ) {
        val currentTabs = _tabs.value
        val MAX_TABS = 25
        if (currentTabs.size >= MAX_TABS) {
            val oldest = currentTabs.firstOrNull()
            if (oldest != null) {
                closeTab(oldest.id, onWebViewCleanup)
            }
        }
        val anchorId = if (openBelowActive) _activeTabId.value.takeIf { it.isNotBlank() } else null
        val newTab = BrowserTab(
            id = UUID.randomUUID().toString(),
            title = if (isIncognito) "Incógnito" else "Inicio",
            url = initialUrl,
            isIncognito = isIncognito,
            parentTabId = anchorId
        )
        _tabs.update { list ->
            if (anchorId != null) {
                insertTabDownward(list, newTab, anchorId)
            } else {
                list + newTab
            }
        }
        _activeTabId.value = newTab.id
        _addressInput.value = if (initialUrl == HOME_URL) "" else initialUrl
        persistNormalTabs()
        if (initialUrl != HOME_URL) {
            _navigationRequests.value = newTab.id to initialUrl
            maybeExtractYouTube(newTab.id, initialUrl)
        }
    }

    fun createBackgroundTab(url: String, isIncognito: Boolean = false, onWebViewCleanup: (String, Boolean) -> Unit = { _, _ -> }) {
        if (url.isBlank() || url == HOME_URL) return
        val currentTabs = _tabs.value
        val MAX_TABS = 25
        if (currentTabs.size >= MAX_TABS) {
            val oldest = currentTabs.firstOrNull()
            if (oldest != null) {
                closeTab(oldest.id, onWebViewCleanup)
            }
        }
        val anchorId = _activeTabId.value.takeIf { it.isNotBlank() }
        val newTab = BrowserTab(
            id = UUID.randomUUID().toString(),
            title = url.substringAfter("://").substringBefore('/').ifBlank { "Pestaña" },
            url = url,
            isIncognito = isIncognito,
            isLoading = true,
            parentTabId = anchorId
        )
        _tabs.update { list ->
            if (anchorId != null) {
                insertTabDownward(list, newTab, anchorId)
            } else {
                list + newTab
            }
        }
        persistNormalTabs()
        _backgroundLoadRequests.value = newTab
    }

    fun consumeBackgroundLoadRequest() {
        _backgroundLoadRequests.value = null
    }

    fun onLinkLongPressed(linkUrl: String, linkText: String, imageUrl: String?) {
        _linkContext.value = LinkContextTarget(
            linkUrl = linkUrl,
            linkText = linkText,
            imageUrl = imageUrl
        )
    }

    fun dismissLinkContext() {
        _linkContext.value = null
    }

    fun openPagePreview(url: String) {
        if (url.isNotBlank()) {
            _previewUrl.value = url
        }
    }

    fun dismissPagePreview() {
        _previewUrl.value = null
    }

    fun selectTab(tabId: String) {
        val target = _tabs.value.firstOrNull { it.id == tabId } ?: return
        _activeTabId.value = tabId
        _addressInput.value = if (target.url == HOME_URL) "" else target.url
        maybeExtractYouTube(tabId, target.url)
    }

    fun closeTab(tabId: String, onWebViewCleanup: (String, Boolean) -> Unit = { _, _ -> }) {
        val currentList = _tabs.value
        val closing = currentList.firstOrNull { it.id == tabId } ?: return
        mediaSniffer.clearTab(tabId)
        adBlocker.clearTab(tabId)
        ytExtractJobsByTab.remove(tabId)?.cancel()
        lastExtractedYouTubeByTab.remove(tabId)
        activeExtractVideoIdByTab.remove(tabId)
        ytSnapshotsByTab.remove(tabId)
        _youTubeStateByTab.update { it - tabId }
        _autofillByTab.update { it - tabId }
        _pageErrorsByTab.update { it - tabId }
        onWebViewCleanup(tabId, closing.isIncognito)

        val closedIndex = currentList.indexOfFirst { it.id == tabId }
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
                // FIFO / downward progression: move to the next tab below the closed one, wrapping to oldest tab
                val next = selectNextTabAfterClose(remaining, closedIndex)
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
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        val active = _tabs.value.firstOrNull { it.id == _activeTabId.value }
            ?: _tabs.value.firstOrNull()
            ?: return

        val resolvedUrl = resolveUserInputToUrl(trimmed, searchTemplate)
        navigateTabTo(active.id, resolvedUrl)
    }

    fun navigateTabTo(tabId: String, url: String) {
        mediaSniffer.clearTabForNavigation(tabId, url)
        lastExtractedYouTubeByTab.remove(tabId)
        ytSnapshotsByTab.remove(tabId)
        _autofillByTab.update { it - tabId }
        _pageErrorsByTab.update { it - tabId }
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
            maybeExtractYouTube(tabId, url)
        } else {
            _youTubeStateByTab.update { it - tabId }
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
        if (url != HOME_URL) {
            maybeExtractYouTube(tabId, url)
        } else {
            _youTubeStateByTab.update { it - tabId }
            _autofillByTab.update { it - tabId }
        }
        if (recordHistoryOnFinish && !tab.isIncognito && url != HOME_URL) {
            viewModelScope.launch {
                browserRepository.recordHistory(cleanTitle, url)
            }
            persistNormalTabs()
        }
    }

    fun onYouTubeBridgeState(
        tabId: String,
        pageUrl: String,
        visitorData: String?,
        playerJson: String?,
        playerJsUrl: String?
    ) {
        val videoId = YouTubeExtractor.extractVideoId(pageUrl) ?: return
        val existingSnap = ytSnapshotsByTab[tabId]
        val mergedSnap = YouTubeBridgeSnapshot(
            videoId = videoId,
            visitorData = visitorData ?: existingSnap?.takeIf { it.videoId == videoId }?.visitorData,
            playerJson = playerJson ?: existingSnap?.takeIf { it.videoId == videoId }?.playerJson,
            playerJsUrl = playerJsUrl ?: existingSnap?.takeIf { it.videoId == videoId }?.playerJsUrl
        )
        ytSnapshotsByTab[tabId] = mergedSnap

        // Sync tab URL on YouTube SPA transitions (e.g. clicking a video from home feed or swiping Shorts)
        val tab = _tabs.value.firstOrNull { it.id == tabId }
        if (tab != null && tab.url != pageUrl && pageUrl.isNotBlank()) {
            _tabs.update { list ->
                list.map { if (it.id == tabId) it.copy(url = pageUrl) else it }
            }
            if (_activeTabId.value == tabId) {
                _addressInput.value = pageUrl
            }
        }

        val currentState = _youTubeStateByTab.value[tabId]
        val hasCandidate = mediaSniffer.hasYouTubeCandidate(tabId, videoId)
        if (!hasCandidate && currentState !is YouTubeUiState.Extracting) {
            maybeExtractYouTube(tabId, pageUrl, forceRefresh = currentState is YouTubeUiState.Failed)
        }
    }

    fun retryYouTubeExtraction() {
        val active = uiState.value.activeTab ?: return
        if (!YouTubeExtractor.isYouTubeUrl(active.url)) return
        maybeExtractYouTube(active.id, active.url, forceRefresh = true)
    }

    private fun maybeExtractYouTube(
        tabId: String,
        url: String,
        forceRefresh: Boolean = false
    ) {
        val extractor = youTubeExtractor ?: return
        val videoId = YouTubeExtractor.extractVideoId(url)
        if (videoId == null) {
            if (lastExtractedYouTubeByTab.remove(tabId) != null) {
                mediaSniffer.clearTab(tabId)
            }
            activeExtractVideoIdByTab.remove(tabId)
            ytExtractJobsByTab.remove(tabId)?.cancel()
            _youTubeStateByTab.update { it - tabId }
            return
        }

        val hasCandidate = mediaSniffer.hasYouTubeCandidate(tabId, videoId)
        if (!forceRefresh && lastExtractedYouTubeByTab[tabId] == videoId && hasCandidate) {
            _youTubeStateByTab.update { it + (tabId to YouTubeUiState.Ready(videoId)) }
            return
        }

        val runningJob = ytExtractJobsByTab[tabId]
        if (!forceRefresh && runningJob?.isActive == true && activeExtractVideoIdByTab[tabId] == videoId) {
            return
        }

        activeExtractVideoIdByTab[tabId] = videoId
        ytExtractJobsByTab[tabId]?.cancel()
        ytExtractJobsByTab[tabId] = viewModelScope.launch {
            mediaSniffer.clearTabForNavigation(tabId, url)
            _youTubeStateByTab.update { it + (tabId to YouTubeUiState.Extracting(videoId)) }

            val snap = ytSnapshotsByTab[tabId]?.takeIf { it.videoId == videoId }
            val result = extractor.extractCandidateResult(
                pageUrl = url,
                tabId = tabId,
                forceRefresh = forceRefresh,
                webViewVisitorData = snap?.visitorData,
                webViewPlayerJson = snap?.playerJson,
                webViewPlayerJsUrl = snap?.playerJsUrl
            )

            // Confirm tab is still pointing at the same videoId
            val currentTabUrl = _tabs.value.firstOrNull { it.id == tabId }?.url.orEmpty()
            val currentVideoId = YouTubeExtractor.extractVideoId(currentTabUrl) ?: videoId
            if (currentVideoId != videoId) return@launch

            when (result) {
                is YouTubeExtractResult.Success -> {
                    lastExtractedYouTubeByTab[tabId] = videoId
                    mediaSniffer.registerExtractedCandidate(tabId, result.candidate)
                    _youTubeStateByTab.update { it + (tabId to YouTubeUiState.Ready(videoId)) }
                }
                is YouTubeExtractResult.Failure -> {
                    lastExtractedYouTubeByTab.remove(tabId)
                    _youTubeStateByTab.update {
                        it + (tabId to YouTubeUiState.Failed(videoId, result.reason))
                    }
                }
            }
        }
    }

    // --- Password Manager Autofill & Save Prompt ---

    fun onLoginFormState(tabId: String, pageUrl: String, hasLoginForm: Boolean) {
        val repo = passwordRepository ?: return
        if (!hasLoginForm || pageUrl.isBlank() || pageUrl == HOME_URL) {
            _autofillByTab.update { it - tabId }
            return
        }
        viewModelScope.launch {
            val matches = repo.findMatchingCredentials(pageUrl)
            _autofillByTab.update { current ->
                if (matches.isEmpty()) current - tabId else current + (tabId to matches)
            }
        }
    }

    fun dismissAutofillSuggestions() {
        val activeId = _activeTabId.value
        if (activeId.isNotBlank()) {
            _autofillByTab.update { it - activeId }
        }
    }

    fun onCredentialsSubmitted(
        tabId: String,
        pageUrl: String,
        siteTitle: String,
        username: String,
        password: String
    ) {
        val repo = passwordRepository ?: return
        val tab = _tabs.value.firstOrNull { it.id == tabId }
        if (tab?.isIncognito == true || password.isBlank() || pageUrl.isBlank()) return

        viewModelScope.launch {
            val existing = repo.findMatchingCredentials(pageUrl)
            val cleanUser = username.trim()
            val matchedByUser = existing.firstOrNull {
                it.username.equals(cleanUser, ignoreCase = true)
            }
            if (matchedByUser != null && matchedByUser.password == password) {
                return@launch
            }
            // Also avoid prompting if username was empty and a saved entry already has this exact password
            if (cleanUser.isEmpty() && existing.any { it.password == password }) {
                return@launch
            }
            val isUpdate = matchedByUser != null
            _pendingSaveCredential.value = PendingSaveCredential(
                pageUrl = pageUrl,
                siteTitle = siteTitle,
                username = cleanUser,
                password = password,
                isUpdate = isUpdate
            )
        }
    }

    fun acceptSaveCredential() {
        val pending = _pendingSaveCredential.value ?: return
        val repo = passwordRepository ?: return
        _pendingSaveCredential.value = null
        viewModelScope.launch {
            repo.saveOrUpdateCredential(
                pageUrl = pending.pageUrl,
                siteTitle = pending.siteTitle,
                username = pending.username,
                password = pending.password
            )
            val activeTab = uiState.value.activeTab
            if (activeTab != null) {
                val refreshed = repo.findMatchingCredentials(activeTab.url)
                _autofillByTab.update { current ->
                    if (refreshed.isEmpty()) current - activeTab.id else current + (activeTab.id to refreshed)
                }
            }
        }
    }

    fun dismissSaveCredential() {
        _pendingSaveCredential.value = null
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

    fun addReadingListBookmark(title: String, url: String) {
        if (url.isBlank() || url == HOME_URL) return
        val cleanTitle = title.trim().ifBlank {
            url.substringAfter("://").substringBefore('/').ifBlank { url }
        }
        viewModelScope.launch {
            browserRepository.addBookmark(cleanTitle, url)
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

    fun toggleDomainPauseForActiveTab(): Boolean {
        val active = uiState.value.activeTab ?: return false
        val host = AdBlocker.extractHostLower(active.url) ?: return false
        return adBlocker.toggleDomainPause(host, tabId = active.id, isIncognito = active.isIncognito)
    }

    fun onPageError(tabId: String, url: String, errorCode: Int, description: String) {
        _pageErrorsByTab.update { it + (tabId to WebPageError(url, errorCode, description)) }
    }

    fun clearPageError(tabId: String = _activeTabId.value) {
        if (tabId.isNotBlank()) {
            _pageErrorsByTab.update { it - tabId }
        }
    }

    fun onJsonMediaPayload(tabId: String, pageUrl: String, pageTitle: String, payload: String) {
        if (!autoDetectJsonMediaFlag || payload.isBlank()) return
        viewModelScope.launch(Dispatchers.Default) {
            val extracted = PageMediaExtractor.extractFromPayload(
                tabId = tabId,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                rawPayload = payload
            )
            if (extracted.isNotEmpty()) {
                mediaSniffer.registerExtractedCandidates(tabId, extracted)
            }
        }
    }

    fun flushShieldTelemetry() {
        val tabId = _activeTabId.value
        if (tabId.isNotBlank()) {
            adBlocker.flushTabTelemetry(tabId)
        }
    }

    fun setBlockingStrength(mode: BlockingStrengthMode) {
        adBlocker.abpEngine.blockingStrength = mode
        viewModelScope.launch { settingsRepository.setBlockingStrength(mode) }
    }

    fun setOmnibarPosition(position: OmnibarPosition) {
        viewModelScope.launch { settingsRepository.setOmnibarPosition(position) }
    }

    fun clearActiveTabShieldLogs() {
        val tabId = _activeTabId.value
        if (tabId.isNotBlank()) {
            adBlocker.clearTabLogs(tabId)
        }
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
                val probed = hlsDashDownloader.probeDetails(
                    url = candidate.url,
                    format = candidate.format,
                    headers = headers
                )
                mediaSniffer.updateCandidateMetadata(
                    tabId,
                    candidate.copy(
                        headers = headers,
                        variants = probed.variants,
                        subtitles = (candidate.subtitles + probed.subtitles).distinctBy { it.url }
                    )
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
                    (!isAudio && probe.contentLength in 1L..1_800_000L && !candidate.isPlaying && candidate.durationSec < 25.0)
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

    fun enqueueDetectedMedia(
        candidate: MediaCandidate,
        chosenVariant: StreamVariant? = null,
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
            var targetUrl = when {
                resolvedVariant != null && (
                    resolvedFormat == StreamFormat.DIRECT ||
                        resolvedFormat == StreamFormat.DUAL_MP4 ||
                        (resolvedFormat == StreamFormat.HLS && resolvedVariant.url.contains(".m3u8", true))
                    ) -> resolvedVariant.url
                else -> candidate.url
            }

            // If user picked M4A audio-only with an explicit direct audio variant on DUAL_MP4, download that direct audio URL or remux
            if (wantAudioOnly && selectedAudioVariant != null &&
                selectedAudioVariant.formatOverride == StreamFormat.DIRECT &&
                !hasTrim
            ) {
                targetUrl = selectedAudioVariant.url
                resolvedFormat = StreamFormat.DIRECT
            } else if ((hasTrim || wantAudioOnly) && resolvedFormat == StreamFormat.DIRECT) {
                // Route progressive MP4 through Media3 pipeline when trimming or extracting M4A audio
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

        /**
         * Inserts [newTab] downward below [anchorTabId] in FIFO order:
         * after [anchorTabId] and after all consecutive descendant tabs already opened from it,
         * never above [anchorTabId] and never before earlier child tabs.
         */
        fun insertTabDownward(
            tabs: List<BrowserTab>,
            newTab: BrowserTab,
            anchorTabId: String
        ): List<BrowserTab> {
            val anchorIdx = tabs.indexOfFirst { it.id == anchorTabId }
            if (anchorIdx < 0) return tabs + newTab

            val descendantIds = hashSetOf(anchorTabId)
            var insertIdx = anchorIdx + 1
            while (insertIdx < tabs.size) {
                val candidate = tabs[insertIdx]
                if (candidate.parentTabId != null && candidate.parentTabId in descendantIds) {
                    descendantIds.add(candidate.id)
                    insertIdx++
                } else {
                    break
                }
            }
            return tabs.toMutableList().apply { add(insertIdx, newTab) }
        }

        fun selectNextTabAfterClose(
            remaining: List<BrowserTab>,
            closedIndex: Int
        ): BrowserTab {
            return if (closedIndex in remaining.indices) {
                remaining[closedIndex]
            } else {
                remaining.first()
            }
        }

        fun resolveUserInputToUrl(input: String, searchTemplate: String): String {
            val trimmed = input.trim()
            if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                return rewriteMobileYouTubeUrl(trimmed)
            }
            if (trimmed.startsWith("about:", true)) {
                return trimmed
            }
            if (trimmed.isNotEmpty() && trimmed.none { it.isWhitespace() }) {
                val authorityEnd = trimmed.indexOfFirst { it == '/' || it == '?' || it == '#' }
                    .let { if (it < 0) trimmed.length else it }
                if (authorityEnd > 0) {
                    val parsed = parseAuthority(trimmed.substring(0, authorityEnd))
                    if (parsed != null) {
                        val rest = trimmed.substring(authorityEnd)
                        if (parsed.kind == HostKind.LOCAL_OR_IP) {
                            return "http://$trimmed"
                        }
                        if (parsed.host.equals("youtube.com", true) ||
                            parsed.host.equals("www.youtube.com", true)
                        ) {
                            return "https://m.youtube.com${parsed.portSuffix}$rest"
                        }
                        if (parsed.host.equals("youtu.be", true) &&
                            rest.isEmpty() &&
                            parsed.portSuffix.isEmpty()
                        ) {
                            return "https://m.youtube.com"
                        }
                        return "https://$trimmed"
                    }
                }
            }
            val encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
            return searchTemplate.replace("%s", encoded)
        }

        private enum class HostKind { LOCAL_OR_IP, DOMAIN }

        private data class ParsedAuthority(
            val host: String,
            val kind: HostKind,
            val portSuffix: String = ""
        )

        private fun rewriteMobileYouTubeUrl(url: String): String {
            val schemeSep = url.indexOf("://")
            if (schemeSep <= 0) return url
            val scheme = url.substring(0, schemeSep)
            if (!scheme.equals("http", true) && !scheme.equals("https", true)) return url
            val authorityStart = schemeSep + 3
            var authorityEnd = url.length
            for (i in authorityStart until url.length) {
                val c = url[i]
                if (c == '/' || c == '?' || c == '#') {
                    authorityEnd = i
                    break
                }
            }
            if (authorityEnd <= authorityStart) return url
            val parsed = parseAuthority(url.substring(authorityStart, authorityEnd)) ?: return url
            if (parsed.kind != HostKind.DOMAIN) return url
            if (!parsed.host.equals("youtube.com", true) && !parsed.host.equals("www.youtube.com", true)) {
                return url
            }
            return buildString(url.length + 2) {
                append(url, 0, authorityStart)
                append("m.youtube.com")
                append(parsed.portSuffix)
                append(url, authorityEnd, url.length)
            }
        }

        private fun parseAuthority(authority: String): ParsedAuthority? {
            if (authority.isEmpty() || '@' in authority) return null
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close <= 1) return null
                val ipv6 = authority.substring(1, close)
                if (!isValidIpv6Literal(ipv6)) return null
                val tail = authority.substring(close + 1)
                val portSuffix = if (tail.isEmpty()) {
                    ""
                } else {
                    if (!tail.startsWith(":") || !isValidPort(tail.substring(1))) return null
                    tail
                }
                return ParsedAuthority(ipv6, HostKind.LOCAL_OR_IP, portSuffix)
            }
            if (authority.count { it == ':' } > 1) return null
            val colonIdx = authority.lastIndexOf(':')
            val host = if (colonIdx >= 0) authority.substring(0, colonIdx) else authority
            val portSuffix = if (colonIdx >= 0) {
                if (!isValidPort(authority.substring(colonIdx + 1))) return null
                authority.substring(colonIdx)
            } else {
                ""
            }
            if (host.isEmpty()) return null
            if (host.equals("localhost", true) || host.endsWith(".localhost", true)) {
                return ParsedAuthority(host, HostKind.LOCAL_OR_IP, portSuffix)
            }
            if (isIPv4Literal(host)) {
                return ParsedAuthority(host, HostKind.LOCAL_OR_IP, portSuffix)
            }
            if (!isValidDomainHost(host)) return null
            return ParsedAuthority(host, HostKind.DOMAIN, portSuffix)
        }

        private fun isValidPort(port: String): Boolean {
            if (port.isEmpty() || port.length > 5) return false
            if (port.any { it !in '0'..'9' }) return false
            val value = port.toIntOrNull() ?: return false
            return value in 1..65535
        }

        private fun isValidIpv6Literal(value: String): Boolean {
            if (value.length < 2 || ':' !in value) return false
            return value.all { c ->
                c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' || c == ':' || c == '.'
            }
        }

        private fun isIPv4Literal(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            for (part in parts) {
                if (part.isEmpty() || part.length > 3) return false
                if (part.any { it !in '0'..'9' }) return false
                val value = part.toIntOrNull() ?: return false
                if (value !in 0..255) return false
            }
            return true
        }

        private fun isValidDomainHost(host: String): Boolean {
            if (host.length < 4 || host.length > 253) return false
            if (host.startsWith('.') || host.endsWith('.')) return false
            if (host.indexOf('.') <= 0) return false
            val labels = host.split('.')
            if (labels.size < 2) return false
            for (label in labels) {
                if (label.isEmpty() || label.length > 63) return false
                if (label.first() == '-' || label.last() == '-') return false
                for (c in label) {
                    if (!(c.isLetterOrDigit() || c == '-')) return false
                }
            }
            val tld = labels.last()
            if (tld.length < 2 || tld.none { it.isLetter() }) return false
            return true
        }

        fun factory(
            browserRepository: BrowserRepository,
            downloadRepository: DownloadRepository,
            settingsRepository: SettingsRepository,
            adBlocker: AdBlocker,
            mediaSniffer: MediaSniffer,
            hlsDashDownloader: HlsDashDownloader,
            segmentedDownloader: SegmentedDownloader,
            youTubeExtractor: YouTubeExtractor? = null,
            passwordRepository: PasswordRepository? = null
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
                    segmentedDownloader = segmentedDownloader,
                    youTubeExtractor = youTubeExtractor,
                    passwordRepository = passwordRepository
                ) as T
            }
        }
    }
}
