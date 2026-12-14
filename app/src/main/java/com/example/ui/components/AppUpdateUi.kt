package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.domain.model.AppUpdateInfo
import com.example.domain.model.AppUpdateState

@Composable
fun AppUpdateBanner(
    updateState: AppUpdateState,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bannerInfo: Pair<String, String>? = when (updateState) {
        is AppUpdateState.Available -> if (!updateState.showDialog) {
            "Nueva versión ${updateState.info.displayVersion} disponible" to "Actualizar"
        } else null
        is AppUpdateState.Downloading -> {
            val pct = (updateState.progress * 100).toInt().coerceIn(0, 100)
            "Descargando ${updateState.info.displayVersion}... $pct%" to "Ver"
        }
        is AppUpdateState.ReadyToInstall -> {
            val label = when {
                updateState.signatureConflict -> "Resolver"
                updateState.needsInstallPermission -> "Permitir"
                else -> "Instalar"
            }
            val text = if (updateState.signatureConflict) {
                "Conflicto de firma (${updateState.info.displayVersion})"
            } else {
                "Actualización lista (${updateState.info.displayVersion})"
            }
            text to label
        }
        else -> null
    }

    AnimatedVisibility(
        visible = bannerInfo != null,
        enter = expandVertically(),
        exit = shrinkVertically(),
        modifier = modifier
    ) {
        bannerInfo?.let { (message, buttonText) ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = onActionClick,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("update_banner_button")
                    ) {
                        Text(buttonText, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
fun AppUpdateDialog(
    updateState: AppUpdateState,
    onStartDownload: (AppUpdateInfo) -> Unit,
    onInstallNow: (String) -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onExportApkToDownloads: () -> Unit = {},
    onOpenAppInfoSettings: () -> Unit = {},
    onDismiss: () -> Unit
) {
    when (updateState) {
        is AppUpdateState.Available -> {
            if (!updateState.showDialog) return
            val info = updateState.info
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = {
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(32.dp)
                    )
                },
                title = {
                    Text(
                        text = "Actualización disponible",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Nueva versión: ${info.displayVersion}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "Instalada actualmente: v${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_SHA})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }

                        if (info.commitMessage.isNotBlank()) {
                            Text(
                                text = "Novedades:",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = info.commitMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            text = "Pulsa \"Actualizar ahora\" para descargar e instalar automáticamente sin salir de D1dm.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onStartDownload(info) },
                        modifier = Modifier.testTag("update_now_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Actualizar ahora")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("update_later_button")
                    ) {
                        Text("Más tarde")
                    }
                }
            )
        }

        is AppUpdateState.Downloading -> {
            AlertDialog(
                onDismissRequest = {},
                icon = {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp)
                    )
                },
                title = {
                    Text(
                        text = "Descargando actualización",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "D1dm ${updateState.info.displayVersion}",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (updateState.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { updateState.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp),
                                color = MaterialTheme.colorScheme.primary
                            )
                            val pct = (updateState.progress * 100).toInt().coerceIn(0, 100)
                            Text(
                                text = "$pct% • ${Formatters.formatBytes(updateState.downloadedBytes)} / ${Formatters.formatBytes(updateState.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = Formatters.formatBytes(updateState.downloadedBytes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {}
            )
        }

        is AppUpdateState.ReadyToInstall -> {
            if (!updateState.showDialog) return
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = {
                    Icon(
                        imageVector = if (updateState.signatureConflict || updateState.needsInstallPermission) {
                            Icons.Default.Security
                        } else {
                            Icons.Default.InstallMobile
                        },
                        contentDescription = null,
                        tint = if (updateState.signatureConflict) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.secondary
                        },
                        modifier = Modifier.size(32.dp)
                    )
                },
                title = {
                    Text(
                        text = when {
                            updateState.signatureConflict -> "Actualización con firma distinta"
                            updateState.needsInstallPermission -> "Permiso de instalación"
                            else -> "Actualización lista"
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    if (updateState.signatureConflict) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "La versión instalada en tu teléfono tiene una firma diferente a la nueva compilación ${updateState.info.displayVersion}, por eso Android bloquea instalar encima.\n\n1. Guarda este APK en Descargas.\n2. Desinstala la versión anterior de D1dm.\n3. Abre el APK guardado para instalarlo; desde ahora todas las futuras compilaciones compartirán la misma firma.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            updateState.savedToDownloadsLabel?.let { savedPath ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "APK guardado en: $savedPath",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = if (updateState.needsInstallPermission) {
                                "Activa \"Permitir desde esta fuente\" para que D1dm pueda instalar ${updateState.info.displayVersion} automáticamente."
                            } else {
                                "El paquete ${updateState.info.displayVersion} está descargado y listo para instalarse."
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                },
                confirmButton = {
                    when {
                        updateState.signatureConflict && updateState.savedToDownloadsLabel == null -> {
                            Button(
                                onClick = onExportApkToDownloads,
                                modifier = Modifier.testTag("export_update_apk_button")
                            ) {
                                Text("Guardar APK en Descargas")
                            }
                        }
                        updateState.signatureConflict -> {
                            Button(
                                onClick = onOpenAppInfoSettings,
                                modifier = Modifier.testTag("open_app_info_uninstall_button")
                            ) {
                                Text("Desinstalar versión anterior")
                            }
                        }
                        else -> {
                            Button(
                                onClick = {
                                    if (updateState.needsInstallPermission) {
                                        onOpenPermissionSettings()
                                    } else {
                                        onInstallNow(updateState.apkFilePath)
                                    }
                                },
                                modifier = Modifier.testTag("install_update_button")
                            ) {
                                Text(
                                    if (updateState.needsInstallPermission) {
                                        "Permitir e instalar"
                                    } else {
                                        "Instalar ahora"
                                    }
                                )
                            }
                        }
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (updateState.signatureConflict && updateState.savedToDownloadsLabel == null) {
                            TextButton(onClick = onOpenAppInfoSettings) {
                                Text("Info de app")
                            }
                        }
                        TextButton(onClick = onDismiss) {
                            Text("Cerrar")
                        }
                    }
                }
            )
        }

        is AppUpdateState.Error -> {
            val info = updateState.info
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("No se pudo actualizar") },
                text = { Text(updateState.message) },
                confirmButton = {
                    if (info != null) {
                        Button(onClick = { onStartDownload(info) }) {
                            Text("Reintentar")
                        }
                    } else {
                        Button(onClick = onDismiss) {
                            Text("Aceptar")
                        }
                    }
                },
                dismissButton = {
                    if (info != null) {
                        TextButton(onClick = onDismiss) {
                            Text("Cerrar")
                        }
                    }
                }
            )
        }

        else -> Unit
    }
}
