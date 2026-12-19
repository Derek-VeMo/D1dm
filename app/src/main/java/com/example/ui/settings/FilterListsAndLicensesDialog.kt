package com.example.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.domain.model.AdBlockBackendKind
import com.example.engine.browser.EngineRuleStats
import com.example.engine.browser.FilterListId
import com.example.engine.browser.FilterListState
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterListsAndLicensesDialog(
    filterLists: List<FilterListState>,
    isUpdating: Boolean,
    engineRuleStats: EngineRuleStats,
    activeBackend: AdBlockBackendKind = AdBlockBackendKind.KOTLIN_FALLBACK,
    onToggleList: (FilterListId, Boolean) -> Unit,
    onUpdateNow: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Filtros y Licencias", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Listas de Filtros") }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Licencias y Avisos") }
                    )
                }

                if (selectedTab == 0) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = if (activeBackend == AdBlockBackendKind.NATIVE_RUST) {
                                    "Motor nativo adblock-rust activo"
                                } else {
                                    "Motor Kotlin activo (respaldo sin librería nativa)"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Reglas de red: ${engineRuleStats.networkRules} • Cosméticas: ${engineRuleStats.cosmeticRules} • Scriptlets: ${engineRuleStats.scriptletRules}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filterLists) { listState ->
                            ElevatedCard(
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = listState.id.title,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = MaterialTheme.shapes.extraSmall
                                            ) {
                                                Text(
                                                    text = listState.id.licenseName,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = listState.id.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        val meta = buildString {
                                            if (listState.ruleCount > 0) {
                                                append("${listState.ruleCount} reglas cargadas")
                                            } else {
                                                append("Sin caché en disco")
                                            }
                                            if (listState.lastUpdatedMs > 0L) {
                                                append(" • ${dateFmt.format(Date(listState.lastUpdatedMs))}")
                                            }
                                        }
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        listState.lastError?.let { err ->
                                            Text(
                                                text = "Error: $err",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }

                                    if (listState.isUpdating) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Switch(
                                            checked = listState.enabled,
                                            onCheckedChange = { checked ->
                                                onToggleList(listState.id, checked)
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Spacer(Modifier.height(4.dp))
                            Button(
                                onClick = onUpdateNow,
                                enabled = !isUpdating,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (isUpdating) "Actualizando listas..." else "Actualizar Todas las Listas Ahora")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            LicenseItemCard(
                                title = "EasyList & EasyPrivacy",
                                license = "GPL-3.0 / CC BY-SA 3.0",
                                description = "Filtros principales de bloqueo de publicidad y rastreadores web. Mantiene la privacidad y velocidad de navegación intactas."
                            )
                        }
                        item {
                            LicenseItemCard(
                                title = "Brave Shields & Adblock Lists",
                                license = "MPL-2.0",
                                description = "Listas de compatibilidad y protección contra rastreo multiplataforma derivadas del motor de código abierto Brave."
                            )
                        }
                        item {
                            LicenseItemCard(
                                title = "Peter Lowe's Ad & Tracking List",
                                license = "ISC",
                                description = "Lista compacta de servidores de publicidad y rastreadores en formato Hosts/ABP usada por navegadores móviles."
                            )
                        }
                        item {
                            LicenseItemCard(
                                title = "ABP Anti-Circumvention & uBlock Badware",
                                license = "GPL-3.0",
                                description = "Anuncios de circunvención que evaden bloqueadores (eyeo/ABP) y sitios con riesgo de adware/malware o robo de credenciales (uBlock Origin)."
                            )
                        }
                        item {
                            LicenseItemCard(
                                title = "Fanboy Annoyances & uBlock Origin Filters",
                                license = "GPL-3.0",
                                description = "Eliminación de elementos intrusivos, widgets sociales, avisos de cookies y desvíos molestos."
                            )
                        }
                        item {
                            LicenseItemCard(
                                title = "Android Jetpack & Material Design 3",
                                license = "Apache License 2.0",
                                description = "Componentes de interfaz de usuario, navegación y arquitectura de sistema con diseño fluido Material 3."
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cerrar")
            }
        }
    )
}

@Composable
private fun LicenseItemCard(
    title: String,
    license: String,
    description: String
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.extraSmall
                ) {
                    Text(
                        text = license,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
