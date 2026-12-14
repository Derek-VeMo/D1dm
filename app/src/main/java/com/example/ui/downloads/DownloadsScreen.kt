package com.example.ui.downloads

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.storage.FileTypeClassifier
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import com.example.domain.model.DownloadType
import com.example.domain.model.StreamFormat
import com.example.ui.browser.MediaDetectorSheet
import com.example.ui.components.Formatters

@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var hasNotifPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
    }

    var activePlayerTask by remember { mutableStateOf<DownloadTask?>(null) }

    val openExternally: (DownloadTask) -> Unit = { task ->
        val uri = task.outputUri
        if (uri != null) {
            runCatching {
                context.startActivity(
                    viewModel.storageManager.buildOpenIntent(uri, task.mimeType, task.fileName)
                )
            }.onFailure {
                Toast.makeText(
                    context,
                    "No se encontró una app externa para abrir ${task.fileName}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Descargas",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    val activeCount = state.downloads.count { it.status.isActive }
                    val totalSpeed = state.downloads.filter { it.status == DownloadStatus.DOWNLOADING }
                        .sumOf { it.speedBytesPerSec }
                    Text(
                        text = if (activeCount > 0) {
                            "$activeCount activas • ${Formatters.formatSpeed(totalSpeed)}"
                        } else {
                            "${state.downloads.size} elementos en historial"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (state.downloads.any { it.status.isTerminal || it.status == DownloadStatus.FAILED }) {
                    TextButton(
                        onClick = viewModel::clearFinished,
                        modifier = Modifier.testTag("clear_finished_downloads_button")
                    ) {
                        Text("Limpiar")
                    }
                }
            }

            if (state.isExtractingYouTube) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Obteniendo calidades de video y audio de YouTube...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            state.youtubeErrorMessage?.let { ytErr ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = ytErr,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::dismissYouTubePrompt) {
                            Text("Cerrar")
                        }
                    }
                }
            }

            if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.NotificationsActive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Activa notificaciones para ver progreso en segundo plano.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                        ) {
                            Text("Activar")
                        }
                    }
                }
            }

            // Filter Chips
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(DownloadFilter.entries) { filter ->
                    FilterChip(
                        selected = state.selectedFilter == filter,
                        onClick = { viewModel.setFilter(filter) },
                        label = { Text(filter.label) },
                        modifier = Modifier.testTag("filter_chip_${filter.name.lowercase()}")
                    )
                }
            }

            val itemsList = state.filteredDownloads
            if (itemsList.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DownloadDone,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                        )
                        Text(
                            text = "Sin descargas aquí",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Toca + para añadir una URL o detecta video y audio desde el navegador.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(itemsList, key = { it.id }) { task ->
                        DownloadItemCard(
                            task = task,
                            onPause = { viewModel.pauseDownload(task.id) },
                            onResume = { viewModel.resumeDownload(task.id) },
                            onOpen = {
                                if (task.outputUri == null) return@DownloadItemCard
                                if (task.downloadType == DownloadType.VIDEO || task.downloadType == DownloadType.AUDIO) {
                                    activePlayerTask = task
                                } else {
                                    openExternally(task)
                                }
                            },
                            onShare = {
                                val uri = task.outputUri ?: return@DownloadItemCard
                                val safeMime = FileTypeClassifier.normalizeMimeType(task.mimeType, task.fileName)
                                runCatching {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = safeMime
                                        putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Compartir ${task.fileName}"))
                                }.onFailure {
                                    Toast.makeText(context, "No se pudo compartir el archivo", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDelete = { viewModel.deleteDownload(task.id) }
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = viewModel::openNewDownloadDialog,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("add_download_fab")
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = "Nueva descarga"
            )
        }
    }

    if (state.showNewDownloadDialog) {
        NewDownloadDialog(
            defaultConnections = state.settings.maxConnections,
            defaultWifiOnly = state.settings.wifiOnlyDefault,
            defaultSpeedLimitKBps = state.settings.speedLimitKBps,
            onDismiss = viewModel::closeNewDownloadDialog,
            onConfirm = { url, fileName, connections, wifiOnly, scheduledAt, speedLimit ->
                viewModel.startNewDownload(
                    url = url,
                    fileName = fileName,
                    connections = connections,
                    wifiOnly = wifiOnly,
                    scheduledAtMillis = scheduledAt,
                    speedLimitKBps = speedLimit
                )
            }
        )
    }

    state.youtubeCandidatePrompt?.let { ytCandidate ->
        MediaDetectorSheet(
            candidates = listOf(ytCandidate),
            probingUrl = null,
            onProbeCandidate = {},
            onDownloadCandidate = { candidate, variant ->
                viewModel.enqueueYouTubeVariant(candidate, variant)
            },
            onClearAll = viewModel::dismissYouTubePrompt,
            onClearShortOrGifs = {},
            onDismiss = viewModel::dismissYouTubePrompt
        )
    }

    activePlayerTask?.let { playerTask ->
        MediaPlayerDialog(
            task = playerTask,
            onDismiss = { activePlayerTask = null },
            onOpenExternal = {
                activePlayerTask = null
                openExternally(playerTask)
            }
        )
    }
}

@Composable
private fun DownloadItemCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val typeIcon = when (task.downloadType) {
        DownloadType.VIDEO -> Icons.Default.Videocam
        DownloadType.AUDIO -> Icons.Default.Audiotrack
        DownloadType.IMAGE -> Icons.Default.Image
        DownloadType.DOCUMENT -> Icons.Default.Description
        DownloadType.ARCHIVE -> Icons.Default.FolderZip
        DownloadType.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                if (task.status == DownloadStatus.COMPLETED) {
                    onOpen()
                } else if (task.status.isActive) {
                    onPause()
                } else if (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.FAILED) {
                    onResume()
                }
            }
            .testTag("download_card_${task.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = typeIcon,
                            contentDescription = task.downloadType.displayLabel,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = Formatters.folderHint(task.downloadType),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Action buttons
                when (task.status) {
                    DownloadStatus.PROBE,
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.MERGING,
                    DownloadStatus.QUEUED,
                    DownloadStatus.SCHEDULED -> {
                        IconButton(
                            onClick = onPause,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("pause_download_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Pause,
                                contentDescription = "Pausar descarga",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }

                    DownloadStatus.PAUSED -> {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("resume_download_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Reanudar descarga",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    DownloadStatus.FAILED -> {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("retry_download_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Reintentar descarga",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    DownloadStatus.COMPLETED -> {
                        if (task.outputUri != null) {
                            IconButton(
                                onClick = onShare,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("share_download_${task.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Compartir archivo",
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                            }
                            IconButton(
                                onClick = onOpen,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("open_download_${task.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = "Abrir archivo",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    DownloadStatus.CANCELLED -> Unit
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("delete_download_${task.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Eliminar descarga"
                    )
                }
            }

            // Progress Bar & 1DM Segmented Chunk Bar
            if (task.status != DownloadStatus.COMPLETED) {
                if (task.status == DownloadStatus.DOWNLOADING) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { task.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            val totalSegments = task.connectionsCount.coerceIn(2, 16)
                            val filledSegments = (task.progress * totalSegments).toInt().coerceIn(0, totalSegments)
                            for (i in 0 until totalSegments) {
                                val chunkColor = when {
                                    i < filledSegments -> MaterialTheme.colorScheme.primary
                                    i == filledSegments -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(4.dp)
                                        .background(chunkColor, RoundedCornerShape(1.dp))
                                )
                            }
                        }
                    }
                } else if (task.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { task.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp),
                        color = if (task.status == DownloadStatus.MERGING) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                } else if (task.status.isActive) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            // Telemetry & Metadata Pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val statusLabel = when (task.status) {
                    DownloadStatus.QUEUED -> "En cola"
                    DownloadStatus.SCHEDULED -> "Programada"
                    DownloadStatus.PROBE -> "Analizando..."
                    DownloadStatus.DOWNLOADING -> Formatters.formatSpeed(task.speedBytesPerSec)
                    DownloadStatus.MERGING -> "Uniendo a MP4..."
                    DownloadStatus.PAUSED -> "Pausada"
                    DownloadStatus.COMPLETED -> "Completada"
                    DownloadStatus.FAILED -> task.errorMessage ?: "Error"
                    DownloadStatus.CANCELLED -> "Cancelada"
                }

                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (task.status) {
                        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                        DownloadStatus.MERGING, DownloadStatus.SCHEDULED -> MaterialTheme.colorScheme.secondary
                        DownloadStatus.COMPLETED, DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (task.wifiOnly) {
                        Icon(
                            imageVector = Icons.Default.Wifi,
                            contentDescription = "Solo Wi-Fi",
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (task.status == DownloadStatus.SCHEDULED && task.scheduledAtMillis != null) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = "Programada",
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = Formatters.formatScheduleTime(task.scheduledAtMillis),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }

                    val techBadge = when (task.streamFormat) {
                        StreamFormat.HLS -> "HLS"
                        StreamFormat.DASH -> "DASH"
                        StreamFormat.DUAL_MP4 -> "HD+Audio"
                        StreamFormat.DIRECT -> "${task.connectionsCount} con."
                    }
                    Text(
                        text = techBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )

                    val sizeText = if (task.totalBytes > 0L) {
                        "${Formatters.formatBytes(task.downloadedBytes)} / ${Formatters.formatBytes(task.totalBytes)}"
                    } else {
                        Formatters.formatBytes(task.downloadedBytes)
                    }
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
