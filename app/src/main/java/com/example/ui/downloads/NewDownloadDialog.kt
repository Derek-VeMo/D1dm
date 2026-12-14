package com.example.ui.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private enum class SchedulePreset(val label: String, val delayMinutes: Long) {
    NOW("Inmediata", 0L),
    PLUS_5("En 5 min", 5L),
    PLUS_15("En 15 min", 15L),
    PLUS_60("En 1 hora", 60L),
    PLUS_180("En 3 horas", 180L)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewDownloadDialog(
    initialUrl: String = "",
    initialFileName: String = "",
    defaultConnections: Int = 8,
    defaultWifiOnly: Boolean = false,
    defaultSpeedLimitKBps: Int = 0,
    onDismiss: () -> Unit,
    onConfirm: (
        url: String,
        fileName: String,
        connections: Int,
        wifiOnly: Boolean,
        scheduledAtMillis: Long?,
        speedLimitKBps: Int
    ) -> Unit
) {
    var url by remember { mutableStateOf(initialUrl) }
    var fileName by remember { mutableStateOf(initialFileName) }
    var connections by remember { mutableFloatStateOf(defaultConnections.coerceIn(1, 16).toFloat()) }
    var wifiOnly by remember { mutableStateOf(defaultWifiOnly) }
    var speedLimit by remember { mutableIntStateOf(defaultSpeedLimitKBps) }
    var schedulePreset by remember { mutableStateOf(SchedulePreset.NOW) }

    val speedOptions = listOf(0, 256, 512, 1024, 2048, 5120)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Nueva descarga",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("URL de archivo, stream o YouTube") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download_url_input")
                )

                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("Nombre (opcional)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download_filename_input")
                )

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Conexiones simultáneas",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "${connections.roundToInt()} / 16",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = connections,
                        onValueChange = { connections = it },
                        valueRange = 1f..16f,
                        steps = 14,
                        modifier = Modifier.testTag("download_connections_slider")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Solo Wi-Fi", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Pausa en datos móviles",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = wifiOnly,
                        onCheckedChange = { wifiOnly = it },
                        modifier = Modifier.testTag("download_wifi_switch")
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Límite de velocidad", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        speedOptions.forEach { kbps ->
                            val label = when {
                                kbps == 0 -> "Sin límite"
                                kbps >= 1024 -> "${kbps / 1024} MB/s"
                                else -> "$kbps KB/s"
                            }
                            FilterChip(
                                selected = speedLimit == kbps,
                                onClick = { speedLimit = kbps },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Programación", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SchedulePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = schedulePreset == preset,
                                onClick = { schedulePreset = preset },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val scheduledMillis = if (schedulePreset.delayMinutes > 0L) {
                        System.currentTimeMillis() + schedulePreset.delayMinutes * 60_000L
                    } else null
                    onConfirm(
                        url.trim(),
                        fileName.trim(),
                        connections.roundToInt(),
                        wifiOnly,
                        scheduledMillis,
                        speedLimit
                    )
                },
                enabled = url.isNotBlank(),
                modifier = Modifier.testTag("confirm_download_button")
            ) {
                Text(if (schedulePreset == SchedulePreset.NOW) "Descargar" else "Programar")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_download_dialog_button")
            ) {
                Text("Cancelar")
            }
        }
    )
}
