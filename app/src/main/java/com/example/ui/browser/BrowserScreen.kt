package com.example.ui.browser

import android.content.Intent
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.OmnibarPosition
import com.example.engine.browser.AdBlocker
import com.example.ui.downloads.NewDownloadDialog
import kotlinx.coroutines.launch

@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    webViewPool: WebViewPool,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navRequest by viewModel.navigationRequests.collectAsStateWithLifecycle()
    val backgroundRequest by viewModel.backgroundLoadRequests.collectAsStateWithLifecycle()
    val linkContext by viewModel.linkContext.collectAsStateWithLifecycle()
    val previewUrl by viewModel.previewUrl.collectAsStateWithLifecycle()
    val youTubeState by viewModel.activeYouTubeState.collectAsStateWithLifecycle()
    val autofillSuggestions by viewModel.autofillSuggestions.collectAsStateWithLifecycle()
    val pendingSaveCredential by viewModel.pendingSaveCredential.collectAsStateWithLifecycle()
    val shieldLogs by viewModel.activeTabShieldLogs.collectAsStateWithLifecycle()
    val tabShieldStats by viewModel.activeTabShieldStats.collectAsStateWithLifecycle()
    val pausedDomains by viewModel.pausedDomains.collectAsStateWithLifecycle()
    val incognitoPausedByTab by viewModel.incognitoPausedByTab.collectAsStateWithLifecycle()
    val activePageError by viewModel.activePageError.collectAsStateWithLifecycle()
    val activeBackend by viewModel.activeAdBlockBackend.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var showTabsSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showMediaSheet by remember { mutableStateOf(false) }
    var showShieldSheet by remember { mutableStateOf(false) }

    val activeTab = state.activeTab
    val isHome = activeTab == null || activeTab.url == BrowserViewModel.HOME_URL
    val omnibarPosition = state.settings.omnibarPosition

    val isCurrentDomainPaused = remember(
        activeTab?.id,
        activeTab?.url,
        activeTab?.isIncognito,
        pausedDomains,
        incognitoPausedByTab
    ) {
        val host = AdBlocker.extractHostLower(activeTab?.url.orEmpty())
        host != null && viewModel.adBlocker.isDomainPaused(
            host = host,
            tabId = activeTab?.id,
            isIncognito = activeTab?.isIncognito == true
        )
    }

    LaunchedEffect(navRequest) {
        val req = navRequest ?: return@LaunchedEffect
        val (tabId, url) = req
        webViewPool.loadUrlIfNeeded(tabId, url)
        viewModel.consumeNavigationRequest()
    }

    LaunchedEffect(backgroundRequest) {
        val bgTab = backgroundRequest ?: return@LaunchedEffect
        webViewPool.preloadBackgroundTab(
            context = context,
            tabId = bgTab.id,
            isIncognito = bgTab.isIncognito,
            isDesktopMode = bgTab.isDesktopMode,
            url = bgTab.url
        )
        viewModel.consumeBackgroundLoadRequest()
    }

    LaunchedEffect(activeTab?.id) {
        val tabId = activeTab?.id ?: return@LaunchedEffect
        webViewPool.discardInactiveBackgroundTabs(tabId)
    }

    BackHandler(enabled = activeTab?.canGoBack == true) {
        val tabId = activeTab?.id ?: return@BackHandler
        viewModel.clearPageError(tabId)
        webViewPool.get(tabId)?.goBack()
    }

    val openShieldConsole: () -> Unit = {
        viewModel.flushShieldTelemetry()
        showShieldSheet = true
    }

    val toolbar: @Composable () -> Unit = {
        OmnibarToolbar(
            activeTab = activeTab,
            tabsCount = state.tabs.size,
            searchEngineName = state.settings.searchEngine.displayName,
            isCurrentBookmarked = state.isCurrentBookmarked,
            tabShieldTotalBlocked = tabShieldStats.totalBlocked,
            isCurrentDomainPaused = isCurrentDomainPaused,
            position = omnibarPosition,
            viewModel = viewModel,
            webViewPool = webViewPool,
            onOpenTabsSheet = { showTabsSheet = true },
            onOpenBookmarksSheet = { showBookmarksSheet = true },
            onOpenMediaSheet = { showMediaSheet = true },
            onOpenShieldSheet = openShieldConsole
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (omnibarPosition == OmnibarPosition.TOP) {
                toolbar()
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val currentPageError = activePageError
                when {
                    isHome || activeTab == null -> {
                        val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
                        val adStats by viewModel.adStats.collectAsStateWithLifecycle()
                        MinimalStartPage(
                            searchEngineName = state.settings.searchEngine.displayName,
                            isIncognito = activeTab?.isIncognito == true,
                            adBlockEnabled = state.settings.adBlockEnabled,
                            blockedAdsCount = adStats.blockedAds,
                            blockedPopupsCount = adStats.blockedPopups,
                            activeBackend = activeBackend,
                            bookmarks = remember(bookmarks) { bookmarks.take(8) },
                            onSearchSubmit = { query -> viewModel.submitAddressOrSearch(query) },
                            onOpenBookmark = { url -> activeTab?.let { viewModel.navigateTabTo(it.id, url) } }
                        )
                    }
                    currentPageError != null -> {
                        val tab = activeTab
                        WebErrorRecoveryView(
                            error = currentPageError,
                            isDomainPaused = isCurrentDomainPaused,
                            onRetry = {
                                viewModel.clearPageError(tab.id)
                                val wv = webViewPool.get(tab.id)
                                if (wv != null && currentPageError.url.isNotBlank()) {
                                    wv.loadUrl(currentPageError.url)
                                } else if (wv != null) {
                                    wv.reload()
                                } else if (currentPageError.url.isNotBlank() && currentPageError.url != tab.url) {
                                    viewModel.navigateTabTo(tab.id, currentPageError.url)
                                }
                            },
                            onPauseShieldAndReload = {
                                viewModel.toggleDomainPauseForActiveTab()
                                viewModel.clearPageError(tab.id)
                                val wv = webViewPool.get(tab.id)
                                if (wv != null && currentPageError.url.isNotBlank()) {
                                    wv.loadUrl(currentPageError.url)
                                } else if (wv != null) {
                                    wv.reload()
                                } else if (currentPageError.url.isNotBlank() && currentPageError.url != tab.url) {
                                    viewModel.navigateTabTo(tab.id, currentPageError.url)
                                }
                            },
                            onGoHome = {
                                viewModel.clearPageError(tab.id)
                                viewModel.navigateTabTo(tab.id, BrowserViewModel.HOME_URL)
                            }
                        )
                    }
                    else -> {
                        val tab = activeTab
                        key(tab.id) {
                            val stableInitialUrl = remember(tab.id) { tab.url }
                            keyedWebViewContainer(
                                tabId = tab.id,
                                isIncognito = tab.isIncognito,
                                isDesktopMode = tab.isDesktopMode,
                                initialUrl = stableInitialUrl,
                                webViewPool = webViewPool
                            )
                        }
                    }
                }
            }

            if (!isHome && autofillSuggestions.isNotEmpty()) {
                AutofillBar(
                    suggestions = autofillSuggestions,
                    onPickCredential = { item ->
                        activeTab?.let { webViewPool.fillCredentials(it.id, item.username, item.password) }
                        viewModel.dismissAutofillSuggestions()
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("Credenciales rellenadas (${item.username.ifBlank { item.siteName }})")
                        }
                    },
                    onDismiss = viewModel::dismissAutofillSuggestions
                )
            }

            if (omnibarPosition == OmnibarPosition.BOTTOM) {
                toolbar()
            }
        }

        if (!isHome && activePageError == null) {
            val extraBottom = when {
                omnibarPosition == OmnibarPosition.BOTTOM && autofillSuggestions.isNotEmpty() -> 128.dp
                omnibarPosition == OmnibarPosition.BOTTOM -> 76.dp
                autofillSuggestions.isNotEmpty() -> 76.dp
                else -> 16.dp
            }
            MediaDetectFab(
                viewModel = viewModel,
                youTubeState = youTubeState,
                onOpenMediaSheet = {
                    if (youTubeState is YouTubeUiState.Failed) {
                        activeTab?.let { webViewPool.requestYouTubeSnapshot(it.id) }
                    }
                    showMediaSheet = true
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(start = 16.dp, end = 16.dp, bottom = extraBottom)
            )
        }

        pendingSaveCredential?.let { pending ->
            SaveCredentialPromptCard(
                pending = pending,
                onConfirm = {
                    val msg = if (pending.isUpdate) "Contraseña actualizada en D1dm" else "Contraseña guardada en D1dm"
                    viewModel.acceptSaveCredential()
                    coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                },
                onDismiss = viewModel::dismissSaveCredential,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(
                        horizontal = 16.dp,
                        vertical = if (omnibarPosition == OmnibarPosition.TOP) 68.dp else 18.dp
                    )
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = if (omnibarPosition == OmnibarPosition.BOTTOM) 72.dp else 12.dp
                )
        )
    }

    if (showTabsSheet) {
        TabSwitcherSheet(
            tabs = state.tabs,
            activeTabId = state.activeTabId,
            onSelectTab = viewModel::selectTab,
            onCloseTab = { id ->
                viewModel.closeTab(id) { tabId, incognito ->
                    webViewPool.destroyTab(tabId, incognito)
                }
            },
            onNewNormalTab = { viewModel.createTab(isIncognito = false) },
            onNewIncognitoTab = { viewModel.createTab(isIncognito = true) },
            onDismiss = { showTabsSheet = false }
        )
    }

    if (showBookmarksSheet) {
        val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
        val history by viewModel.history.collectAsStateWithLifecycle()
        BookmarksHistorySheet(
            bookmarks = bookmarks,
            history = history,
            onOpenUrl = { url -> activeTab?.let { viewModel.navigateTabTo(it.id, url) } },
            onDeleteBookmark = viewModel::deleteBookmark,
            onDeleteHistoryItem = viewModel::deleteHistoryItem,
            onClearHistory = viewModel::clearHistory,
            onDismiss = { showBookmarksSheet = false }
        )
    }

    if (showMediaSheet) {
        val detectedMedia by viewModel.detectedMedia.collectAsStateWithLifecycle()
        MediaDetectorSheet(
            candidates = detectedMedia,
            probingUrl = state.probingVariantsForUrl,
            youTubeState = youTubeState,
            onRetryYouTube = {
                activeTab?.let { webViewPool.requestYouTubeSnapshot(it.id) }
                viewModel.retryYouTubeExtraction()
            },
            onRescanMedia = {
                activeTab?.let { webViewPool.requestMediaRescan(it.id) }
            },
            onProbeCandidate = viewModel::probeCandidateMetadata,
            onDownloadCandidate = viewModel::enqueueDetectedMedia,
            onDownloadSubtitle = viewModel::enqueueSubtitleDownload,
            onClearAll = viewModel::clearDetectedMedia,
            onClearShortOrGifs = viewModel::clearShortOrGifMedia,
            onDismiss = { showMediaSheet = false }
        )
    }

    if (showShieldSheet) {
        val currentHost = AdBlocker.extractHostLower(activeTab?.url.orEmpty())
        ShieldConsoleSheet(
            currentHost = currentHost,
            isDomainPaused = isCurrentDomainPaused,
            isIncognito = activeTab?.isIncognito == true,
            activeBackend = activeBackend,
            blockingStrength = state.settings.blockingStrength,
            tabStats = tabShieldStats,
            logs = shieldLogs,
            onToggleDomainPause = {
                val pausedNow = viewModel.toggleDomainPauseForActiveTab()
                activeTab?.id?.let { tabId ->
                    if (activeTab.url != BrowserViewModel.HOME_URL) {
                        viewModel.clearPageError(tabId)
                        webViewPool.get(tabId)?.reload()
                    }
                }
                coroutineScope.launch {
                    snackbarHostState.showSnackbar(
                        if (pausedNow) "Escudo pausado en $currentHost" else "Escudo activado en $currentHost"
                    )
                }
            },
            onSelectBlockingStrength = { mode ->
                viewModel.setBlockingStrength(mode)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Intensidad del escudo: ${mode.displayName}")
                }
            },
            onClearLogs = viewModel::clearActiveTabShieldLogs,
            onDismiss = { showShieldSheet = false }
        )
    }

    linkContext?.let { target ->
        LinkContextSheet(
            target = target,
            onOpenInBackground = { url ->
                viewModel.createBackgroundTab(url, isIncognito = activeTab?.isIncognito == true)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Pestaña abierta en segundo plano")
                }
            },
            onOpenInNewTab = { url -> viewModel.createTab(isIncognito = false, initialUrl = url) },
            onOpenInIncognito = { url -> viewModel.createTab(isIncognito = true, initialUrl = url) },
            onPreviewPage = viewModel::openPagePreview,
            onCopyLinkUrl = { url ->
                clipboardManager.setText(AnnotatedString(url))
                coroutineScope.launch { snackbarHostState.showSnackbar("Dirección del enlace copiada") }
            },
            onCopyLinkText = { text ->
                clipboardManager.setText(AnnotatedString(text))
                coroutineScope.launch { snackbarHostState.showSnackbar("Texto del enlace copiado") }
            },
            onAddToReadingList = { title, url ->
                viewModel.addReadingListBookmark(title, url)
                coroutineScope.launch { snackbarHostState.showSnackbar("Añadido a lista de lectura") }
            },
            onShareLink = { url ->
                runCatching {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, url)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Compartir enlace"))
                }
            },
            onDownloadImage = target.imageUrl?.let { imgUrl -> { viewModel.promptDownload(imgUrl) } },
            onDismiss = viewModel::dismissLinkContext
        )
    }

    previewUrl?.let { urlToPreview ->
        PagePreviewSheet(
            previewUrl = urlToPreview,
            onOpenInNewTab = { url -> viewModel.createTab(isIncognito = activeTab?.isIncognito == true, initialUrl = url) },
            onDismiss = viewModel::dismissPagePreview
        )
    }

    state.pendingDownloadPrompt?.let { prompt ->
        NewDownloadDialog(
            initialUrl = prompt.url,
            initialFileName = prompt.fileName,
            defaultConnections = state.settings.maxConnections,
            defaultWifiOnly = state.settings.wifiOnlyDefault,
            defaultSpeedLimitKBps = state.settings.speedLimitKBps,
            onDismiss = viewModel::dismissDownloadPrompt,
            onConfirm = { url, fileName, connections, wifiOnly, scheduledAt, speedLimit ->
                viewModel.startDownloadFromPrompt(
                    url = url,
                    fileName = fileName,
                    mimeType = prompt.mimeType,
                    connections = connections,
                    wifiOnly = wifiOnly,
                    scheduledAtMillis = scheduledAt,
                    speedLimitKBps = speedLimit,
                    headers = prompt.headers,
                    streamFormat = prompt.streamFormat
                )
            }
        )
    }
}

@Composable
private fun MediaDetectFab(
    viewModel: BrowserViewModel,
    youTubeState: YouTubeUiState,
    onOpenMediaSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val detectedMedia by viewModel.detectedMedia.collectAsStateWithLifecycle()
    val fabCandidates = remember(detectedMedia) { detectedMedia.filterNot { it.isShortOrGif } }
    val hasYouTube = remember(fabCandidates) { fabCandidates.any { it.id.contains("_yt_") } }
    val hasPlayingMedia = remember(fabCandidates) { fabCandidates.any { it.isPlaying } }
    val isVisible = fabCandidates.isNotEmpty() ||
        youTubeState is YouTubeUiState.Extracting ||
        youTubeState is YouTubeUiState.Failed

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn() + scaleIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
        exit = fadeOut() + scaleOut(),
        modifier = modifier
    ) {
        ExtendedFloatingActionButton(
            onClick = onOpenMediaSheet,
            containerColor = if (youTubeState is YouTubeUiState.Failed && fabCandidates.isEmpty()) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.secondary
            },
            contentColor = if (youTubeState is YouTubeUiState.Failed && fabCandidates.isEmpty()) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondary
            },
            icon = {
                if (youTubeState is YouTubeUiState.Extracting && fabCandidates.isEmpty()) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.DownloadForOffline,
                        contentDescription = "Descargar multimedia detectada"
                    )
                }
            },
            text = {
                val count = fabCandidates.size
                Text(
                    text = when {
                        hasYouTube -> "Descargar video"
                        youTubeState is YouTubeUiState.Extracting && count == 0 -> "Analizando YouTube..."
                        youTubeState is YouTubeUiState.Failed && count == 0 -> "Descargar YouTube"
                        hasPlayingMedia && count == 1 -> "Descargar video"
                        hasPlayingMedia -> "Descargar ($count)"
                        count == 1 -> "1 medio listo"
                        else -> "$count medios"
                    }
                )
            },
            modifier = Modifier.testTag("media_detect_fab")
        )
    }
}

@Composable
private fun keyedWebViewContainer(
    tabId: String,
    isIncognito: Boolean,
    isDesktopMode: Boolean,
    initialUrl: String,
    webViewPool: WebViewPool
) {
    DisposableEffect(tabId) {
        onDispose {
            webViewPool.pauseTab(tabId)
        }
    }

    AndroidView(
        factory = { context ->
            FrameLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
        },
        update = { container ->
            val wv: WebView = webViewPool.getOrCreate(
                context = container.context,
                tabId = tabId,
                isIncognito = isIncognito,
                isDesktopMode = isDesktopMode,
                initialUrl = initialUrl,
                deferLoad = true
            )
            if (container.childCount != 1 || container.getChildAt(0) !== wv) {
                container.removeAllViews()
                (wv.parent as? ViewGroup)?.removeView(wv)
                container.addView(
                    wv,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
            webViewPool.resumeTab(tabId)
            webViewPool.ensureInitialLoad(tabId, initialUrl)
        },
        onRelease = { container ->
            container.removeAllViews()
        },
        modifier = Modifier.fillMaxSize()
    )
}
