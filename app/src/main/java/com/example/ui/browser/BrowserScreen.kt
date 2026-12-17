package com.example.ui.browser

import android.content.Intent
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.BrowserTab
import com.example.ui.downloads.NewDownloadDialog
import com.example.ui.theme.GoldAccent
import com.example.ui.theme.TurquoiseAccent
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

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var showTabsSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showMediaSheet by remember { mutableStateOf(false) }
    var showShieldSheet by remember { mutableStateOf(false) }

    val activeTab = state.activeTab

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

    // Brave/1DM-style memory management: when switching tabs, drop the WebViews of the oldest
    // background tabs so the active (possibly heavy) tab always has enough memory to load.
    LaunchedEffect(activeTab?.id) {
        val tabId = activeTab?.id ?: return@LaunchedEffect
        webViewPool.discardInactiveBackgroundTabs(tabId)
    }

    BackHandler(enabled = activeTab?.canGoBack == true) {
        val tabId = activeTab?.id ?: return@BackHandler
        webViewPool.get(tabId)?.goBack()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            BrowserTopBar(
                activeTab = activeTab,
                tabsCount = state.tabs.size,
                searchEngineName = state.settings.searchEngine.displayName,
                isCurrentBookmarked = state.isCurrentBookmarked,
                tabShieldTotalBlocked = tabShieldStats.totalBlocked,
                isCurrentDomainPaused = remember(
                    activeTab?.id,
                    activeTab?.url,
                    activeTab?.isIncognito,
                    pausedDomains,
                    incognitoPausedByTab
                ) {
                    val host = com.example.engine.browser.AdBlocker.extractHostLower(activeTab?.url.orEmpty())
                    host != null && viewModel.adBlocker.isDomainPaused(
                        host = host,
                        tabId = activeTab?.id,
                        isIncognito = activeTab?.isIncognito == true
                    )
                },
                viewModel = viewModel,
                webViewPool = webViewPool,
                onOpenTabsSheet = { showTabsSheet = true },
                onOpenBookmarksSheet = { showBookmarksSheet = true },
                onOpenMediaSheet = { showMediaSheet = true },
                onOpenShieldSheet = { showShieldSheet = true }
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (activeTab == null || activeTab.url == BrowserViewModel.HOME_URL) {
                    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
                    val adStats by viewModel.adStats.collectAsStateWithLifecycle()
                    MinimalStartPage(
                        searchEngineName = state.settings.searchEngine.displayName,
                        isIncognito = activeTab?.isIncognito == true,
                        adBlockEnabled = state.settings.adBlockEnabled,
                        blockedAdsCount = adStats.blockedAds,
                        bookmarks = remember(bookmarks) { bookmarks.take(8) },
                        onSearchSubmit = { query ->
                            viewModel.submitAddressOrSearch(query)
                        },
                        onOpenBookmark = { url ->
                            activeTab?.let { viewModel.navigateTabTo(it.id, url) }
                        }
                    )
                } else {
                    key(activeTab.id) {
                        val stableInitialUrl = remember(activeTab.id) { activeTab.url }
                        keyedWebViewContainer(
                            tabId = activeTab.id,
                            isIncognito = activeTab.isIncognito,
                            isDesktopMode = activeTab.isDesktopMode,
                            initialUrl = stableInitialUrl,
                            webViewPool = webViewPool
                        )
                    }
                }
            }

            if (activeTab != null && activeTab.url != BrowserViewModel.HOME_URL && autofillSuggestions.isNotEmpty()) {
                AutofillBar(
                    suggestions = autofillSuggestions,
                    onPickCredential = { item ->
                        webViewPool.fillCredentials(activeTab.id, item.username, item.password)
                        viewModel.dismissAutofillSuggestions()
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("Credenciales rellenadas (${item.username.ifBlank { item.siteName }})")
                        }
                    },
                    onDismiss = viewModel::dismissAutofillSuggestions
                )
            }
        }

        if (activeTab != null && activeTab.url != BrowserViewModel.HOME_URL) {
            MediaDetectFab(
                viewModel = viewModel,
                youTubeState = youTubeState,
                onOpenMediaSheet = {
                    if (youTubeState is YouTubeUiState.Failed) {
                        webViewPool.requestYouTubeSnapshot(activeTab.id)
                    }
                    showMediaSheet = true
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        bottom = if (autofillSuggestions.isNotEmpty()) 76.dp else 16.dp
                    )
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
                    .padding(horizontal = 16.dp, vertical = 68.dp)
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 12.dp)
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
            onOpenUrl = { url ->
                activeTab?.let { viewModel.navigateTabTo(it.id, url) }
            },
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
            onProbeCandidate = viewModel::probeCandidateMetadata,
            onDownloadCandidate = viewModel::enqueueDetectedMedia,
            onDownloadSubtitle = viewModel::enqueueSubtitleDownload,
            onClearAll = viewModel::clearDetectedMedia,
            onClearShortOrGifs = viewModel::clearShortOrGifMedia,
            onDismiss = { showMediaSheet = false }
        )
    }

    if (showShieldSheet) {
        val currentHost = com.example.engine.browser.AdBlocker.extractHostLower(activeTab?.url.orEmpty())
        val isPaused = currentHost != null && viewModel.adBlocker.isDomainPaused(
            host = currentHost,
            tabId = activeTab?.id,
            isIncognito = activeTab?.isIncognito == true
        )
        ShieldConsoleSheet(
            currentHost = currentHost,
            isDomainPaused = isPaused,
            isIncognito = activeTab?.isIncognito == true,
            tabStats = tabShieldStats,
            logs = shieldLogs,
            onToggleDomainPause = {
                val pausedNow = viewModel.toggleDomainPauseForActiveTab()
                activeTab?.id?.let { tabId ->
                    if (activeTab.url != BrowserViewModel.HOME_URL) {
                        webViewPool.get(tabId)?.reload()
                    }
                }
                coroutineScope.launch {
                    snackbarHostState.showSnackbar(
                        if (pausedNow) "Escudo pausado en $currentHost" else "Escudo activado en $currentHost"
                    )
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
            onOpenInNewTab = { url ->
                viewModel.createTab(isIncognito = false, initialUrl = url)
            },
            onOpenInIncognito = { url ->
                viewModel.createTab(isIncognito = true, initialUrl = url)
            },
            onPreviewPage = viewModel::openPagePreview,
            onCopyLinkUrl = { url ->
                clipboardManager.setText(AnnotatedString(url))
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Dirección del enlace copiada")
                }
            },
            onCopyLinkText = { text ->
                clipboardManager.setText(AnnotatedString(text))
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Texto del enlace copiado")
                }
            },
            onAddToReadingList = { title, url ->
                viewModel.addReadingListBookmark(title, url)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Añadido a lista de lectura")
                }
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
            onDownloadImage = target.imageUrl?.let { imgUrl ->
                { viewModel.promptDownload(imgUrl) }
            },
            onDismiss = viewModel::dismissLinkContext
        )
    }

    previewUrl?.let { urlToPreview ->
        PagePreviewSheet(
            previewUrl = urlToPreview,
            onOpenInNewTab = { url ->
                viewModel.createTab(isIncognito = activeTab?.isIncognito == true, initialUrl = url)
            },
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
private fun BrowserTopBar(
    activeTab: BrowserTab?,
    tabsCount: Int,
    searchEngineName: String,
    isCurrentBookmarked: Boolean,
    tabShieldTotalBlocked: Int,
    isCurrentDomainPaused: Boolean,
    viewModel: BrowserViewModel,
    webViewPool: WebViewPool,
    onOpenTabsSheet: () -> Unit,
    onOpenBookmarksSheet: () -> Unit,
    onOpenMediaSheet: () -> Unit,
    onOpenShieldSheet: () -> Unit
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    val detectedMedia by viewModel.detectedMedia.collectAsStateWithLifecycle()
    val isHome = activeTab == null || activeTab.url == BrowserViewModel.HOME_URL

    Surface(
        color = if (activeTab?.isIncognito == true) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                // Navigation controls: Back & Forward
                IconButton(
                    onClick = {
                        if (activeTab?.canGoBack == true) {
                            webViewPool.get(activeTab.id)?.goBack()
                        } else {
                            activeTab?.let { viewModel.navigateTabTo(it.id, BrowserViewModel.HOME_URL) }
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("browser_back_button")
                ) {
                    Icon(
                        imageVector = if (activeTab?.canGoBack == true) {
                            Icons.AutoMirrored.Filled.ArrowBack
                        } else {
                            Icons.Default.Home
                        },
                        contentDescription = "Atrás / Inicio",
                        tint = if (activeTab?.canGoBack == true) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }

                if (!isHome && activeTab?.canGoForward == true) {
                    IconButton(
                        onClick = { webViewPool.get(activeTab.id)?.goForward() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_forward_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Adelante",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // Omnibar
                OmnibarAddressField(
                    viewModel = viewModel,
                    webViewPool = webViewPool,
                    activeTab = activeTab,
                    searchEngineName = searchEngineName,
                    isCurrentDomainPaused = isCurrentDomainPaused,
                    tabShieldTotalBlocked = tabShieldTotalBlocked,
                    onOpenShieldSheet = onOpenShieldSheet,
                    modifier = Modifier.weight(1f)
                )

                // Tabs Counter Pill (crisp 24dp square badge inside 48dp touch target)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onOpenTabsSheet)
                        .testTag("browser_tabs_button")
                ) {
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.75.dp, MaterialTheme.colorScheme.primary),
                        color = Color.Transparent,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = if (tabsCount > 99) "99+" else "$tabsCount",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // Menu
                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Opciones del navegador"
                        )
                    }
                    if (showMenu) {
                        val adStats by viewModel.adStats.collectAsStateWithLifecycle()
                        DropdownMenu(
                            expanded = true,
                            onDismissRequest = { showMenu = false }
                        ) {
                            if (!isHome) {
                                DropdownMenuItem(
                                    text = { Text("Recargar página") },
                                    leadingIcon = {
                                        Icon(Icons.Default.Refresh, contentDescription = null)
                                    },
                                    onClick = {
                                        showMenu = false
                                        webViewPool.get(activeTab.id)?.reload()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Compartir enlace") },
                                    leadingIcon = {
                                        Icon(Icons.Default.Share, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    },
                                    onClick = {
                                        showMenu = false
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, activeTab.url)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Compartir enlace"))
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (isCurrentBookmarked) "Quitar marcador" else "Guardar marcador"
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isCurrentBookmarked) {
                                            Icons.Default.Bookmark
                                        } else {
                                            Icons.Default.BookmarkBorder
                                        },
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                },
                                enabled = !isHome,
                                onClick = {
                                    viewModel.toggleBookmarkForCurrent()
                                    showMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Marcadores e historial") },
                                leadingIcon = {
                                    Icon(Icons.Default.Bookmark, contentDescription = null)
                                },
                                onClick = {
                                    showMenu = false
                                    onOpenBookmarksSheet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Nueva pestaña") },
                                leadingIcon = {
                                    Icon(Icons.Default.Public, contentDescription = null)
                                },
                                onClick = {
                                    showMenu = false
                                    viewModel.createTab(isIncognito = false)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Nueva pestaña incógnito") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Security,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    viewModel.createTab(isIncognito = true)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(if (activeTab?.isDesktopMode == true) "Modo móvil (Estándar)" else "Modo escritorio (Evita bots)") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Public,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    val newMode = !(activeTab?.isDesktopMode ?: false)
                                    viewModel.toggleDesktopModeForActiveTab()
                                    activeTab?.id?.let { tabId ->
                                        webViewPool.setDesktopMode(
                                            tabId = tabId,
                                            isDesktopMode = newMode,
                                            reloadIfLoaded = activeTab.url != BrowserViewModel.HOME_URL
                                        )
                                    }
                                }
                            )
                            if (detectedMedia.isNotEmpty() || com.example.engine.media.YouTubeExtractor.isYouTubeUrl(activeTab?.url.orEmpty())) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (detectedMedia.isNotEmpty()) {
                                                "Descargar medios (${detectedMedia.size})"
                                            } else {
                                                "Descargar video de YouTube"
                                            }
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.DownloadForOffline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showMenu = false
                                        onOpenMediaSheet()
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (isCurrentDomainPaused) {
                                            "Escudo pausado • Ver consola ($tabShieldTotalBlocked)"
                                        } else {
                                            "Escudo D1dm ($tabShieldTotalBlocked en pestaña • ${adStats.blockedAds} total)"
                                        },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Shield,
                                        contentDescription = null,
                                        tint = if (isCurrentDomainPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onOpenShieldSheet()
                                }
                            )
                        }
                    }
                }
            }

            if (activeTab?.isLoading == true) {
                LinearProgressIndicator(
                    progress = { (activeTab.progress.coerceIn(5, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OmnibarAddressField(
    viewModel: BrowserViewModel,
    webViewPool: WebViewPool,
    activeTab: BrowserTab?,
    searchEngineName: String,
    isCurrentDomainPaused: Boolean,
    tabShieldTotalBlocked: Int,
    onOpenShieldSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val addressInput by viewModel.addressInput.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val isHome = activeTab == null || activeTab.url == BrowserViewModel.HOME_URL
    val isHttps = activeTab?.url?.startsWith("https://", ignoreCase = true) == true

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (activeTab?.isIncognito == true) {
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            }
        ),
        modifier = modifier.height(44.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isHome) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onOpenShieldSheet)
                        .testTag("omnibar_shield_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = "Escudo D1dm ($tabShieldTotalBlocked bloqueados)",
                        modifier = Modifier.size(17.dp),
                        tint = when {
                            isCurrentDomainPaused -> MaterialTheme.colorScheme.error
                            activeTab?.isIncognito == true -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.primary
                        }
                    )
                }
                Spacer(Modifier.width(4.dp))
            } else {
                Icon(
                    imageVector = when {
                        activeTab?.isIncognito == true -> Icons.Default.Security
                        isHttps -> Icons.Default.Lock
                        else -> Icons.Default.Search
                    },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = when {
                        activeTab?.isIncognito == true -> MaterialTheme.colorScheme.secondary
                        isHttps -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Spacer(Modifier.width(8.dp))
            }
            Box(modifier = Modifier.weight(1f)) {
                if (addressInput.isEmpty()) {
                    Text(
                        text = "Buscar con $searchEngineName o URL",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = addressInput,
                    onValueChange = viewModel::updateAddressInput,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Go,
                        keyboardType = KeyboardType.Uri
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = {
                            focusManager.clearFocus()
                            viewModel.submitAddressOrSearch()
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("browser_address_input")
                )
            }

            // Reload or Clear button
            if (addressInput.isNotEmpty()) {
                IconButton(
                    onClick = {
                        val wv = activeTab?.let { webViewPool.get(it.id) }
                        if (isHome) {
                            viewModel.updateAddressInput("")
                        } else if (activeTab?.isLoading == true) {
                            wv?.stopLoading()
                        } else {
                            wv?.reload()
                        }
                    },
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("browser_reload_button")
                ) {
                    Icon(
                        imageVector = if (isHome) {
                            Icons.Default.Close
                        } else if (activeTab?.isLoading == true) {
                            Icons.Default.Close
                        } else {
                            Icons.Default.Refresh
                        },
                        contentDescription = "Recargar o borrar",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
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
        enter = scaleIn(),
        exit = scaleOut(),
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
                        hasPlayingMedia -> "Reproduciendo ($count)"
                        count == 1 -> "1 archivo"
                        else -> "$count medios"
                    }
                )
            },
            modifier = Modifier.testTag("media_detect_fab")
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutofillBar(
    suggestions: List<com.example.domain.model.PasswordItem>,
    onPickCredential: (com.example.domain.model.PasswordItem) -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("password_autofill_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Key,
                contentDescription = "Autocompletar contraseña",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                suggestions.take(3).forEach { item ->
                    AssistChip(
                        onClick = { onPickCredential(item) },
                        label = {
                            Text(
                                text = item.username.ifBlank { item.siteName },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        modifier = Modifier.testTag("autofill_chip_${item.id}")
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cerrar sugerencias",
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun SaveCredentialPromptCard(
    pending: PendingSaveCredential,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val displayHost = remember(pending.pageUrl) {
        com.example.data.repository.PasswordRepository.extractNormalizedHost(pending.pageUrl)
            ?: pending.siteTitle.ifBlank { pending.pageUrl }
    }
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .testTag("save_credential_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (pending.isUpdate) "¿Actualizar contraseña guardada?" else "¿Guardar contraseña en D1dm?",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = buildString {
                            append(displayHost)
                            if (pending.username.isNotBlank()) {
                                append(" • ")
                                append(pending.username)
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("save_credential_dismiss_button")
                ) {
                    Text("Ahora no")
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.testTag("save_credential_confirm_button")
                ) {
                    Text(if (pending.isUpdate) "Actualizar" else "Guardar")
                }
            }
        }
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
    androidx.compose.runtime.DisposableEffect(tabId) {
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

private data class QuickAccessItem(
    val title: String,
    val url: String,
    val badge: String,
    val color: Color
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MinimalStartPage(
    searchEngineName: String,
    isIncognito: Boolean,
    adBlockEnabled: Boolean,
    blockedAdsCount: Int,
    bookmarks: List<com.example.domain.model.BookmarkItem>,
    onSearchSubmit: (String) -> Unit,
    onOpenBookmark: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val clipboardManager = LocalClipboardManager.current
    val primaryGlow = TurquoiseAccent.copy(alpha = 0.12f)
    val goldGlow = GoldAccent.copy(alpha = 0.10f)

    val speedDials = remember {
        listOf(
            QuickAccessItem("YouTube", "https://m.youtube.com", "YT", Color(0xFFE53935)),
            QuickAccessItem("Google", "https://www.google.com", "G", Color(0xFF1E88E5)),
            QuickAccessItem("Reddit", "https://www.reddit.com", "R", Color(0xFFFF5722)),
            QuickAccessItem("Wikipedia", "https://es.wikipedia.org", "W", Color(0xFF546E7A)),
            QuickAccessItem("GitHub", "https://github.com", "GH", Color(0xFF5E35B1)),
            QuickAccessItem("Twitch", "https://m.twitch.tv", "TW", Color(0xFF8E24AA)),
            QuickAccessItem("Twitter / X", "https://x.com", "X", Color(0xFF263238)),
            QuickAccessItem("Archive", "https://archive.org", "IA", Color(0xFFFB8C00))
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .drawWithCache {
                val primaryBrush = Brush.radialGradient(
                    colors = listOf(primaryGlow, Color.Transparent),
                    center = Offset(size.width * 0.25f, size.height * 0.18f),
                    radius = size.minDimension * 0.7f
                )
                val goldBrush = Brush.radialGradient(
                    colors = listOf(goldGlow, Color.Transparent),
                    center = Offset(size.width * 0.8f, size.height * 0.28f),
                    radius = size.minDimension * 0.6f
                )
                onDrawBehind {
                    drawCircle(brush = primaryBrush)
                    drawCircle(brush = goldBrush)
                }
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Branded Logo Header
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.FlashOn,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Text(
                        text = "D1",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "dm",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "Navegador & Descargador Segmentado",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (isIncognito) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Modo incógnito activo · Sin historial ni cookies persistentes",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // Omnibar Native Search Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Buscar con $searchEngineName o ingresar URL...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Borrar"
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Search,
                            keyboardType = KeyboardType.Uri
                        ),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                focusManager.clearFocus()
                                if (query.isNotBlank()) onSearchSubmit(query)
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("start_page_search_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clip = clipboardManager.getText()?.text.orEmpty().trim()
                                if (clip.isNotEmpty()) {
                                    query = clip
                                    onSearchSubmit(clip)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier.height(42.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Pegar portapapeles",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                if (query.isNotBlank()) onSearchSubmit(query)
                            },
                            enabled = query.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp),
                            modifier = Modifier.height(42.dp)
                        ) {
                            Text("Ir", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            // Speed Dials (Accesos Rápidos) - 4 uniform columns aligned cleanly with cards
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Accesos rápidos",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    speedDials.chunked(4).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEach { site ->
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    tonalElevation = 1.dp,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { onSearchSubmit(site.url) }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(
                                            shape = CircleShape,
                                            color = site.color,
                                            modifier = Modifier.size(38.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = site.badge,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                        Text(
                                            text = site.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Native Dashboard Cards (AdBlock & Accelerated Downloader)
            Row(
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "AdBlock Pro",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = if (adBlockEnabled) "$blockedAdsCount elementos bloqueados" else "Desactivado",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Acelerador 16x",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "Hasta 16 hilos simultáneos",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Bookmarks (Marcadores)
            if (bookmarks.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Marcadores guardados",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        bookmarks.forEach { bm ->
                            AssistChip(
                                onClick = { onOpenBookmark(bm.url) },
                                label = {
                                    Text(
                                        text = bm.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Bookmark,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
