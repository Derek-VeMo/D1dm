package com.example.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.domain.model.AppUpdateState
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val updateStateFlow = viewModel.updateState
    val updateState = if (updateStateFlow != null) {
        updateStateFlow.collectAsStateWithLifecycle().value
    } else {
        AppUpdateState.Idle
    }
    val speedOptions = listOf(0, 256, 512, 1024, 2048, 5120)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Ajustes",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        // Actualizaciones de la App
        item {
            SettingsGroupCard(title = "Actualizaciones de D1dm", icon = Icons.Default.SystemUpdate) {
                Text(
                    text = "Versión instalada: v${BuildConfig.VERSION_NAME} (Compilación #${BuildConfig.VERSION_CODE} • ${BuildConfig.BUILD_SHA})",
                    style = MaterialTheme.typography.bodyMedium
                )

                when (updateState) {
                    is AppUpdateState.Available -> {
                        Text(
                            text = "Nueva versión disponible: ${updateState.info.displayVersion}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Button(
                            onClick = { viewModel.startAppUpdate(updateState.info) },
                            modifier = Modifier.testTag("settings_update_now_button")
                        ) {
                            Text("Actualizar ahora (${updateState.info.displayVersion})")
                        }
                    }

                    is AppUpdateState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = "Comprobando actualizaciones en GitHub...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    is AppUpdateState.Downloading -> {
                        val pct = (updateState.progress * 100).toInt().coerceIn(0, 100)
                        Text(
                            text = "Descargando actualización ($pct%)...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    is AppUpdateState.ReadyToInstall -> {
                        Text(
                            text = "Paquete ${updateState.info.displayVersion} descargado y listo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Button(
                            onClick = viewModel::showUpdateDialog,
                            modifier = Modifier.testTag("settings_install_ready_button")
                        ) {
                            Text(if (updateState.needsInstallPermission) "Permitir e instalar" else "Instalar ahora")
                        }
                    }

                    is AppUpdateState.UpToDate -> {
                        Text(
                            text = "Ya tienes la versión más reciente.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        OutlinedButton(
                            onClick = viewModel::checkForUpdatesManual,
                            modifier = Modifier.testTag("settings_check_updates_button")
                        ) {
                            Text("Buscar actualizaciones")
                        }
                    }

                    is AppUpdateState.Error -> {
                        Text(
                            text = updateState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedButton(
                            onClick = viewModel::checkForUpdatesManual,
                            modifier = Modifier.testTag("settings_check_updates_button")
                        ) {
                            Text("Reintentar comprobación")
                        }
                    }

                    else -> {
                        OutlinedButton(
                            onClick = viewModel::checkForUpdatesManual,
                            modifier = Modifier.testTag("settings_check_updates_button")
                        ) {
                            Text("Buscar actualizaciones")
                        }
                    }
                }
            }
        }

        // Apariencia
        item {
            SettingsGroupCard(title = "Apariencia", icon = Icons.Default.Palette) {
                Text(
                    text = "Tema de D1dm (Dorado y Turquesa)",
                    style = MaterialTheme.typography.bodyMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            label = { Text(mode.displayName) },
                            modifier = Modifier.testTag("theme_chip_${mode.id}")
                        )
                    }
                }
            }
        }

        // Buscador
        item {
            SettingsGroupCard(title = "Buscador predeterminado", icon = Icons.Default.Search) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SearchEngineOption.entries.forEach { engine ->
                        FilterChip(
                            selected = settings.searchEngine == engine,
                            onClick = { viewModel.setSearchEngine(engine) },
                            label = { Text(engine.displayName) },
                            modifier = Modifier.testTag("search_engine_chip_${engine.id}")
                        )
                    }
                }
            }
        }

        // Privacidad y bloqueo
        item {
            SettingsGroupCard(title = "Privacidad y bloqueo", icon = Icons.Default.Shield) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bloqueador de anuncios y rastreadores", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Filtra dominios publicitarios y scripts de rastreo en red",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.adBlockEnabled,
                        onCheckedChange = viewModel::setAdBlockEnabled,
                        modifier = Modifier.testTag("settings_adblock_switch")
                    )
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bloquear ventanas emergentes (pop-ups)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Impide aperturas automáticas no solicitadas",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.blockPopups,
                        onCheckedChange = viewModel::setBlockPopups,
                        modifier = Modifier.testTag("settings_popups_switch")
                    )
                }
            }
        }

        // Motor de descargas
        item {
            SettingsGroupCard(title = "Motor de descargas", icon = Icons.Default.Speed) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Conexiones máximas por archivo", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${settings.maxConnections}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.maxConnections.toFloat(),
                        onValueChange = { viewModel.setMaxConnections(it.roundToInt()) },
                        valueRange = 1f..16f,
                        steps = 14,
                        modifier = Modifier.testTag("settings_connections_slider")
                    )
                }

                HorizontalDivider()

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Descargas simultáneas en cola", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${settings.maxConcurrentDownloads}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Slider(
                        value = settings.maxConcurrentDownloads.toFloat(),
                        onValueChange = { viewModel.setMaxConcurrentDownloads(it.roundToInt()) },
                        valueRange = 1f..4f,
                        steps = 2,
                        modifier = Modifier.testTag("settings_concurrent_slider")
                    )
                }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Límite global de velocidad", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        speedOptions.forEach { kbps ->
                            val label = when {
                                kbps == 0 -> "Sin límite"
                                kbps >= 1024 -> "${kbps / 1024} MB/s"
                                else -> "$kbps KB/s"
                            }
                            FilterChip(
                                selected = settings.speedLimitKBps == kbps,
                                onClick = { viewModel.setSpeedLimitKBps(kbps) },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Solo Wi-Fi por defecto", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Evita consumo de datos móviles al encolar",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.wifiOnlyDefault,
                        onCheckedChange = viewModel::setWifiOnlyDefault,
                        modifier = Modifier.testTag("settings_wifi_switch")
                    )
                }
            }
        }

        // Almacenamiento
        item {
            SettingsGroupCard(title = "Almacenamiento (Scoped Storage)", icon = Icons.Default.Folder) {
                Text(
                    text = "Los archivos completados se organizan automáticamente por tipo en:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Descargas/D1dm/\n  • Video\n  • Audio\n  • Imágenes\n  • Documentos\n  • Comprimidos\n  • Otros",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
            }
            content()
        }
    }
}
