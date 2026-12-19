package com.example.ui.browser

import android.content.Intent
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
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.ErrorOutline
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
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.repository.PasswordRepository
import com.example.domain.model.AdBlockBackendKind
import com.example.domain.model.BookmarkItem
import com.example.domain.model.BrowserTab
import com.example.domain.model.OmnibarPosition
import com.example.domain.model.PasswordItem
import com.example.engine.browser.AdBlocker
import com.example.engine.media.YouTubeExtractor

@Composable
fun OmnibarToolbar(
    activeTab: BrowserTab?,
    tabsCount: Int,
    searchEngineName: String,
    isCurrentBookmarked: Boolean,
    tabShieldTotalBlocked: Int,
    isCurrentDomainPaused: Boolean,
    position: OmnibarPosition,
    viewModel: BrowserViewModel,
    webViewPool: WebViewPool,
    onOpenTabsSheet: () -> Unit,
    onOpenBookmarksSheet: () -> Unit,
    onOpenMediaSheet: () -> Unit,
    onOpenShieldSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    val detectedMedia by viewModel.detectedMedia.collectAsStateWithLifecycle()
    val isHome = activeTab == null || activeTab.url == BrowserViewModel.HOME_URL

    val progressBar: @Composable () -> Unit = {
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

    Surface(
        color = if (activeTab?.isIncognito == true) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.52f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (position == OmnibarPosition.BOTTOM) {
                progressBar()
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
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
                        contentDescription = if (activeTab?.canGoBack == true) "Volver atrás" else "Ir al inicio",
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
                            contentDescription = "Avanzar",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                OmnibarAddressPill(
                    viewModel = viewModel,
                    webViewPool = webViewPool,
                    activeTab = activeTab,
                    searchEngineName = searchEngineName,
                    isCurrentDomainPaused = isCurrentDomainPaused,
                    tabShieldTotalBlocked = tabShieldTotalBlocked,
                    onOpenShieldSheet = onOpenShieldSheet,
                    modifier = Modifier.weight(1f)
                )

                // Brave-style quick Shield button with live counter when browsing
                if (!isHome) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(onClick = onOpenShieldSheet)
                            .semantics {
                                contentDescription = if (isCurrentDomainPaused) {
                                    "Escudo pausado en este sitio. Toca para configurar."
                                } else {
                                    "Escudo activo: $tabShieldTotalBlocked bloqueados en esta pestaña"
                                }
                            }
                            .testTag("omnibar_shield_button")
                    ) {
                        BadgedBox(
                            badge = {
                                if (!isCurrentDomainPaused && tabShieldTotalBlocked > 0) {
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.secondary,
                                        contentColor = MaterialTheme.colorScheme.onSecondary
                                    ) {
                                        Text(
                                            text = if (tabShieldTotalBlocked > 99) "99+" else "$tabShieldTotalBlocked",
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = when {
                                    isCurrentDomainPaused -> MaterialTheme.colorScheme.error
                                    activeTab?.isIncognito == true -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    }
                }

                // Tabs Counter Pill (48dp touch target)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onOpenTabsSheet)
                        .semantics { contentDescription = "$tabsCount pestañas abiertas" }
                        .testTag("browser_tabs_button")
                ) {
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary),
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

                // Overflow menu
                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Más opciones del navegador"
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
                                    leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        viewModel.clearPageError(activeTab.id)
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
                                text = { Text(if (isCurrentBookmarked) "Quitar marcador" else "Guardar marcador") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isCurrentBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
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
                                leadingIcon = { Icon(Icons.Default.Bookmark, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onOpenBookmarksSheet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Nueva pestaña") },
                                leadingIcon = { Icon(Icons.Default.Public, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    viewModel.createTab(isIncognito = false)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Nueva pestaña incógnito") },
                                leadingIcon = {
                                    Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                },
                                onClick = {
                                    showMenu = false
                                    viewModel.createTab(isIncognito = true)
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(if (activeTab?.isDesktopMode == true) "Cambiar a sitio móvil" else "Sitio de escritorio")
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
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
                            if (!isHome) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (position == OmnibarPosition.BOTTOM) "Mover barra arriba" else "Mover barra abajo"
                                        )
                                    },
                                    onClick = {
                                        showMenu = false
                                        viewModel.setOmnibarPosition(
                                            if (position == OmnibarPosition.BOTTOM) OmnibarPosition.TOP else OmnibarPosition.BOTTOM
                                        )
                                    }
                                )
                            }
                            if (detectedMedia.isNotEmpty() || YouTubeExtractor.isYouTubeUrl(activeTab?.url.orEmpty())) {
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

            if (position == OmnibarPosition.TOP) {
                progressBar()
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun OmnibarAddressPill(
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
    var isFocused by remember { mutableStateOf(false) }
    val isHome = activeTab == null || activeTab.url == BrowserViewModel.HOME_URL
    val isHttps = activeTab?.url?.startsWith("https://", ignoreCase = true) == true
    val domainPreview = remember(activeTab?.url) {
        AdBlocker.extractHostLower(activeTab?.url.orEmpty()).orEmpty()
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isFocused) 1f else 0.85f),
        border = BorderStroke(
            width = if (isFocused) 1.5.dp else 1.dp,
            color = when {
                isFocused -> MaterialTheme.colorScheme.primary
                activeTab?.isIncognito == true -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            }
        ),
        modifier = modifier.height(48.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = when {
                    activeTab?.isIncognito == true -> Icons.Default.Security
                    isHttps -> Icons.Default.Lock
                    else -> Icons.Default.Search
                },
                contentDescription = when {
                    activeTab?.isIncognito == true -> "Navegación privada"
                    isHttps -> "Conexión segura HTTPS"
                    else -> "Buscar"
                },
                modifier = Modifier.size(16.dp),
                tint = when {
                    activeTab?.isIncognito == true -> MaterialTheme.colorScheme.secondary
                    isHttps -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(Modifier.width(8.dp))

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (!isFocused && !isHome && domainPreview.isNotBlank()) {
                    Text(
                        text = domainPreview,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                BasicTextField(
                    value = if (!isFocused && !isHome && domainPreview.isNotBlank()) "" else addressInput,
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
                    decorationBox = { inner ->
                        if (isFocused || isHome || domainPreview.isBlank()) {
                            if (addressInput.isEmpty()) {
                                Text(
                                    text = "Buscar con $searchEngineName o URL",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        inner()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            isFocused = focusState.isFocused
                            if (focusState.isFocused && !isHome && activeTab != null) {
                                viewModel.updateAddressInput(activeTab.url)
                            }
                        }
                        .testTag("browser_address_input")
                )
            }

            if (isFocused && addressInput.isNotEmpty()) {
                IconButton(
                    onClick = { viewModel.updateAddressInput("") },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("browser_clear_address_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Limpiar dirección",
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else if (!isHome) {
                IconButton(
                    onClick = {
                        val wv = activeTab?.let { webViewPool.get(it.id) }
                        if (activeTab?.isLoading == true) {
                            wv?.stopLoading()
                        } else {
                            viewModel.clearPageError(activeTab?.id.orEmpty())
                            wv?.reload()
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("browser_reload_button")
                ) {
                    Icon(
                        imageVector = if (activeTab?.isLoading == true) Icons.Default.Close else Icons.Default.Refresh,
                        contentDescription = if (activeTab?.isLoading == true) "Detener carga" else "Recargar página",
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else if (isHome && tabShieldTotalBlocked > 0 && !isCurrentDomainPaused) {
                IconButton(
                    onClick = onOpenShieldSheet,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = "Ver escudo",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
fun WebErrorRecoveryView(
    error: WebPageError,
    isDomainPaused: Boolean,
    onRetry: () -> Unit,
    onPauseShieldAndReload: () -> Unit,
    onGoHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    val host = remember(error.url) {
        AdBlocker.extractHostLower(error.url).orEmpty().ifBlank { error.url }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .testTag("web_error_recovery_card")
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.size(56.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Error de carga",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                Text(
                    text = "No se pudo cargar la página",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = host,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                if (error.description.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = error.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onRetry,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("error_retry_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Reintentar carga")
                }
                if (!isDomainPaused) {
                    OutlinedButton(
                        onClick = onPauseShieldAndReload,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("error_pause_shield_button")
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Pausar escudo y recargar")
                    }
                }
                OutlinedButton(
                    onClick = onGoHome,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("error_go_home_button")
                ) {
                    Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Volver al inicio")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutofillBar(
    suggestions: List<PasswordItem>,
    onPickCredential: (PasswordItem) -> Unit,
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
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun SaveCredentialPromptCard(
    pending: PendingSaveCredential,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val displayHost = remember(pending.pageUrl) {
        PasswordRepository.extractNormalizedHost(pending.pageUrl)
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

private data class QuickAccessItem(
    val title: String,
    val url: String,
    val badge: String,
    val useSecondary: Boolean
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MinimalStartPage(
    searchEngineName: String,
    isIncognito: Boolean,
    adBlockEnabled: Boolean,
    blockedAdsCount: Int,
    blockedPopupsCount: Int,
    activeBackend: AdBlockBackendKind,
    bookmarks: List<BookmarkItem>,
    onSearchSubmit: (String) -> Unit,
    onOpenBookmark: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val clipboardManager = LocalClipboardManager.current
    val primaryGlow = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val secondaryGlow = MaterialTheme.colorScheme.secondary.copy(alpha = 0.11f)

    val speedDials = remember {
        listOf(
            QuickAccessItem("YouTube", "https://m.youtube.com", "YT", true),
            QuickAccessItem("Google", "https://www.google.com", "G", false),
            QuickAccessItem("Reddit", "https://www.reddit.com", "R", true),
            QuickAccessItem("Wikipedia", "https://es.wikipedia.org", "W", false),
            QuickAccessItem("GitHub", "https://github.com", "GH", false),
            QuickAccessItem("Twitch", "https://m.twitch.tv", "TW", true),
            QuickAccessItem("X / Twitter", "https://x.com", "X", false),
            QuickAccessItem("Archive", "https://archive.org", "IA", true)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .drawWithCache {
                val primaryBrush = Brush.radialGradient(
                    colors = listOf(primaryGlow, Color.Transparent),
                    center = Offset(size.width * 0.22f, size.height * 0.14f),
                    radius = size.minDimension * 0.72f
                )
                val goldBrush = Brush.radialGradient(
                    colors = listOf(secondaryGlow, Color.Transparent),
                    center = Offset(size.width * 0.84f, size.height * 0.26f),
                    radius = size.minDimension * 0.62f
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
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Branded Header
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
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.FlashOn,
                                contentDescription = "D1dm",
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
                    text = "Escudo rápido · Sniffer multimedia · Descarga turbo",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            if (isIncognito) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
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
                            text = "Sesión privada · Historial y caché se borran al cerrar la pestaña",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // Brave-style Live Privacy & Speed Card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Escudo D1dm",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (activeBackend == AdBlockBackendKind.NATIVE_RUST) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ) {
                            Text(
                                text = if (activeBackend == AdBlockBackendKind.NATIVE_RUST) {
                                    "Nativo Rust"
                                } else {
                                    "Motor Kotlin"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (activeBackend == AdBlockBackendKind.NATIVE_RUST) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StartMetricPill(
                            label = "Anuncios",
                            value = if (adBlockEnabled) "$blockedAdsCount" else "Off",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        StartMetricPill(
                            label = "Pop-ups",
                            value = if (adBlockEnabled) "$blockedPopupsCount" else "Off",
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.weight(1f)
                        )
                        StartMetricPill(
                            label = "Hilos DL",
                            value = "16x",
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Native Search Card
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
                        placeholder = { Text("Buscar con $searchEngineName o URL...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(
                                    onClick = { query = "" },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Borrar texto")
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
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Pegar", maxLines = 1, softWrap = false)
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                if (query.isNotBlank()) onSearchSubmit(query)
                            },
                            enabled = query.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Ir", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            // Speed Dials
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Accesos rápidos",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                speedDials.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowItems.forEach { site ->
                            val badgeContainer = if (site.useSecondary) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            }
                            val badgeContent = if (site.useSecondary) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 1.dp,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onSearchSubmit(site.url) }
                                    .semantics { contentDescription = "Abrir ${site.title}" }
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = badgeContainer,
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = site.badge,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = badgeContent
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

            if (bookmarks.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Marcadores guardados",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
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

@Composable
private fun StartMetricPill(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = color
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
