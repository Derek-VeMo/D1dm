package com.example.engine.media

import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import java.net.URI

class DrmProtectedStreamException(message: String) : Exception(message)

data class HlsSegment(
    val index: Int,
    val url: String,
    val durationSec: Double,
    val initSegmentUrl: String? = null,
    val keyUrl: String? = null,
    val keyIvHex: String? = null,
    val discontinuityBefore: Boolean = false
)

data class HlsMediaPlaylist(
    val playlistUrl: String,
    val isLive: Boolean,
    val segments: List<HlsSegment>
)

sealed interface HlsParseResult {
    data class Master(
        val masterUrl: String,
        val variants: List<StreamVariant>,
        val subtitles: List<SubtitleTrack> = emptyList()
    ) : HlsParseResult

    data class Media(
        val playlist: HlsMediaPlaylist
    ) : HlsParseResult
}

object HlsParser {

    fun parse(manifestUrl: String, content: String): HlsParseResult {
        val lines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (lines.none { it.startsWith("#EXTM3U") }) {
            throw IllegalArgumentException("Manifiesto M3U8 inválido")
        }

        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF:") }
        return if (isMaster) {
            parseMasterPlaylist(manifestUrl, lines)
        } else {
            HlsParseResult.Media(parseMediaPlaylist(manifestUrl, lines))
        }
    }

    private fun parseMasterPlaylist(masterUrl: String, lines: List<String>): HlsParseResult.Master {
        val audioGroups = mutableMapOf<String, String>()
        val extraAudioVariants = mutableListOf<StreamVariant>()
        val subtitles = mutableListOf<SubtitleTrack>()
        for (line in lines) {
            if (line.startsWith("#EXT-X-MEDIA:")) {
                val attrs = parseAttributes(line.removePrefix("#EXT-X-MEDIA:"))
                val type = attrs["TYPE"]?.uppercase().orEmpty()
                val uri = attrs["URI"]
                if (type == "AUDIO" && !uri.isNullOrBlank()) {
                    val resolvedAudio = resolveUrl(masterUrl, uri)
                    val groupId = attrs["GROUP-ID"]
                    if (!groupId.isNullOrBlank() && groupId !in audioGroups) {
                        audioGroups[groupId] = resolvedAudio
                    }
                    val lang = attrs["LANGUAGE"].orEmpty()
                    val name = attrs["NAME"]?.takeIf { it.isNotBlank() } ?: lang.uppercase().ifBlank { "Audio" }
                    extraAudioVariants.add(
                        StreamVariant(
                            label = "Audio · $name",
                            url = resolvedAudio,
                            bandwidth = 0L,
                            width = 0,
                            height = 0,
                            codecs = "mp4a.40.2",
                            isAudioOnly = true,
                            audioUrl = resolvedAudio,
                            formatOverride = StreamFormat.HLS,
                            mimeType = "audio/mp4"
                        )
                    )
                } else if (type == "SUBTITLES" && !uri.isNullOrBlank()) {
                    val resolvedSub = resolveUrl(masterUrl, uri)
                    val lang = attrs["LANGUAGE"].orEmpty()
                    val name = attrs["NAME"]?.takeIf { it.isNotBlank() } ?: lang.uppercase().ifBlank { "Subtítulos" }
                    subtitles.add(
                        SubtitleTrack(
                            label = name,
                            languageCode = lang,
                            url = resolvedSub,
                            mimeType = "text/vtt"
                        )
                    )
                }
            }
        }

        val variants = mutableListOf<StreamVariant>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.removePrefix("#EXT-X-STREAM-INF:"))
                val nextUrlLine = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                if (nextUrlLine != null) {
                    val resolved = resolveUrl(masterUrl, nextUrlLine)
                    val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                    val res = attrs["RESOLUTION"].orEmpty()
                    val width = res.substringBefore('x', "0").toIntOrNull() ?: 0
                    val height = res.substringAfter('x', "0").toIntOrNull() ?: 0
                    val codecs = attrs["CODECS"]
                    val audioGroup = attrs["AUDIO"]
                    val audioUrl = audioGroup?.let { audioGroups[it] }

                    val labelParts = mutableListOf<String>()
                    if (height > 0) labelParts.add("${height}p")
                    if (bandwidth > 0) {
                        val mbps = bandwidth / 1_000_000.0
                        if (mbps >= 1.0) {
                            labelParts.add(String.format("%.1f Mbps", mbps))
                        } else {
                            labelParts.add("${bandwidth / 1000} kbps")
                        }
                    }
                    val label = labelParts.joinToString(" • ").ifBlank { "Calidad automática" }

                    variants.add(
                        StreamVariant(
                            label = label,
                            url = resolved,
                            bandwidth = bandwidth,
                            width = width,
                            height = height,
                            codecs = codecs,
                            isAudioOnly = height == 0 && (codecs?.contains("mp4a", true) == true || codecs?.contains("opus", true) == true),
                            audioUrl = audioUrl
                        )
                    )
                }
            }
            i++
        }

        val sorted = (variants + extraAudioVariants).sortedWith(
            compareBy<StreamVariant> { it.isAudioOnly }
                .thenByDescending { it.height }
                .thenByDescending { it.bandwidth }
        )
        return HlsParseResult.Master(masterUrl, sorted, subtitles.distinctBy { it.url })
    }

    private fun parseMediaPlaylist(playlistUrl: String, lines: List<String>): HlsMediaPlaylist {
        var currentInitUrl: String? = null
        var currentKeyUrl: String? = null
        var currentKeyIv: String? = null
        var pendingDuration = 0.0
        var pendingDiscontinuity = false
        var isLive = true
        val segments = mutableListOf<HlsSegment>()

        for (line in lines) {
            when {
                line == "#EXT-X-ENDLIST" -> {
                    isLive = false
                }

                line == "#EXT-X-DISCONTINUITY" -> {
                    pendingDiscontinuity = true
                }

                line.startsWith("#EXT-X-SESSION-KEY:") || line.startsWith("#EXT-X-KEY:") -> {
                    val raw = line.substringAfter(':')
                    val attrs = parseAttributes(raw)
                    val method = attrs["METHOD"].orEmpty().uppercase()
                    val keyFormat = attrs["KEYFORMAT"].orEmpty().lowercase()

                    if (method == "SAMPLE-AES" ||
                        method == "SAMPLE-AES-CTR" ||
                        method == "SAMPLE-AES-CENC" ||
                        keyFormat.contains("urn:uuid:") ||
                        keyFormat.contains("widevine") ||
                        keyFormat.contains("fairplay") ||
                        keyFormat.contains("playready")
                    ) {
                        throw DrmProtectedStreamException("El stream HLS usa DRM ($method) y no se puede descargar")
                    }

                    if (method == "NONE") {
                        currentKeyUrl = null
                        currentKeyIv = null
                    } else if (method == "AES-128") {
                        val keyUri = attrs["URI"]
                        currentKeyUrl = keyUri?.let { resolveUrl(playlistUrl, it) }
                        currentKeyIv = attrs["IV"]
                    }
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-MAP:"))
                    val uri = attrs["URI"]
                    if (!uri.isNullOrBlank()) {
                        currentInitUrl = resolveUrl(playlistUrl, uri)
                    }
                }

                line.startsWith("#EXTINF:") -> {
                    val durStr = line.removePrefix("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = durStr.toDoubleOrNull() ?: 0.0
                }

                !line.startsWith("#") -> {
                    segments.add(
                        HlsSegment(
                            index = segments.size,
                            url = resolveUrl(playlistUrl, line),
                            durationSec = pendingDuration,
                            initSegmentUrl = currentInitUrl,
                            keyUrl = currentKeyUrl,
                            keyIvHex = currentKeyIv,
                            discontinuityBefore = pendingDiscontinuity && segments.isNotEmpty()
                        )
                    )
                    pendingDuration = 0.0
                    pendingDiscontinuity = false
                }
            }
        }

        return HlsMediaPlaylist(
            playlistUrl = playlistUrl,
            isLive = isLive,
            segments = segments
        )
    }

    fun parseAttributes(input: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val regex = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")
        regex.findAll(input).forEach { match ->
            val key = match.groupValues[1]
            val quoted = match.groupValues[3]
            val unquoted = match.groupValues[4]
            result[key] = if (match.groupValues[2].startsWith("\"")) quoted else unquoted
        }
        return result
    }

    fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
        if (relativeOrAbsolute.startsWith("http://", true) ||
            relativeOrAbsolute.startsWith("https://", true)
        ) {
            return relativeOrAbsolute
        }
        return runCatching { URI(baseUrl).resolve(relativeOrAbsolute).toString() }
            .getOrDefault(relativeOrAbsolute)
    }
}
