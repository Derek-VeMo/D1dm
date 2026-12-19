package com.example.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URI
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.Shield
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import com.example.engine.browser.BlockCategory
import com.example.engine.browser.BlockedRequestLogEntry
import com.example.engine.browser.TabShieldStats
import com.example.domain.model.AdBlockBackendKind
import com.example.domain.model.BlockingStrengthMode
import com.example.domain.model.BookmarkItem
import com.example.domain.model.BrowserTab
import com.example.domain.model.DownloadContainer
import com.example.domain.model.HistoryItem
import com.example.domain.model.MediaCandidate
import com.example.domain.model.MediaDetectionSource
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import com.example.ui.components.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabSwitcherSheet(
    tabs: List<BrowserTab>,
    activeTabId: String,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewNormalTab: () -> Unit,
    onNewIncognitoTab: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Pestañas (${tabs.size})",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        onNewIncognitoTab()
                        onDismiss()
                    },
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("new_incognito_tab_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Incógnito",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = {
                        onNewNormalTab()
                        onDismiss()
                    },
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("new_normal_tab_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Nueva pestaña",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val activeTabIndex = remember(tabs, activeTabId) {
                tabs.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
            }
            val listState = rememberLazyListState()
            LaunchedEffect(Unit) {
                if (activeTabIndex > 0) {
                    listState.scrollToItem(activeTabIndex)
                }
            }

            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(tabs, key = { it.id }) { tab ->
                    val isActive = tab.id == activeTabId
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                isActive && tab.isIncognito -> MaterialTheme.colorScheme.secondaryContainer
                                isActive -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectTab(tab.id)
                                onDismiss()
                            }
                            .testTag("tab_item_${tab.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (tab.isIncognito) Icons.Default.Security else Icons.Default.Public,
                                contentDescription = if (tab.isIncognito) "Incógnito" else "Pestaña normal",
                                tint = if (tab.isIncognito) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tab.title.ifBlank { "Nueva pestaña" },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (tab.url == BrowserViewModel.HOME_URL) "Inicio de D1dm" else tab.url,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { onCloseTab(tab.id) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("close_tab_${tab.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Cerrar pestaña"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksHistorySheet(
    bookmarks: List<BookmarkItem>,
    history: List<HistoryItem>,
    onOpenUrl: (String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onDeleteHistoryItem: (Long) -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Marcadores (${bookmarks.size})") },
                    icon = { Icon(Icons.Default.Bookmark, contentDescription = null) },
                    modifier = Modifier.testTag("sheet_bookmarks_tab")
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Historial (${history.size})") },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    modifier = Modifier.testTag("sheet_history_tab")
                )
            }

            if (selectedTab == 0) {
                if (bookmarks.isEmpty()) {
                    EmptySheetMessage("Aún no tienes marcadores guardados.")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(bookmarks, key = { it.id }) { bm ->
                            UrlListRow(
                                title = bm.title,
                                url = bm.url,
                                onClick = {
                                    onOpenUrl(bm.url)
                                    onDismiss()
                                },
                                onDelete = { onDeleteBookmark(bm.id) }
                            )
                        }
                    }
                }
            } else {
                if (history.isEmpty()) {
                    EmptySheetMessage("Tu historial de navegación está vacío.")
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onClearHistory,
                            modifier = Modifier.testTag("clear_history_button")
                        ) {
                            Text("Limpiar historial")
                        }
                    }
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(history, key = { it.id }) { item ->
                            UrlListRow(
                                title = item.title,
                                url = item.url,
                                onClick = {
                                    onOpenUrl(item.url)
                                    onDismiss()
                                },
                                onDelete = { onDeleteHistoryItem(item.id) }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun UrlListRow(
    title: String,
    url: String,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Eliminar"
                )
            }
        }
    }
}

@Composable
private fun EmptySheetMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(24.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaDetectorSheet(
    candidates: List<MediaCandidate>,
    probingUrl: String?,
    youTubeState: YouTubeUiState = YouTubeUiState.Idle,
    onRetryYouTube: () -> Unit = {},
    onRescanMedia: () -> Unit = {},
    onProbeCandidate: (MediaCandidate) -> Unit,
    onDownloadCandidate: (
        MediaCandidate,
        StreamVariant?,
        DownloadContainer?,
        StreamVariant?,
        Long?,
        Long?
    ) -> Unit,
    onDownloadSubtitle: (MediaCandidate, SubtitleTrack) -> Unit = { _, _ -> },
    onClearAll: () -> Unit,
    onClearShortOrGifs: () -> Unit,
    onDismiss: () -> Unit
) {
    var showShortOrGifs by remember { mutableStateOf(false) }
    val mainList = remember(candidates) { candidates.filterNot { it.isShortOrGif } }
    val shortList = remember(candidates) { candidates.filter { it.isShortOrGif } }
    val displayed = if (showShortOrGifs) candidates else mainList

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Multimedia detectada",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onRescanMedia,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("rescan_media_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Volver a escanear la página",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                if (candidates.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            showShortOrGifs = false
                            onClearAll()
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("clear_media_sources_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Limpiar lista de fuentes",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Limpiar")
                    }
                }
            }

            val sourcePage = candidates.firstOrNull()?.sourcePageUrl?.takeIf { it.isNotBlank() }
            if (sourcePage != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Página: $sourcePage",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = !showShortOrGifs,
                    onClick = { showShortOrGifs = false },
                    label = { Text("Principal (${mainList.size})") },
                    modifier = Modifier.testTag("filter_main_media_chip")
                )
                if (shortList.isNotEmpty()) {
                    FilterChip(
                        selected = showShortOrGifs,
                        onClick = { showShortOrGifs = !showShortOrGifs },
                        label = { Text("Clips / GIF (${shortList.size})") },
                        modifier = Modifier.testTag("filter_all_media_chip")
                    )
                    AssistChip(
                        onClick = {
                            showShortOrGifs = false
                            onClearShortOrGifs()
                        },
                        label = { Text("Vaciar GIFs") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("clear_short_media_chip")
                    )
                }
            }

            when (youTubeState) {
                is YouTubeUiState.Extracting -> {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Analizando video de YouTube...",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Obteniendo calidades MP4 y pistas de audio M4A.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                is YouTubeUiState.Failed -> {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "No se pudo extraer el video de YouTube",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = youTubeState.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            FilledTonalButton(
                                onClick = onRetryYouTube,
                                modifier = Modifier.testTag("retry_youtube_extract_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Reintentar extracción")
                            }
                        }
                    }
                }
                else -> Unit
            }

            if (displayed.isEmpty()) {
                if (youTubeState is YouTubeUiState.Idle || youTubeState is YouTubeUiState.Ready) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        EmptySheetMessage(
                            if (shortList.isNotEmpty()) {
                                "Solo se detectaron clips cortos o previews. Activa \"Clips / GIF\" arriba para verlos o pulsa volver a escanear tras reproducir el video principal."
                            } else {
                                "Inicia la reproducción del video o pulsa volver a escanear para buscar manifiestos HLS, DASH o MP4."
                            }
                        )
                        OutlinedButton(
                            onClick = onRescanMedia,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Volver a escanear página")
                        }
                    }
                } else {
                    Spacer(Modifier.height(12.dp))
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(displayed, key = { it.id }) { item ->
                        LaunchedEffect(item.id) {
                            onProbeCandidate(item)
                        }
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (item.isPlaying) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                            border = if (item.isPlaying) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.secondary)
                            } else null,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (item.isPlaying) {
                                        Surface(
                                            shape = MaterialTheme.shapes.small,
                                            color = MaterialTheme.colorScheme.secondary,
                                            contentColor = MaterialTheme.colorScheme.onSecondary
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.PlayArrow,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Text(
                                                    text = if (item.id.contains("_yt_")) "YOUTUBE DETECTADO" else "REPRODUCIENDO",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                                    ) {
                                        Text(
                                            text = when (item.source) {
                                                MediaDetectionSource.YOUTUBE_EXTRACTOR -> "YouTube"
                                                MediaDetectionSource.JSON_EXTRACTOR -> "JSON"
                                                MediaDetectionSource.PLAYER_HOOK -> "Reproductor"
                                                MediaDetectionSource.NETWORK -> "Red"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    val isAudio = item.mimeType.startsWith("audio/")
                                    Icon(
                                        imageVector = if (isAudio) Icons.Default.Audiotrack else Icons.Default.Videocam,
                                        contentDescription = null,
                                        tint = if (item.isPlaying || item.format != StreamFormat.DIRECT) {
                                            MaterialTheme.colorScheme.secondary
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val details = buildList {
                                            add(
                                                when (item.format) {
                                                    StreamFormat.HLS -> "HLS → MP4"
                                                    StreamFormat.DASH -> "DASH → MP4"
                                                    StreamFormat.DUAL_MP4 -> "HD MP4"
                                                    StreamFormat.DIRECT -> item.mimeType
                                                        .substringAfter('/')
                                                        .uppercase()
                                                        .ifBlank { "MP4" }
                                                }
                                            )
                                            item.qualityBadge?.let { add(it) }
                                            item.durationBadge?.let { add(it) }
                                            if (item.sizeBytes > 0L) {
                                                add(Formatters.formatBytes(item.sizeBytes))
                                            }
                                        }.joinToString(" • ")

                                        Text(
                                            text = details,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )

                                        val subtitle = item.author.takeIf { it.isNotBlank() }
                                            ?: runCatching { URI(item.url).host }.getOrNull().orEmpty()
                                        if (subtitle.isNotBlank()) {
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                    val isAudioCandidate = item.mimeType.startsWith("audio/", ignoreCase = true)
                                    var selectedContainer by remember(item.id) {
                                        mutableStateOf(
                                            if (isAudioCandidate) DownloadContainer.M4A else DownloadContainer.MP4
                                        )
                                    }
                                    val audioVariants = remember(item.variants) {
                                        item.variants.filter { it.isAudioOnly }
                                    }
                                    var selectedAudioTrack by remember(item.id, audioVariants) {
                                        mutableStateOf(audioVariants.firstOrNull())
                                    }
                                    var showTrimControls by remember(item.id) { mutableStateOf(false) }
                                    var trimStartText by remember(item.id) { mutableStateOf("") }
                                    var trimEndText by remember(item.id) { mutableStateOf("") }
                                    val parsedStartMs = remember(trimStartText) { parseMmSsToMs(trimStartText) }
                                    val parsedEndMs = remember(trimEndText) { parseMmSsToMs(trimEndText) }

                                    if (!isAudioCandidate) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            DownloadContainer.entries.forEach { container ->
                                                FilterChip(
                                                    selected = selectedContainer == container,
                                                    onClick = { selectedContainer = container },
                                                    label = { Text(container.label) },
                                                    modifier = Modifier.testTag("container_${container.extension}_${item.id}")
                                                )
                                            }
                                            FilterChip(
                                                selected = showTrimControls,
                                                onClick = { showTrimControls = !showTrimControls },
                                                label = { Text("Rango de tiempo") },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Default.ContentCut,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                },
                                                modifier = Modifier.testTag("toggle_trim_${item.id}")
                                            )
                                        }
                                    }

                                    if (showTrimControls) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = trimStartText,
                                                onValueChange = { trimStartText = it },
                                                label = { Text("Inicio (mm:ss)") },
                                                placeholder = { Text("00:00") },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("trim_start_${item.id}")
                                            )
                                            OutlinedTextField(
                                                value = trimEndText,
                                                onValueChange = { trimEndText = it },
                                                label = { Text("Fin (mm:ss)") },
                                                placeholder = { Text("01:30") },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("trim_end_${item.id}")
                                            )
                                        }
                                    }

                                    if (audioVariants.size > 1 && selectedContainer == DownloadContainer.MP4) {
                                        Text(
                                            text = "Pista de audio:",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            audioVariants.forEach { aud ->
                                                FilterChip(
                                                    selected = selectedAudioTrack?.url == aud.url,
                                                    onClick = { selectedAudioTrack = aud },
                                                    label = { Text(aud.label, maxLines = 1) }
                                                )
                                            }
                                        }
                                    }

                                    if (probingUrl == item.url) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                            Text(
                                                text = "Analizando calidades, pistas de audio y subtítulos...",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    } else if (item.variants.isNotEmpty()) {
                                        val videoVariants = remember(item.variants) {
                                            item.variants.filterNot { it.isAudioOnly }
                                        }

                                        HorizontalDivider()

                                        if (videoVariants.isNotEmpty() && selectedContainer == DownloadContainer.MP4) {
                                            Text(
                                                text = "Descargar video (${selectedContainer.extension.uppercase()}):",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                videoVariants.forEach { variant ->
                                                    AssistChip(
                                                        onClick = {
                                                            onDownloadCandidate(
                                                                item,
                                                                variant,
                                                                selectedContainer,
                                                                selectedAudioTrack,
                                                                parsedStartMs,
                                                                parsedEndMs
                                                            )
                                                            onDismiss()
                                                        },
                                                        label = {
                                                            Text(
                                                                text = variant.label,
                                                                fontWeight = FontWeight.Medium,
                                                                maxLines = 1
                                                            )
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                imageVector = Icons.Default.Videocam,
                                                                contentDescription = null,
                                                                tint = MaterialTheme.colorScheme.primary,
                                                                modifier = Modifier.size(16.dp)
                                                            )
                                                        },
                                                        colors = AssistChipDefaults.assistChipColors(
                                                            containerColor = MaterialTheme.colorScheme.surface
                                                        )
                                                    )
                                                }
                                            }
                                        }

                                        if (audioVariants.isNotEmpty() || selectedContainer == DownloadContainer.M4A) {
                                            Text(
                                                text = "Solo música / audio (M4A):",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.secondary
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                val audioChoices = if (audioVariants.isNotEmpty()) audioVariants else listOfNotNull(videoVariants.firstOrNull())
                                                audioChoices.forEach { variant ->
                                                    AssistChip(
                                                        onClick = {
                                                            onDownloadCandidate(
                                                                item,
                                                                variant,
                                                                DownloadContainer.M4A,
                                                                if (variant.isAudioOnly) variant else selectedAudioTrack,
                                                                parsedStartMs,
                                                                parsedEndMs
                                                            )
                                                            onDismiss()
                                                        },
                                                        label = {
                                                            Text(
                                                                text = if (variant.isAudioOnly) variant.label else "Extraer audio M4A",
                                                                fontWeight = FontWeight.Medium,
                                                                maxLines = 1
                                                            )
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                imageVector = Icons.Default.Audiotrack,
                                                                contentDescription = null,
                                                                tint = MaterialTheme.colorScheme.secondary,
                                                                modifier = Modifier.size(16.dp)
                                                            )
                                                        },
                                                        colors = AssistChipDefaults.assistChipColors(
                                                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        Button(
                                            onClick = {
                                                onDownloadCandidate(
                                                    item,
                                                    null,
                                                    selectedContainer,
                                                    null,
                                                    parsedStartMs,
                                                    parsedEndMs
                                                )
                                                onDismiss()
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .testTag("download_media_${item.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Download,
                                                contentDescription = "Descargar multimedia",
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = if (selectedContainer == DownloadContainer.M4A) "Descargar audio M4A" else "Descargar ahora",
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }

                                    if (item.subtitles.isNotEmpty()) {
                                        HorizontalDivider()
                                        Text(
                                            text = "Subtítulos (VTT / SRT):",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            item.subtitles.take(8).forEach { sub ->
                                                AssistChip(
                                                    onClick = {
                                                        onDownloadSubtitle(item, sub)
                                                        onDismiss()
                                                    },
                                                    label = { Text(sub.label, maxLines = 1) },
                                                    leadingIcon = {
                                                        Icon(
                                                            imageVector = Icons.Default.Subtitles,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShieldConsoleSheet(
    currentHost: String?,
    isDomainPaused: Boolean,
    isIncognito: Boolean,
    activeBackend: AdBlockBackendKind = AdBlockBackendKind.KOTLIN_FALLBACK,
    blockingStrength: BlockingStrengthMode = BlockingStrengthMode.EASY,
    tabStats: TabShieldStats,
    logs: List<BlockedRequestLogEntry>,
    onToggleDomainPause: () -> Unit,
    onSelectBlockingStrength: (BlockingStrengthMode) -> Unit = {},
    onClearLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedCategory by remember { mutableStateOf<BlockCategory?>(null) }
    var sortByCause by remember { mutableStateOf(false) }
    val filteredLogs = remember(logs, selectedCategory, sortByCause) {
        val base = if (selectedCategory == null) logs else logs.filter { it.category == selectedCategory }
        if (sortByCause) {
            base.sortedWith(compareBy<BlockedRequestLogEntry> { it.category.ordinal }.thenBy { it.matchedRule })
        } else {
            base
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = if (isDomainPaused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Escudo D1dm",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = buildString {
                            append(currentHost ?: "Navegación")
                            if (isIncognito) append(" • Sesión privada")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                            "adblock-rust"
                        } else {
                            "Kotlin"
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
                if (logs.isNotEmpty()) {
                    TextButton(
                        onClick = onClearLogs,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("shield_clear_logs_button")
                    ) {
                        Text("Limpiar")
                    }
                }
            }

            if (!currentHost.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (isDomainPaused) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isDomainPaused) "Escudo pausado en este sitio" else "Escudo activo en este sitio",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (isDomainPaused) {
                                    "Se permiten anuncios, pop-ups y scripts en $currentHost"
                                } else {
                                    "Bloqueo de red, scriptlets, YouTube y pop-ups activos"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = !isDomainPaused,
                            onCheckedChange = { onToggleDomainPause() },
                            modifier = Modifier.testTag("shield_domain_pause_switch")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShieldMetricCard(
                    label = "Anuncios",
                    count = tabStats.blockedAds,
                    modifier = Modifier.weight(1f)
                )
                ShieldMetricCard(
                    label = "Pop-ups",
                    count = tabStats.blockedPopups,
                    modifier = Modifier.weight(1f)
                )
                ShieldMetricCard(
                    label = "Rastreo URL",
                    count = tabStats.strippedParams,
                    modifier = Modifier.weight(1f)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                BlockingStrengthMode.entries.forEach { mode ->
                    FilterChip(
                        selected = blockingStrength == mode,
                        onClick = { onSelectBlockingStrength(mode) },
                        label = { Text(mode.displayName) },
                        modifier = Modifier.testTag("shield_strength_${mode.id}")
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text("Todos (${logs.size})") }
                )
                FilterChip(
                    selected = sortByCause,
                    onClick = { sortByCause = !sortByCause },
                    label = { Text("Ordenar por causa") },
                    modifier = Modifier.testTag("shield_sort_by_cause_chip")
                )
                BlockCategory.entries.forEach { cat ->
                    val count = logs.count { it.category == cat }
                    if (count > 0) {
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                            label = { Text("${cat.label} ($count)") }
                        )
                    }
                }
            }

            if (filteredLogs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isDomainPaused) {
                            "Escudo pausado en este dominio."
                        } else {
                            "Sin peticiones bloqueadas en esta pestaña todavía."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .testTag("shield_console_list")
                ) {
                    items(filteredLogs, key = { it.id }) { entry ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${entry.category.label} • ${entry.resourceType.label}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = entry.matchedRule,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = entry.requestUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShieldMetricCard(
    label: String,
    count: Int,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun parseMmSsToMs(input: String): Long? {
    val clean = input.trim()
    if (clean.isBlank()) return null
    val parts = clean.split(':')
    return when (parts.size) {
        1 -> parts[0].toLongOrNull()?.takeIf { it >= 0L }?.times(1000L)
        2 -> {
            val min = parts[0].toLongOrNull() ?: return null
            val sec = parts[1].toLongOrNull() ?: return null
            if (min < 0L || sec < 0L) null else (min * 60L + sec) * 1000L
        }
        3 -> {
            val hrs = parts[0].toLongOrNull() ?: return null
            val min = parts[1].toLongOrNull() ?: return null
            val sec = parts[2].toLongOrNull() ?: return null
            if (hrs < 0L || min < 0L || sec < 0L) null else (hrs * 3600L + min * 60L + sec) * 1000L
        }
        else -> null
    }
}

