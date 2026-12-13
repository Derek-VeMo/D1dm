package com.example.core.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.domain.model.DownloadType
import java.io.File
import java.io.FileInputStream
import java.io.IOException

interface DownloadStorage {
    fun getTempPartFile(downloadId: Long): File
    fun getTempStreamDir(downloadId: Long): File
    fun cleanupTempFiles(downloadId: Long)
    fun saveCompletedFile(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        type: DownloadType
    ): String
}

/**
 * Manages temporary segmented files and final placement into Scoped Storage
 * under Downloads/D1dm/<TypeFolder> without requiring broad storage permissions.
 */
class ScopedStorageManager(private val context: Context) : DownloadStorage {

    override fun getTempPartFile(downloadId: Long): File {
        val dir = File(context.filesDir, "d1dm_parts")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "task_${downloadId}.part")
    }

    override fun getTempStreamDir(downloadId: Long): File {
        val dir = File(context.filesDir, "d1dm_streams/task_${downloadId}")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    override fun cleanupTempFiles(downloadId: Long) {
        getTempPartFile(downloadId).delete()
        getTempStreamDir(downloadId).deleteRecursively()
    }

    override fun saveCompletedFile(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        type: DownloadType
    ): String {
        if (!sourceFile.exists()) {
            throw IOException("El archivo temporal no existe: ${sourceFile.absolutePath}")
        }

        val safeMime = mimeType.ifBlank { "application/octet-stream" }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(sourceFile, fileName, safeMime, type)
        } else {
            saveLegacyAppScoped(sourceFile, fileName, type)
        }
    }

    private fun saveViaMediaStore(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        type: DownloadType
    ): String {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/D1dm/${type.folderName}"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return saveLegacyAppScoped(sourceFile, fileName, type)

        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: throw IOException("No se pudo abrir el flujo de salida en MediaStore")

            val publishValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, publishValues, null, null)
            sourceFile.delete()
            return uri.toString()
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun saveLegacyAppScoped(
        sourceFile: File,
        fileName: String,
        type: DownloadType
    ): String {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        val folder = File(baseDir, "D1dm/${type.folderName}")
        if (!folder.exists()) folder.mkdirs()

        var target = File(folder, fileName)
        var counter = 1
        val baseName = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        while (target.exists()) {
            val nextName = if (ext.isNotEmpty()) "${baseName}_($counter).$ext" else "${baseName}_($counter)"
            target = File(folder, nextName)
            counter++
        }

        FileInputStream(sourceFile).use { input ->
            target.outputStream().use { out ->
                input.copyTo(out, bufferSize = 64 * 1024)
            }
        }
        sourceFile.delete()

        return runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                target
            ).toString()
        }.getOrElse { Uri.fromFile(target).toString() }
    }

    fun buildOpenIntent(outputUriString: String, mimeType: String): Intent {
        val uri = Uri.parse(outputUriString)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
