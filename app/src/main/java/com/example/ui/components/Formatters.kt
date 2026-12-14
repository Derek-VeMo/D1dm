package com.example.ui.components

import com.example.domain.model.DownloadType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatters {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Desconocido"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.getDefault(), "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.getDefault(), "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.getDefault(), "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatScheduleTime(millis: Long): String {
        val fmt = SimpleDateFormat("HH:mm · dd MMM", Locale.getDefault())
        return fmt.format(Date(millis))
    }

    fun folderHint(type: DownloadType): String = when (type) {
        DownloadType.VIDEO -> "Películas/D1dm"
        DownloadType.AUDIO -> "Música/D1dm"
        DownloadType.IMAGE -> "Imágenes/D1dm"
        else -> "Descargas/D1dm/${type.folderName}"
    }
}
