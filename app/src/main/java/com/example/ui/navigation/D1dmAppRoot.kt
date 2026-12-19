package com.example.ui.navigation

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.di.AppContainer
import com.example.domain.model.AppUpdateState
import com.example.ui.browser.BrowserScreen
import com.example.ui.browser.BrowserViewModel
import com.example.ui.browser.WebViewPool
import com.example.ui.components.AppUpdateBanner
import com.example.ui.components.AppUpdateDialog
import com.example.ui.downloads.DownloadsScreen
import com.example.ui.downloads.DownloadsViewModel
import com.example.ui.passwords.PasswordsScreen
import com.example.ui.passwords.PasswordsViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
object BrowserRoute

@Serializable
object DownloadsRoute

@Serializable
object PasswordsRoute

@Serializable
object SettingsRoute

private data class TopLevelDestination(
    val route: Any,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
fun D1dmAppRoot(container: AppContainer) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val appUpdateManager = container.appUpdateManager

    val browserViewModel: BrowserViewModel = viewModel(
        factory = BrowserViewModel.factory(
            browserRepository = container.browserRepository,
            downloadRepository = container.downloadRepository,
            settingsRepository = container.settingsRepository,
            adBlocker = container.adBlocker,
            mediaSniffer = container.mediaSniffer,
            hlsDashDownloader = container.hlsDashDownloader,
            segmentedDownloader = container.segmentedDownloader,
            youTubeExtractor = container.youTubeExtractor,
            passwordRepository = container.passwordRepository
        )
    )
    val downloadsViewModel: DownloadsViewModel = viewModel(
        factory = DownloadsViewModel.factory(
            downloadRepository = container.downloadRepository,
            settingsRepository = container.settingsRepository,
            storageManager = container.storageManager,
            youTubeExtractor = container.youTubeExtractor
        )
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            settingsRepository = container.settingsRepository,
            appUpdateManager = appUpdateManager,
            storageCleanupManager = container.storageCleanupManager,
            adBlocker = container.adBlocker,
            filterListManager = container.filterListManager
        )
    )
    val passwordsViewModel: PasswordsViewModel = viewModel(
        factory = PasswordsViewModel.factory(
            passwordRepository = container.passwordRepository
        )
    )

    val activeDownloadsCount by remember(downloadsViewModel) {
        downloadsViewModel.uiState
            .map { state -> state.downloads.count { it.status.isActive } }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)

    val updateState by appUpdateManager.state.collectAsStateWithLifecycle()
    val hasAvailableUpdate = updateState is AppUpdateState.Available ||
        updateState is AppUpdateState.ReadyToInstall

    LaunchedEffect(container) {
        val savedSettings = container.settingsRepository.settings.first()
        if (savedSettings.customAdBlockRules.isNotBlank()) {
            container.adBlocker.reloadRules(savedSettings.customAdBlockRules.lines())
        }
    }

    LaunchedEffect(appUpdateManager) {
        appUpdateManager.cleanupOldApks()
        appUpdateManager.checkForUpdates(manual = false)
    }

    LaunchedEffect(appUpdateManager) {
        appUpdateManager.installEvents.collect { apkPath ->
            runCatching {
                context.startActivity(appUpdateManager.buildInstallIntent(apkPath))
            }
        }
    }

    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    val exitFullscreen: () -> Unit = remember {
        {
            val cb = fullscreenCallback
            fullscreenView = null
            fullscreenCallback = null
            runCatching { cb?.onCustomViewHidden() }
        }
    }

    LaunchedEffect(fullscreenView) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreenView != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val webViewPool = remember(container) {
        WebViewPool(
            adBlocker = container.adBlocker,
            mediaSniffer = container.mediaSniffer,
            onPageState = { tabId, url, title, loading, progress, canBack, canForward, finished ->
                browserViewModel.onPageUpdated(
                    tabId = tabId,
                    url = url,
                    title = title,
                    isLoading = loading,
                    progress = progress,
                    canGoBack = canBack,
                    canGoForward = canForward,
                    recordHistoryOnFinish = finished
                )
            },
            onDownloadTriggered = { url, disp, mime ->
                browserViewModel.promptDownload(url, disp, mime)
            },
            onAdBlocked = { browserViewModel.incrementBlockedAd() },
            onPopupBlocked = { browserViewModel.incrementBlockedPopup() },
            onOpenNewTab = { url, incognito ->
                browserViewModel.createTab(isIncognito = incognito, initialUrl = url)
            },
            onLinkLongPressed = { linkUrl, linkText, imageUrl ->
                browserViewModel.onLinkLongPressed(linkUrl, linkText, imageUrl)
            },
            onYouTubeBridgeState = { tabId, pageUrl, visitorData, playerJson, playerJsUrl ->
                browserViewModel.onYouTubeBridgeState(tabId, pageUrl, visitorData, playerJson, playerJsUrl)
            },
            onLoginFormState = { tabId, pageUrl, hasLoginForm ->
                browserViewModel.onLoginFormState(tabId, pageUrl, hasLoginForm)
            },
            onCredentialsSubmitted = { tabId, pageUrl, siteTitle, username, password ->
                browserViewModel.onCredentialsSubmitted(tabId, pageUrl, siteTitle, username, password)
            },
            onPageError = { tabId, url, errorCode, description ->
                browserViewModel.onPageError(tabId, url, errorCode, description)
            },
            onShowFullscreenView = { view, callback ->
                fullscreenView = view
                fullscreenCallback = callback
            },
            onHideFullscreenView = {
                fullscreenView = null
                fullscreenCallback = null
            },
            onJsonMediaPayload = { tabId, pageUrl, pageTitle, payload ->
                browserViewModel.onJsonMediaPayload(tabId, pageUrl, pageTitle, payload)
            },
            isAdBlockEnabled = { browserViewModel.adBlockEnabledFlag },
            isPopupBlockEnabled = { browserViewModel.blockPopupsFlag },
            isIncognitoThirdPartyCookiesAllowed = { browserViewModel.incognitoMedia3pCookiesFlag },
            isAutoDetectJsonMediaEnabled = { browserViewModel.autoDetectJsonMediaFlag }
        )
    }

    DisposableEffect(lifecycleOwner, appUpdateManager, webViewPool) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    appUpdateManager.onHostResumed()
                    browserViewModel.uiState.value.activeTab?.let { active ->
                        if (active.url != BrowserViewModel.HOME_URL) {
                            webViewPool.resumeTab(active.id)
                        }
                    }
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    webViewPool.pauseAll()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose { webViewPool.destroyAll() }
    }

    val destinations = remember {
        listOf(
            TopLevelDestination(
                route = BrowserRoute,
                label = "Navegador",
                selectedIcon = Icons.Filled.Public,
                unselectedIcon = Icons.Outlined.Public,
                testTag = "nav_browser"
            ),
            TopLevelDestination(
                route = DownloadsRoute,
                label = "Descargas",
                selectedIcon = Icons.Filled.Download,
                unselectedIcon = Icons.Outlined.Download,
                testTag = "nav_downloads"
            ),
            TopLevelDestination(
                route = SettingsRoute,
                label = "Ajustes",
                selectedIcon = Icons.Filled.Settings,
                unselectedIcon = Icons.Outlined.Settings,
                testTag = "nav_settings"
            )
        )
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    val navigateTopLevel: (Any) -> Unit = { target ->
        navController.navigate(target) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        destinations.forEach { dest ->
                            val selected = currentDestination?.hasRoute(dest.route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        activeDownloadsCount = activeDownloadsCount,
                                        hasAvailableUpdate = hasAvailableUpdate
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        destinations.forEach { dest ->
                            val selected = currentDestination?.hasRoute(dest.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        activeDownloadsCount = activeDownloadsCount,
                                        hasAvailableUpdate = hasAvailableUpdate
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    AppUpdateBanner(
                        updateState = updateState,
                        onActionClick = {
                            when (val st = updateState) {
                                is AppUpdateState.Available -> appUpdateManager.startDownloadAndInstall(st.info)
                                is AppUpdateState.ReadyToInstall -> {
                                    when {
                                        st.signatureConflict -> appUpdateManager.showUpdateDialog()
                                        st.needsInstallPermission -> runCatching {
                                            context.startActivity(appUpdateManager.buildUnknownSourcesSettingsIntent())
                                        }
                                        else -> runCatching {
                                            context.startActivity(appUpdateManager.buildInstallIntent(st.apkFilePath))
                                        }
                                    }
                                }
                                else -> appUpdateManager.showUpdateDialog()
                            }
                        }
                    )

                    NavHost(
                        navController = navController,
                        startDestination = BrowserRoute,
                        modifier = Modifier.weight(1f)
                    ) {
                        composable<BrowserRoute> {
                            BrowserScreen(
                                viewModel = browserViewModel,
                                webViewPool = webViewPool
                            )
                        }
                        composable<DownloadsRoute> {
                            DownloadsScreen(viewModel = downloadsViewModel)
                        }
                        composable<PasswordsRoute> {
                            PasswordsScreen(viewModel = passwordsViewModel)
                        }
                        composable<SettingsRoute> {
                            SettingsScreen(
                                viewModel = settingsViewModel,
                                onNavigateToPasswords = { navController.navigate(PasswordsRoute) }
                            )
                        }
                    }
                }
            }
        }
    }

    AppUpdateDialog(
        updateState = updateState,
        onStartDownload = appUpdateManager::startDownloadAndInstall,
        onInstallNow = { apkPath ->
            runCatching {
                context.startActivity(appUpdateManager.buildInstallIntent(apkPath))
            }
        },
        onOpenPermissionSettings = {
            runCatching {
                context.startActivity(appUpdateManager.buildUnknownSourcesSettingsIntent())
            }
        },
        onExportApkToDownloads = appUpdateManager::exportUpdateApkToDownloads,
        onOpenAppInfoSettings = {
            runCatching {
                context.startActivity(appUpdateManager.buildAppDetailsSettingsIntent())
            }
        },
        onDismiss = appUpdateManager::dismissDialog
    )

    val activeFullscreenView = fullscreenView
    if (activeFullscreenView != null) {
        BackHandler(enabled = true, onBack = exitFullscreen)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("fullscreen_video_overlay")
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    FrameLayout(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                update = { containerLayout ->
                    if (activeFullscreenView.parent !== containerLayout) {
                        (activeFullscreenView.parent as? ViewGroup)?.removeView(activeFullscreenView)
                        containerLayout.removeAllViews()
                        containerLayout.addView(
                            activeFullscreenView,
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: TopLevelDestination,
    selected: Boolean,
    activeDownloadsCount: Int,
    hasAvailableUpdate: Boolean
) {
    val iconVector = if (selected) dest.selectedIcon else dest.unselectedIcon
    when {
        dest.route == DownloadsRoute && activeDownloadsCount > 0 -> {
            BadgedBox(
                badge = {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    ) {
                        Text(activeDownloadsCount.toString())
                    }
                }
            ) {
                Icon(imageVector = iconVector, contentDescription = dest.label)
            }
        }

        dest.route == SettingsRoute && hasAvailableUpdate -> {
            BadgedBox(
                badge = {
                    Badge(containerColor = MaterialTheme.colorScheme.secondary)
                }
            ) {
                Icon(imageVector = iconVector, contentDescription = dest.label)
            }
        }

        else -> {
            Icon(imageVector = iconVector, contentDescription = dest.label)
        }
    }
}

