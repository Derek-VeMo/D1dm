package com.example.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Lock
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.domain.model.AdBlockBackendKind
import com.example.domain.model.AppUpdateState
import com.example.domain.model.BlockingStrengthMode
import com.example.domain.model.OmnibarPosition
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import com.example.ui.components.Formatters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateToPasswords: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val updateStateFlow = viewModel.updateState
    val updateState = if (updateStateFlow != null) {
        updateStateFlow.collectAsStateWithLifecycle().value
    } else {
        AppUpdateState.Idle
    }
    val cleanupReportFlow = viewModel.cleanupReport
    val cleanupReport = if (cleanupReportFlow != null) {
        cleanupReportFlow.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val isCleaningStorage by viewModel.isCleaningStorage.collectAsStateWithLifecycle()
    val filterListsState by viewModel.filterListsState.collectAsStateWithLifecycle()
    val isUpdatingFilterLists by viewModel.isUpdatingFilterLists.collectAsStateWithLifecycle()
    val engineRuleStats by viewModel.engineRuleStats.collectAsStateWithLifecycle()
    val activeBackend by viewModel.activeAdBlockBackend.collectAsStateWithLifecycle()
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
                            text = if (updateState.signatureConflict) {
                                "Paquete ${updateState.info.displayVersion} descargado con firma distinta a la instalada."
                            } else {
                                "Paquete ${updateState.info.displayVersion} descargado y listo."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (updateState.signatureConflict) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.secondary
                            }
                        )
                        Button(
                            onClick = viewModel::showUpdateDialog,
                            modifier = Modifier.testTag("settings_install_ready_button")
                        ) {
                            Text(
                                when {
                                    updateState.signatureConflict -> "Resolver conflicto e instalar"
                                    updateState.needsInstallPermission -> "Permitir e instalar"
                                    else -> "Instalar ahora"
                                }
                            )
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

                HorizontalDivider()

                var showTokenConfig by remember { mutableStateOf(settings.githubToken.isNotBlank()) }
                var tokenInput by remember(settings.githubToken) { mutableStateOf(settings.githubToken) }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Repositorio: ${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Si es Público no requiere token. Si es Privado configura un token.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                    TextButton(onClick = { showTokenConfig = !showTokenConfig }) {
                        Text(if (showTokenConfig) "Ocultar" else "Token")
                    }
                }

                if (showTokenConfig) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            placeholder = { Text("ghp_xxxxxxxxxxxx...") },
                            label = { Text("GitHub Token (Repositorios Privados)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    viewModel.setGithubToken(tokenInput)
                                    viewModel.checkForUpdatesManual()
                                },
                                enabled = tokenInput != settings.githubToken
                            ) {
                                Text("Guardar y comprobar")
                            }
                            if (settings.githubToken.isNotBlank()) {
                                OutlinedButton(onClick = {
                                    tokenInput = ""
                                    viewModel.setGithubToken("")
                                }) {
                                    Text("Quitar token")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Gestor de Contraseñas
        item {
            SettingsGroupCard(title = "Gestor de Contraseñas", icon = Icons.Default.Lock) {
                Text(
                    text = "Guarda contraseñas y credenciales de forma local y segura, sin depender del gestor de Google.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onNavigateToPasswords,
                    modifier = Modifier.testTag("settings_open_passwords_button")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Abrir Gestor de Contraseñas")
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
                HorizontalDivider()
                Text(
                    text = "Posición de la barra de direcciones",
                    style = MaterialTheme.typography.bodyMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OmnibarPosition.entries.forEach { pos ->
                        FilterChip(
                            selected = settings.omnibarPosition == pos,
                            onClick = { viewModel.setOmnibarPosition(pos) },
                            label = { Text(pos.displayName) },
                            modifier = Modifier.testTag("omnibar_pos_chip_${pos.id}")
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
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Cookies de video en incógnito", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Permite reproducir previews y streams CDN en modo privado (se borran al cerrar la pestaña)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.incognitoAllowMediaThirdPartyCookies,
                        onCheckedChange = viewModel::setIncognitoAllowMediaThirdPartyCookies,
                        modifier = Modifier.testTag("settings_incognito_media_cookies_switch")
                    )
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Extractor JSON de video (HLS/DASH/MP4)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Detecta todas las calidades en reproductores modernos con blob/MSE",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoDetectJsonMedia,
                        onCheckedChange = viewModel::setAutoDetectJsonMedia,
                        modifier = Modifier.testTag("settings_json_media_switch")
                    )
                }
                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Intensidad de bloqueo", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = settings.blockingStrength.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BlockingStrengthMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.blockingStrength == mode,
                                onClick = { viewModel.setBlockingStrength(mode) },
                                label = { Text(mode.displayName) },
                                modifier = Modifier.testTag("blocking_strength_chip_${mode.id}")
                            )
                        }
                    }
                    if (settings.blockingStrength != BlockingStrengthMode.EASY) {
                        Text(
                            text = "El modo ${settings.blockingStrength.displayName} bloquea contenido de terceros más allá de las listas. " +
                                "Si una web deja de funcionar, vuelve a Fácil o desactiva el bloqueo para ese sitio.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                HorizontalDivider()

                var showCustomRules by remember { mutableStateOf(settings.customAdBlockRules.isNotBlank()) }
                var customRulesInput by remember(settings.customAdBlockRules) {
                    mutableStateOf(settings.customAdBlockRules)
                }
                var rulesReloadedNotice by remember { mutableStateOf(false) }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Reglas ABP/uBO locales", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Las listas de filtros permanecen en el dispositivo",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = { showCustomRules = !showCustomRules },
                        modifier = Modifier.testTag("settings_toggle_custom_rules_button")
                    ) {
                        Text(if (showCustomRules) "Ocultar" else "Editar")
                    }
                }

                if (showCustomRules) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = customRulesInput,
                            onValueChange = {
                                customRulesInput = it
                                rulesReloadedNotice = false
                            },
                            label = { Text("Reglas personalizadas (una por línea)") },
                            placeholder = { Text("||anuncio.ejemplo^\$third-party\n@@||sitio.confiable^") },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_custom_rules_input")
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    viewModel.saveAndReloadCustomRules(customRulesInput)
                                    rulesReloadedNotice = true
                                },
                                modifier = Modifier.testTag("settings_reload_rules_button")
                            ) {
                                Text("Guardar y recargar motor")
                            }
                            if (customRulesInput.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        customRulesInput = ""
                                        viewModel.saveAndReloadCustomRules("")
                                        rulesReloadedNotice = true
                                    },
                                    modifier = Modifier.testTag("settings_clear_rules_button")
                                ) {
                                    Text("Limpiar")
                                }
                            }
                        }
                        if (rulesReloadedNotice) {
                            Text(
                                text = "Motor de filtros recargado en caliente sin reiniciar.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }

                HorizontalDivider()

                var showFilterListsDialog by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showFilterListsDialog = true },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Listas de filtros y licencias", style = MaterialTheme.typography.bodyMedium)
                        val engineName = if (activeBackend == AdBlockBackendKind.NATIVE_RUST) {
                            "Nativo adblock-rust"
                        } else {
                            "Respaldo Kotlin"
                        }
                        Text(
                            text = "$engineName • ${engineRuleStats.networkRules} red • ${engineRuleStats.cosmeticRules} cosméticas • ${engineRuleStats.scriptletRules} scriptlets",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = { showFilterListsDialog = true },
                        modifier = Modifier.testTag("settings_toggle_filter_lists_button")
                    ) {
                        Text("Gestionar")
                    }
                }

                if (showFilterListsDialog) {
                    FilterListsAndLicensesDialog(
                        filterLists = filterListsState,
                        isUpdating = isUpdatingFilterLists,
                        engineRuleStats = engineRuleStats,
                        activeBackend = activeBackend,
                        onToggleList = { id, enabled -> viewModel.toggleFilterList(id, enabled) },
                        onUpdateNow = viewModel::updateFilterListsNow,
                        onDismiss = { showFilterListsDialog = false }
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

        // Almacenamiento y limpieza automática
        item {
            SettingsGroupCard(title = "Almacenamiento (Scoped Storage)", icon = Icons.Default.Folder) {
                Text(
                    text = "Los archivos completados se organizan automáticamente sin duplicados internos en:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "• Películas/D1dm (Videos)\n• Música/D1dm (Audio)\n• Imágenes/D1dm (Imágenes)\n• Descargas/D1dm/ (Documentos, Comprimidos y Otros)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )

                HorizontalDivider()

                Text(
                    text = "Limpieza automática tras cada actualización: elimina instaladores APK antiguos, fragmentos temporales y archivos duplicados.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                cleanupReport?.let { report ->
                    val statusMsg = if (report.deletedFilesCount > 0) {
                        val freedLabel = Formatters.formatBytes(report.freedBytes)
                        val dupText = if (report.duplicatesRemovedCount > 0) {
                            " (${report.duplicatesRemovedCount} duplicados)"
                        } else ""
                        "Última limpieza: $freedLabel liberados • ${report.deletedFilesCount} archivos eliminados$dupText"
                    } else {
                        "Sin residuos ni archivos duplicados acumulados."
                    }
                    Text(
                        text = statusMsg,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                OutlinedButton(
                    onClick = viewModel::cleanStorageNow,
                    enabled = !isCleaningStorage,
                    modifier = Modifier.testTag("settings_clean_storage_button")
                ) {
                    if (isCleaningStorage) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Limpiando...")
                    } else {
                        Text("Limpiar residuos y duplicados")
                    }
                }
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
