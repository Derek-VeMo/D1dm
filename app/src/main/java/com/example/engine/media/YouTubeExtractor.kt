package com.example.engine.media

import com.example.core.storage.FileTypeClassifier
import com.example.domain.model.MediaCandidate
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

class YouTubeExtractor(
    private val okHttpClient: OkHttpClient
) {
    private data class CachedExtraction(
        val candidate: MediaCandidate,
        val cachedAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CachedExtraction>()

    suspend fun extractCandidate(
        pageUrl: String,
        tabId: String,
        forceRefresh: Boolean = false
    ): MediaCandidate? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(pageUrl) ?: return@withContext null

        if (!forceRefresh) {
            val cached = cache[videoId]
            if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < CACHE_TTL_MS) {
                return@withContext cached.candidate.copy(
                    id = "${tabId}_yt_$videoId",
                    sourcePageUrl = pageUrl
                )
            }
        }

        val extracted = tryExtractWithClients(videoId, pageUrl, tabId) ?: return@withContext null
        cache[videoId] = CachedExtraction(extracted, System.currentTimeMillis())
        extracted
    }

    private fun tryExtractWithClients(
        videoId: String,
        pageUrl: String,
        tabId: String
    ): MediaCandidate? {
        for (profile in clientProfiles) {
            val candidate = runCatching {
                queryInnerTubePlayer(videoId, pageUrl, tabId, profile)
            }.getOrNull()
            if (candidate != null && candidate.variants.isNotEmpty()) {
                return candidate
            }
        }
        return null
    }

    private fun queryInnerTubePlayer(
        videoId: String,
        pageUrl: String,
        tabId: String,
        profile: InnerTubeClientProfile
    ): MediaCandidate? {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", profile.clientName)
                    put("clientVersion", profile.clientVersion)
                    put("hl", "es")
                    put("gl", "US")
                    profile.deviceMake?.let { put("deviceMake", it) }
                    profile.deviceModel?.let { put("deviceModel", it) }
                    profile.osName?.let { put("osName", it) }
                    profile.osVersion?.let { put("osVersion", it) }
                    profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
                }
                if (profile.embedUrl != null) {
                    putJsonObject("thirdParty") {
                        put("embedUrl", profile.embedUrl)
                    }
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }.toString()

        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientId)
            .header("X-YouTube-Client-Version", profile.clientVersion)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/watch?v=$videoId")
            .build()

        val rawBody = okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string() ?: return null
        }

        return parsePlayerResponse(
            rawJson = rawBody,
            videoId = videoId,
            pageUrl = pageUrl,
            tabId = tabId,
            clientUserAgent = profile.userAgent
        )
    }

    internal fun parsePlayerResponse(
        rawJson: String,
        videoId: String,
        pageUrl: String,
        tabId: String,
        clientUserAgent: String
    ): MediaCandidate? {
        val root = runCatching { Json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null

        val status = root["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull
        if (status != null && !status.equals("OK", ignoreCase = true)) {
            return null
        }

        val details = root["videoDetails"]?.jsonObject
        val rawTitle = details?.get("title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "YouTube_$videoId"
        val cleanTitle = FileTypeClassifier.sanitizeFileName(rawTitle).take(65)
        val author = details?.get("author")?.jsonPrimitive?.contentOrNull.orEmpty()
        val lengthSeconds = details?.get("lengthSeconds")?.jsonPrimitive?.doubleOrNull ?: 0.0

        val streamingData = root["streamingData"]?.jsonObject ?: return null
        val hlsManifestUrl = streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull
        val muxedArr = streamingData["formats"]?.jsonArray
        val adaptiveArr = streamingData["adaptiveFormats"]?.jsonArray

        val streamHeaders = mapOf(
            "User-Agent" to clientUserAgent,
            "Origin" to "https://www.youtube.com",
            "Referer" to "https://www.youtube.com/"
        )

        val variants = buildVariantsList(
            muxedFormats = muxedArr,
            adaptiveFormats = adaptiveArr,
            hlsManifestUrl = hlsManifestUrl,
            streamHeaders = streamHeaders
        )
        if (variants.isEmpty()) return null

        val preferredDefault = variants.firstOrNull {
            !it.isAudioOnly &&
                it.codecs.orEmpty().contains("avc1", ignoreCase = true) &&
                it.height >= 720
        } ?: variants.firstOrNull {
            !it.isAudioOnly && it.codecs.orEmpty().contains("avc1", ignoreCase = true)
        } ?: variants.firstOrNull { !it.isAudioOnly && it.height >= 720 }
            ?: variants.firstOrNull { !it.isAudioOnly }
            ?: variants.first()

        val maxHeight = variants.maxOfOrNull { it.height } ?: 0
        val maxWidth = variants.maxOfOrNull { it.width } ?: 0

        return MediaCandidate(
            id = "${tabId}_yt_$videoId",
            url = preferredDefault.url,
            title = if (cleanTitle.endsWith(".mp4", ignoreCase = true)) cleanTitle else "$cleanTitle.mp4",
            mimeType = preferredDefault.mimeType ?: "video/mp4",
            sizeBytes = preferredDefault.sizeBytes,
            format = preferredDefault.formatOverride ?: StreamFormat.DIRECT,
            sourcePageUrl = pageUrl,
            headers = streamHeaders,
            variants = variants,
            durationSec = lengthSeconds,
            width = maxWidth,
            height = maxHeight,
            isPlaying = true,
            isShortOrGif = false,
            author = author
        )
    }

    private data class ParsedFormatItem(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val bitrate: Long,
        val width: Int,
        val height: Int,
        val contentLength: Long,
        val qualityLabel: String,
        val hasAudio: Boolean,
        val hasVideo: Boolean,
        val projectionType: String?
    )

    private fun parseFormatArray(arr: JsonArray?): List<ParsedFormatItem> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { elem ->
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val mimeRaw = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mimeBase = mimeRaw.substringBefore(';').trim().lowercase()
            val itag = obj["itag"]?.jsonPrimitive?.intOrNull ?: 0
            val width = obj["width"]?.jsonPrimitive?.intOrNull ?: 0
            val height = obj["height"]?.jsonPrimitive?.intOrNull ?: 0
            val bitrate = obj["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L
            val contentLength = obj["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                ?: obj["contentLength"]?.jsonPrimitive?.longOrNull
                ?: -1L
            val qualityLabel = obj["qualityLabel"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val projectionType = obj["projectionType"]?.jsonPrimitive?.contentOrNull
            val isVideo = mimeBase.startsWith("video/") || height > 0
            val isAudio = mimeBase.startsWith("audio/") || (isVideo && (mimeRaw.contains("mp4a") || mimeRaw.contains("opus") || itag in setOf(18, 22)))
            ParsedFormatItem(
                itag = itag,
                url = url,
                mimeType = mimeRaw,
                bitrate = bitrate,
                width = width,
                height = height,
                contentLength = contentLength,
                qualityLabel = qualityLabel,
                hasAudio = isAudio,
                hasVideo = isVideo,
                projectionType = projectionType
            )
        }
    }

    private fun buildVariantsList(
        muxedFormats: JsonArray?,
        adaptiveFormats: JsonArray?,
        hlsManifestUrl: String?,
        streamHeaders: Map<String, String>
    ): List<StreamVariant> {
        val muxed = parseFormatArray(muxedFormats)
        val adaptive = parseFormatArray(adaptiveFormats)

        // Best MP4 AAC audio track for clean Media3 MP4 remuxing & standalone M4A audio download
        val audioMp4List = adaptive
            .filter { !it.hasVideo && it.mimeType.startsWith("audio/mp4", ignoreCase = true) }
            .sortedByDescending { it.bitrate }
        val audioAnyList = if (audioMp4List.isNotEmpty()) {
            audioMp4List
        } else {
            adaptive.filter { !it.hasVideo && it.hasAudio }.sortedByDescending { it.bitrate }
        }
        val bestAudio = audioAnyList.firstOrNull()

        val result = mutableListOf<StreamVariant>()
        val seenHeights = mutableSetOf<Int>()

        // Prefer universally playable rectangular H.264 (avc1) video/mp4 adaptive tracks;
        // avoid AV1 (av01) in MP4 when H.264/HEVC/muxed streams exist since many Android decoders reject AV1 MP4.
        val rawAdaptiveMp4Videos = adaptive
            .filter { it.hasVideo && !it.hasAudio && it.mimeType.startsWith("video/mp4", ignoreCase = true) && it.height > 0 }
        val rectangularAdaptiveMp4 = rawAdaptiveMp4Videos.filter {
            it.projectionType == null || it.projectionType.equals("RECTANGULAR", ignoreCase = true)
        }.ifEmpty { rawAdaptiveMp4Videos }

        val h264Adaptive = rectangularAdaptiveMp4.filter { it.mimeType.contains("avc1", ignoreCase = true) }
        val nonAv1Adaptive = rectangularAdaptiveMp4.filter {
            !it.mimeType.contains("av01", ignoreCase = true)
        }
        val muxedMp4HasPlayable = muxed.any {
            it.hasVideo && it.hasAudio && it.mimeType.startsWith("video/mp4", ignoreCase = true)
        }
        val adaptiveMp4Videos = when {
            h264Adaptive.isNotEmpty() -> h264Adaptive
            nonAv1Adaptive.isNotEmpty() -> nonAv1Adaptive
            !muxedMp4HasPlayable && hlsManifestUrl.isNullOrBlank() -> rectangularAdaptiveMp4
            else -> emptyList()
        }.sortedWith(
            compareByDescending<ParsedFormatItem> { it.height }
                .thenByDescending { it.mimeType.contains("avc1", ignoreCase = true) }
                .thenByDescending { it.bitrate }
        )

        if (bestAudio != null) {
            for (vid in adaptiveMp4Videos) {
                if (vid.height in seenHeights) continue
                seenHeights.add(vid.height)
                val combinedSize = if (vid.contentLength > 0 && bestAudio.contentLength > 0) {
                    vid.contentLength + bestAudio.contentLength
                } else {
                    vid.contentLength
                }
                val qTag = when {
                    vid.height >= 2160 -> "${vid.height}p 4K"
                    vid.height >= 1440 -> "${vid.height}p 2K"
                    vid.height >= 1080 -> "${vid.height}p FHD"
                    vid.height >= 720 -> "${vid.height}p HD"
                    else -> "${vid.height}p"
                }
                result += StreamVariant(
                    label = formatLabelWithSize(qTag, combinedSize),
                    url = vid.url,
                    bandwidth = vid.bitrate + bestAudio.bitrate,
                    width = vid.width,
                    height = vid.height,
                    codecs = vid.mimeType,
                    isAudioOnly = false,
                    audioUrl = bestAudio.url,
                    sizeBytes = combinedSize,
                    formatOverride = StreamFormat.DUAL_MP4,
                    mimeType = "video/mp4",
                    headers = streamHeaders
                )
            }
        }

        // Direct muxed MP4 fallback (e.g. 360p itag 18 or 720p itag 22)
        muxed
            .filter { it.hasVideo && it.hasAudio && it.mimeType.startsWith("video/mp4", ignoreCase = true) }
            .sortedByDescending { it.height }
            .forEach { vid ->
                if (vid.height !in seenHeights || bestAudio == null) {
                    seenHeights.add(vid.height)
                    val baseTag = if (vid.qualityLabel.isNotBlank()) "${vid.qualityLabel} MP4" else "${vid.height}p MP4"
                    result += StreamVariant(
                        label = formatLabelWithSize(baseTag, vid.contentLength),
                        url = vid.url,
                        bandwidth = vid.bitrate,
                        width = vid.width,
                        height = vid.height,
                        codecs = vid.mimeType,
                        isAudioOnly = false,
                        audioUrl = null,
                        sizeBytes = vid.contentLength,
                        formatOverride = StreamFormat.DIRECT,
                        mimeType = "video/mp4",
                        headers = streamHeaders
                    )
                }
            }

        // HLS manifest fallback (e.g. iOS client)
        if (!hlsManifestUrl.isNullOrBlank()) {
            result += StreamVariant(
                label = "HLS Auto (MP4)",
                url = hlsManifestUrl,
                bandwidth = 0L,
                width = 0,
                height = 0,
                isAudioOnly = false,
                audioUrl = null,
                sizeBytes = -1L,
                formatOverride = StreamFormat.HLS,
                mimeType = "application/vnd.apple.mpegurl",
                headers = streamHeaders
            )
        }

        // Audio-only options (SnapTube style!)
        val distinctAudioBitrates = mutableSetOf<Int>()
        audioAnyList.take(2).forEach { aud ->
            val kbps = (aud.bitrate / 1000L).toInt().coerceAtLeast(48)
            if (distinctAudioBitrates.add(kbps)) {
                val extLabel = if (aud.mimeType.startsWith("audio/mp4", ignoreCase = true)) "M4A" else "Audio"
                result += StreamVariant(
                    label = formatLabelWithSize("$extLabel · ${kbps}k", aud.contentLength),
                    url = aud.url,
                    bandwidth = aud.bitrate,
                    width = 0,
                    height = 0,
                    codecs = aud.mimeType,
                    isAudioOnly = true,
                    audioUrl = null,
                    sizeBytes = aud.contentLength,
                    formatOverride = StreamFormat.DIRECT,
                    mimeType = if (aud.mimeType.startsWith("audio/mp4", ignoreCase = true)) "audio/mp4" else "audio/webm",
                    headers = streamHeaders
                )
            }
        }

        return result.sortedWith(
            compareBy<StreamVariant> { it.isAudioOnly }
                .thenByDescending { it.height }
                .thenByDescending { it.bandwidth }
        )
    }

    private fun formatLabelWithSize(tag: String, sizeBytes: Long): String {
        if (sizeBytes <= 0L) return tag
        val mb = sizeBytes / (1024.0 * 1024.0)
        val sizeStr = if (mb >= 1.0) {
            String.format("%.1f MB", mb)
        } else {
            val kb = (sizeBytes / 1024.0).coerceAtLeast(1.0)
            String.format("%.0f KB", kb)
        }
        return "$tag · $sizeStr"
    }

    private data class InnerTubeClientProfile(
        val clientId: String,
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
        val embedUrl: String? = null
    )

    companion object {
        private const val CACHE_TTL_MS = 15 * 60 * 1000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

        private val clientProfiles = listOf(
            InnerTubeClientProfile(
                clientId = "28",
                clientName = "ANDROID_VR",
                clientVersion = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                androidSdkVersion = 32
            ),
            InnerTubeClientProfile(
                clientId = "5",
                clientName = "IOS",
                clientVersion = "19.45.4",
                userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.1.0.22B83"
            ),
            InnerTubeClientProfile(
                clientId = "85",
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                embedUrl = "https://www.youtube.com"
            )
        )

        fun isYouTubeUrl(url: String): Boolean = extractVideoId(url) != null

        fun extractVideoId(rawUrl: String): String? {
            if (rawUrl.isBlank()) return null
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
            val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
            val path = uri.path.orEmpty()

            if (host == "youtu.be") {
                val id = path.trim('/').substringBefore('/').substringBefore('?')
                return id.takeIf { VIDEO_ID_REGEX.matches(it) }
            }

            if (host == "youtube.com" || host == "music.youtube.com" || host == "youtube-nocookie.com") {
                val query = uri.rawQuery.orEmpty()
                if (query.isNotBlank()) {
                    query.split('&').forEach { param ->
                        val eq = param.indexOf('=')
                        if (eq > 0) {
                            val k = param.substring(0, eq)
                            val v = param.substring(eq + 1)
                            if (k == "v" && VIDEO_ID_REGEX.matches(v)) {
                                return v
                            }
                        }
                    }
                }

                val segments = path.trim('/').split('/')
                if (segments.size >= 2 && segments[0] in setOf("shorts", "embed", "live", "v", "e")) {
                    val candidate = segments[1]
                    if (VIDEO_ID_REGEX.matches(candidate)) {
                        return candidate
                    }
                }
            }
            return null
        }
    }
}
