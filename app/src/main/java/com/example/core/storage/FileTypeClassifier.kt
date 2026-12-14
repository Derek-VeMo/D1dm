package com.example.core.storage

import com.example.domain.model.DownloadType
import com.example.domain.model.StreamFormat
import java.net.URLDecoder
import java.util.Locale

object FileTypeClassifier {

    private val videoExtensions = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "flv", "3gp", "m4v", "ts", "m2ts"
    )
    private val audioExtensions = setOf(
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "weba"
    )
    private val imageExtensions = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "avif", "heic"
    )
    private val documentExtensions = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "epub", "md", "json", "vtt", "srt"
    )
    private val archiveExtensions = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk"
    )

    fun detectStreamFormat(url: String, mimeType: String? = null): StreamFormat {
        val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        return when {
            cleanUrl.endsWith(".m3u8") ||
                cleanUrl.contains(".m3u8/") ||
                mime.contains("mpegurl") ||
                mime.contains("vnd.apple.mpegurl") -> StreamFormat.HLS

            cleanUrl.endsWith(".mpd") ||
                cleanUrl.contains(".mpd/") ||
                mime.contains("dash+xml") -> StreamFormat.DASH

            else -> StreamFormat.DIRECT
        }
    }

    fun classify(fileName: String, mimeType: String?): DownloadType {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()

        return when {
            mime.startsWith("video/") || ext in videoExtensions -> DownloadType.VIDEO
            mime.startsWith("audio/") || ext in audioExtensions -> DownloadType.AUDIO
            mime.startsWith("image/") || ext in imageExtensions -> DownloadType.IMAGE
            ext in archiveExtensions || mime.contains("zip") || mime.contains("rar") ||
                mime.contains("7z") || mime.contains("android.package-archive") -> DownloadType.ARCHIVE
            mime.startsWith("text/") || mime.contains("pdf") || mime.contains("document") ||
                mime.contains("msword") || mime.contains("spreadsheet") ||
                ext in documentExtensions -> DownloadType.DOCUMENT
            else -> DownloadType.OTHER
        }
    }

    fun resolveFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        streamFormat: StreamFormat = StreamFormat.DIRECT
    ): String {
        val fromDisposition = parseContentDispositionFileName(contentDisposition)
        val fromUrl = extractFileNameFromUrl(url)
        var raw = (fromDisposition ?: fromUrl ?: "archivo_${System.currentTimeMillis()}").trim()

        raw = sanitizeFileName(raw)
        if (streamFormat != StreamFormat.DIRECT) {
            val base = raw.substringBeforeLast('.', raw)
                .ifBlank { "video_${System.currentTimeMillis()}" }
            return "$base.mp4"
        }

        if (!raw.contains('.') || raw.endsWith('.')) {
            val guessedExt = extensionFromMime(mimeType)
            if (guessedExt != null) {
                raw = raw.trimEnd('.') + "." + guessedExt
            }
        }
        return raw
    }

    fun parseContentDispositionFileName(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val utf8Match = Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8'')([^;\r\n]+)""")
            .find(header)?.groupValues?.getOrNull(1)
        if (!utf8Match.isNullOrBlank()) {
            return runCatching { URLDecoder.decode(utf8Match.trim('"', ' '), "UTF-8") }
                .getOrNull()
        }
        val plainMatch = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.getOrNull(1)
        return plainMatch?.trim('"', ' ')?.takeIf { it.isNotBlank() }
    }

    fun extractFileNameFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val segment = path.substringAfterLast('/', "")
        if (segment.isBlank()) return null
        return runCatching { URLDecoder.decode(segment, "UTF-8") }
            .getOrDefault(segment)
            .takeIf { it.isNotBlank() }
    }

    fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        return cleaned.ifBlank { "download_${System.currentTimeMillis()}" }
    }

    fun normalizeMimeType(mimeType: String?, fileName: String? = null): String {
        val base = mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() }

        if (base != null && base != "application/octet-stream" && base != "binary/octet-stream") {
            return base
        }
        return mimeFromFileName(fileName) ?: "application/octet-stream"
    }

    fun mimeFromFileName(fileName: String?): String? {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            ?: return null
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "avi" -> "video/x-msvideo"
            "ts", "m2ts" -> "video/mp2t"
            "m4a", "aac" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "weba" -> "audio/webm"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt" -> "text/plain"
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            else -> null
        }
    }

    fun extensionFromMime(mimeType: String?): String? {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when (clean) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/aac" -> "m4a"
            "audio/ogg" -> "ogg"
            "audio/webm" -> "weba"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/vnd.android.package-archive" -> "apk"
            "text/plain" -> "txt"
            "text/vtt" -> "vtt"
            "application/x-subrip" -> "srt"
            "text/html" -> "html"
            else -> null
        }
    }
}
