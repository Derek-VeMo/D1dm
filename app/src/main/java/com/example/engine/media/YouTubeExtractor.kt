package com.example.engine.media

import com.example.core.network.CookieBridge
import com.example.core.storage.FileTypeClassifier
import com.example.domain.model.MediaCandidate
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

sealed interface YouTubeExtractResult {
    data class Success(val candidate: MediaCandidate) : YouTubeExtractResult
    data class Failure(val videoId: String, val reason: String) : YouTubeExtractResult
}

class YouTubeExtractor(
    private val okHttpClient: OkHttpClient
) {
    private data class CachedExtraction(
        val candidate: MediaCandidate,
        val cachedAtMs: Long
    )

    private data class WatchBootstrap(
        val visitorData: String? = null,
        val signatureTimestamp: Int? = null,
        val playerJsUrl: String? = null,
        val playerResponseJson: String? = null
    )

    private sealed interface CipherOp {
        data object Reverse : CipherOp
        data class Splice(val count: Int) : CipherOp
        data class Swap(val index: Int) : CipherOp
    }

    private val cache = ConcurrentHashMap<String, CachedExtraction>()
    private val cipherCache = ConcurrentHashMap<String, List<CipherOp>>()

    @Volatile
    private var cachedVisitorData: Pair<String, Long>? = null

    suspend fun extractCandidate(
        pageUrl: String,
        tabId: String,
        forceRefresh: Boolean = false
    ): MediaCandidate? {
        return when (val res = extractCandidateResult(pageUrl, tabId, forceRefresh)) {
            is YouTubeExtractResult.Success -> res.candidate
            is YouTubeExtractResult.Failure -> null
        }
    }

    suspend fun extractCandidateResult(
        pageUrl: String,
        tabId: String,
        forceRefresh: Boolean = false,
        webViewVisitorData: String? = null,
        webViewPlayerJson: String? = null,
        webViewPlayerJsUrl: String? = null
    ): YouTubeExtractResult = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(pageUrl)
            ?: return@withContext YouTubeExtractResult.Failure("", "URL de YouTube no válida.")

        if (!forceRefresh) {
            val cached = cache[videoId]
            if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < CACHE_TTL_MS) {
                return@withContext YouTubeExtractResult.Success(
                    cached.candidate.copy(
                        id = "${tabId}_yt_$videoId",
                        sourcePageUrl = pageUrl
                    )
                )
            }
        }

        if (!webViewVisitorData.isNullOrBlank()) {
            cachedVisitorData = webViewVisitorData to System.currentTimeMillis()
        }

        val cookies = CookieBridge.getCookiesForUrl("https://www.youtube.com")
            ?: CookieBridge.getCookiesForUrl("https://m.youtube.com")

        // Ensure we have a fresh visitorData before hitting InnerTube
        var bootstrap: WatchBootstrap? = null
        var visitorData = webViewVisitorData?.takeIf { it.isNotBlank() } ?: getFreshVisitorData()

        // 1. Try fast native InnerTube clients first (ANDROID_VR, IOS, ANDROID, ANDROID_EMBEDDED_PLAYER)
        var lastErrorStatus: String? = null
        for (profile in nativeClientProfiles) {
            val attempt = runCatching {
                queryInnerTubePlayer(
                    videoId = videoId,
                    pageUrl = pageUrl,
                    tabId = tabId,
                    profile = profile,
                    visitorData = visitorData,
                    signatureTimestamp = null,
                    cookies = if (profile.useCookies) cookies else null,
                    baseJsUrl = webViewPlayerJsUrl
                )
            }.getOrNull()

            if (attempt != null && attempt.candidate != null && attempt.candidate.variants.isNotEmpty()) {
                cache[videoId] = CachedExtraction(attempt.candidate, System.currentTimeMillis())
                return@withContext YouTubeExtractResult.Success(attempt.candidate)
            }
            if (!attempt?.errorReason.isNullOrBlank()) {
                lastErrorStatus = attempt?.errorReason
            }
        }

        // 2. Fetch watch HTML to grab fresh visitorData, signatureTimestamp, playerJsUrl, and embedded playerResponse
        bootstrap = runCatching { fetchWatchBootstrap(videoId, cookies) }.getOrNull()
        val fetchedVisitor = bootstrap?.visitorData
        if (!fetchedVisitor.isNullOrBlank()) {
            visitorData = fetchedVisitor
            cachedVisitorData = fetchedVisitor to System.currentTimeMillis()
        }
        val effectivePlayerJsUrl = webViewPlayerJsUrl?.takeIf { it.isNotBlank() } ?: bootstrap?.playerJsUrl

        // 3. Try WebView-provided playerResponse (uses active WebView session & PO token)
        if (!webViewPlayerJson.isNullOrBlank()) {
            val wvCandidate = runCatching {
                parsePlayerResponse(
                    rawJson = webViewPlayerJson,
                    videoId = videoId,
                    pageUrl = pageUrl,
                    tabId = tabId,
                    clientUserAgent = CookieBridge.DEFAULT_USER_AGENT,
                    requiresWebOrigin = true,
                    baseJsUrl = effectivePlayerJsUrl
                )
            }.getOrNull()
            if (wvCandidate != null && wvCandidate.variants.isNotEmpty()) {
                cache[videoId] = CachedExtraction(wvCandidate, System.currentTimeMillis())
                return@withContext YouTubeExtractResult.Success(wvCandidate)
            }
        }

        // 4. Retry native + web/embedded InnerTube clients with fresh visitorData, STS, and cookies
        val allRetryProfiles = buildList {
            if (!fetchedVisitor.isNullOrBlank() && fetchedVisitor != webViewVisitorData) {
                addAll(nativeClientProfiles)
            }
            addAll(webClientProfiles)
        }

        for (profile in allRetryProfiles) {
            val attempt = runCatching {
                queryInnerTubePlayer(
                    videoId = videoId,
                    pageUrl = pageUrl,
                    tabId = tabId,
                    profile = profile,
                    visitorData = visitorData,
                    signatureTimestamp = bootstrap?.signatureTimestamp,
                    cookies = cookies,
                    baseJsUrl = effectivePlayerJsUrl
                )
            }.getOrNull()

            if (attempt != null && attempt.candidate != null && attempt.candidate.variants.isNotEmpty()) {
                cache[videoId] = CachedExtraction(attempt.candidate, System.currentTimeMillis())
                return@withContext YouTubeExtractResult.Success(attempt.candidate)
            }
            if (!attempt?.errorReason.isNullOrBlank()) {
                lastErrorStatus = attempt?.errorReason
            }
        }

        // 5. Fallback: parse embedded ytInitialPlayerResponse from the watch HTML itself (with signatureCipher support)
        val htmlPlayerJson = bootstrap?.playerResponseJson
        if (!htmlPlayerJson.isNullOrBlank()) {
            val htmlCandidate = runCatching {
                parsePlayerResponse(
                    rawJson = htmlPlayerJson,
                    videoId = videoId,
                    pageUrl = pageUrl,
                    tabId = tabId,
                    clientUserAgent = CookieBridge.DEFAULT_USER_AGENT,
                    requiresWebOrigin = true,
                    baseJsUrl = effectivePlayerJsUrl
                )
            }.getOrNull()
            if (htmlCandidate != null && htmlCandidate.variants.isNotEmpty()) {
                cache[videoId] = CachedExtraction(htmlCandidate, System.currentTimeMillis())
                return@withContext YouTubeExtractResult.Success(htmlCandidate)
            }
        }

        val friendlyReason = when {
            lastErrorStatus?.contains("LOGIN_REQUIRED", ignoreCase = true) == true ->
                "YouTube pidió verificación o inicio de sesión. Inicia sesión en YouTube dentro del navegador o toca Reintentar."
            lastErrorStatus?.contains("UNPLAYABLE", ignoreCase = true) == true ||
                lastErrorStatus?.contains("ERROR", ignoreCase = true) == true ->
                "Este video no está disponible o tiene restricción de reproducción ($lastErrorStatus)."
            else ->
                "No se pudieron extraer los enlaces del video. Reproduce el video un segundo y toca Reintentar."
        }
        YouTubeExtractResult.Failure(videoId, friendlyReason)
    }

    private fun getFreshVisitorData(): String? {
        val cached = cachedVisitorData
        if (cached != null && (System.currentTimeMillis() - cached.second) < VISITOR_TTL_MS) {
            return cached.first
        }
        val fetched = runCatching {
            val req = Request.Builder()
                .url("https://www.youtube.com/sw.js_data")
                .header("User-Agent", CookieBridge.DEFAULT_USER_AGENT)
                .header("Accept", "application/json")
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string().orEmpty()
                val cleaned = raw.removePrefix(")]}'")
                VISITOR_DATA_JSON_REGEX.find(cleaned)?.groupValues?.getOrNull(1)
            }
        }.getOrNull()
        if (!fetched.isNullOrBlank()) {
            cachedVisitorData = fetched to System.currentTimeMillis()
        }
        return fetched
    }

    private fun fetchWatchBootstrap(videoId: String, cookies: String?): WatchBootstrap {
        val reqBuilder = Request.Builder()
            .url("https://m.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1")
            .header("User-Agent", CookieBridge.DEFAULT_USER_AGENT)
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
        if (!cookies.isNullOrBlank()) {
            reqBuilder.header("Cookie", cookies)
        }
        val html = okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return WatchBootstrap()
            resp.body?.string().orEmpty()
        }
        if (html.isBlank()) return WatchBootstrap()

        val visitorData = VISITOR_DATA_HTML_REGEX.find(html)?.groupValues?.getOrNull(1)
        val sts = STS_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val jsPath = PLAYER_JS_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.replace("\\/", "/")
        val playerJsUrl = jsPath?.let {
            if (it.startsWith("http")) it else "https://www.youtube.com$it"
        }
        val playerResponseJson = extractBalancedJsonObject(html, "ytInitialPlayerResponse")

        return WatchBootstrap(
            visitorData = visitorData,
            signatureTimestamp = sts,
            playerJsUrl = playerJsUrl,
            playerResponseJson = playerResponseJson
        )
    }

    private data class InnerTubeAttempt(
        val candidate: MediaCandidate? = null,
        val errorReason: String? = null
    )

    private fun queryInnerTubePlayer(
        videoId: String,
        pageUrl: String,
        tabId: String,
        profile: InnerTubeClientProfile,
        visitorData: String?,
        signatureTimestamp: Int?,
        cookies: String?,
        baseJsUrl: String?
    ): InnerTubeAttempt {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", profile.clientName)
                    put("clientVersion", profile.clientVersion)
                    put("hl", "es")
                    put("gl", "US")
                    visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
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
            if (signatureTimestamp != null) {
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("html5Preference", "HTML5_PREF_WANTS")
                        put("signatureTimestamp", signatureTimestamp)
                    }
                }
            }
        }.toString()

        val reqBuilder = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientId)
            .header("X-YouTube-Client-Version", profile.clientVersion)

        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }
        if (profile.requiresWebOrigin) {
            reqBuilder.header("Origin", "https://www.youtube.com")
            reqBuilder.header("Referer", "https://www.youtube.com/watch?v=$videoId")
        }
        if (profile.useCookies && !cookies.isNullOrBlank()) {
            reqBuilder.header("Cookie", cookies)
        }

        val rawBody = okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                return InnerTubeAttempt(errorReason = "HTTP_${resp.code}")
            }
            resp.body?.string() ?: return InnerTubeAttempt()
        }

        val root = runCatching { Json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return InnerTubeAttempt()
        val playability = root["playabilityStatus"]?.jsonObject
        val status = playability?.get("status")?.jsonPrimitive?.contentOrNull
        if (status != null && !status.equals("OK", ignoreCase = true)) {
            val reasonText = playability["reason"]?.jsonPrimitive?.contentOrNull.orEmpty()
            return InnerTubeAttempt(errorReason = "$status $reasonText".trim())
        }

        val candidate = parsePlayerResponse(
            rawJson = rawBody,
            videoId = videoId,
            pageUrl = pageUrl,
            tabId = tabId,
            clientUserAgent = profile.userAgent,
            requiresWebOrigin = profile.requiresWebOrigin,
            baseJsUrl = baseJsUrl
        )
        return InnerTubeAttempt(candidate = candidate)
    }

    internal fun parsePlayerResponse(
        rawJson: String,
        videoId: String,
        pageUrl: String,
        tabId: String,
        clientUserAgent: String,
        requiresWebOrigin: Boolean = true,
        baseJsUrl: String? = null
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

        val streamHeaders = if (requiresWebOrigin) {
            mapOf(
                "User-Agent" to clientUserAgent,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            )
        } else {
            mapOf("User-Agent" to clientUserAgent)
        }

        val variants = buildVariantsList(
            muxedFormats = muxedArr,
            adaptiveFormats = adaptiveArr,
            hlsManifestUrl = hlsManifestUrl,
            streamHeaders = streamHeaders,
            baseJsUrl = baseJsUrl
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

        val subtitleTracks = parseCaptionTracks(root)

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
            subtitles = subtitleTracks,
            durationSec = lengthSeconds,
            width = maxWidth,
            height = maxHeight,
            isPlaying = true,
            isShortOrGif = false,
            author = author
        )
    }

    private fun parseCaptionTracks(root: kotlinx.serialization.json.JsonObject): List<SubtitleTrack> {
        val tracks = root["captions"]?.jsonObject
            ?.get("playerCaptionsTracklistRenderer")?.jsonObject
            ?.get("captionTracks")?.jsonArray
            ?: return emptyList()
        val out = mutableListOf<SubtitleTrack>()
        val seenUrls = mutableSetOf<String>()
        for (elem in tracks) {
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: continue
            val rawUrl = obj["baseUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val vttUrl = if (rawUrl.contains("fmt=")) rawUrl else {
                val sep = if ('?' in rawUrl) "&" else "?"
                "$rawUrl${sep}fmt=vtt"
            }
            if (!seenUrls.add(vttUrl)) continue
            val lang = obj["languageCode"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val nameObj = obj["name"]?.jsonObject
            val nameText = nameObj?.get("simpleText")?.jsonPrimitive?.contentOrNull
                ?: nameObj?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                ?: lang.uppercase().ifBlank { "Subtítulos" }
            out += SubtitleTrack(
                label = nameText,
                languageCode = lang,
                url = vttUrl,
                mimeType = "text/vtt"
            )
        }
        return out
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
        val projectionType: String?,
        val audioTrackName: String? = null
    )

    private fun parseFormatArray(arr: JsonArray?, baseJsUrl: String?): List<ParsedFormatItem> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { elem ->
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
            val directUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val resolvedUrl = directUrl ?: run {
                val cipherStr = obj["signatureCipher"]?.jsonPrimitive?.contentOrNull
                    ?: obj["cipher"]?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                resolveSignatureCipher(cipherStr, baseJsUrl) ?: return@mapNotNull null
            }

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
            val audioTrackName = obj["audioTrack"]?.jsonObject?.get("displayName")?.jsonPrimitive?.contentOrNull
            val isVideo = mimeBase.startsWith("video/") || height > 0
            val isAudio = mimeBase.startsWith("audio/") ||
                (isVideo && (mimeRaw.contains("mp4a") || mimeRaw.contains("opus") || itag in setOf(18, 22)))
            ParsedFormatItem(
                itag = itag,
                url = resolvedUrl,
                mimeType = mimeRaw,
                bitrate = bitrate,
                width = width,
                height = height,
                contentLength = contentLength,
                qualityLabel = qualityLabel,
                hasAudio = isAudio,
                hasVideo = isVideo,
                projectionType = projectionType,
                audioTrackName = audioTrackName
            )
        }
    }

    private fun resolveSignatureCipher(cipherQuery: String, baseJsUrl: String?): String? {
        val params = parseQueryParams(cipherQuery)
        val rawUrl = params["url"] ?: return null
        val s = params["s"]
        if (s.isNullOrBlank()) return rawUrl
        val sp = params["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
        val ops = getCipherOps(baseJsUrl) ?: return null
        val decodedSig = applyCipherOps(s, ops)
        val separator = if ('?' in rawUrl) "&" else "?"
        val encodedSig = URLEncoder.encode(decodedSig, "UTF-8")
        return "$rawUrl$separator$sp=$encodedSig"
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            map[key] = value
        }
        return map
    }

    private fun getCipherOps(baseJsUrl: String?): List<CipherOp>? {
        val url = baseJsUrl?.takeIf { it.isNotBlank() } ?: return null
        cipherCache[url]?.let { return it }
        val jsBody = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", CookieBridge.DEFAULT_USER_AGENT)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull() ?: return null

        val ops = extractCipherOpsFromPlayerJs(jsBody)
        if (!ops.isNullOrEmpty()) {
            cipherCache[url] = ops
        }
        return ops
    }

    private fun extractCipherOpsFromPlayerJs(js: String): List<CipherOp>? {
        // Match common YouTube signature function pattern:
        // function(a){a=a.split("");XX.yy(a,12);...return a.join("")}
        val fnPatterns = listOf(
            Regex("""\b([A-Za-z0-9_$]+)=function\(a\)\{a=a\.split\(""\);([^}]+);return a\.join\(""\)\}"""),
            Regex("""function\s+([A-Za-z0-9_$]+)\(a\)\{a=a\.split\(""\);([^}]+);return a\.join\(""\)\}""")
        )
        var body: String? = null
        for (regex in fnPatterns) {
            val match = regex.find(js)
            if (match != null) {
                body = match.groupValues[2]
                break
            }
        }
        if (body.isNullOrBlank()) return null

        val callRegex = Regex("""([A-Za-z0-9_$]+)(?:\.([A-Za-z0-9_$]+)|\["([^"]+)"\])\(a(?:,(\d+))?\)""")
        val calls = callRegex.findAll(body).toList()
        if (calls.isEmpty()) return null

        val helperName = calls.first().groupValues[1]
        val helperRegex = Regex("""var\s+${Regex.escape(helperName)}=\{([\s\S]*?)\};""")
        val helperBody = helperRegex.find(js)?.groupValues?.getOrNull(1) ?: return null

        val methodTypes = mutableMapOf<String, String>()
        val methodDefRegex = Regex("""([A-Za-z0-9_$]+):function\([^)]*\)\{([^}]+)\}""")
        for (m in methodDefRegex.findAll(helperBody)) {
            val name = m.groupValues[1]
            val fnBody = m.groupValues[2]
            val kind = when {
                fnBody.contains("reverse") -> "reverse"
                fnBody.contains("splice") -> "splice"
                fnBody.contains("var c=a[0]") || fnBody.contains("a[0]=a[b%a.length]") -> "swap"
                else -> continue
            }
            methodTypes[name] = kind
        }

        val ops = mutableListOf<CipherOp>()
        for (call in calls) {
            val methodName = call.groupValues[2].ifBlank { call.groupValues[3] }
            val arg = call.groupValues[4].toIntOrNull() ?: 0
            when (methodTypes[methodName]) {
                "reverse" -> ops += CipherOp.Reverse
                "splice" -> ops += CipherOp.Splice(arg)
                "swap" -> ops += CipherOp.Swap(arg)
            }
        }
        return ops.takeIf { it.isNotEmpty() }
    }

    private fun applyCipherOps(sig: String, ops: List<CipherOp>): String {
        val chars = sig.toCharArray().toMutableList()
        for (op in ops) {
            when (op) {
                CipherOp.Reverse -> chars.reverse()
                is CipherOp.Splice -> {
                    val count = op.count.coerceIn(0, chars.size)
                    repeat(count) { if (chars.isNotEmpty()) chars.removeAt(0) }
                }
                is CipherOp.Swap -> {
                    if (chars.isNotEmpty()) {
                        val idx = op.index % chars.size
                        val tmp = chars[0]
                        chars[0] = chars[idx]
                        chars[idx] = tmp
                    }
                }
            }
        }
        return chars.joinToString("")
    }

    private fun buildVariantsList(
        muxedFormats: JsonArray?,
        adaptiveFormats: JsonArray?,
        hlsManifestUrl: String?,
        streamHeaders: Map<String, String>,
        baseJsUrl: String?
    ): List<StreamVariant> {
        val muxed = parseFormatArray(muxedFormats, baseJsUrl)
        val adaptive = parseFormatArray(adaptiveFormats, baseJsUrl)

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

        // Audio-only options (including alternate dubbed audio tracks when present)
        val distinctAudioKeys = mutableSetOf<String>()
        audioAnyList.take(5).forEach { aud ->
            val kbps = (aud.bitrate / 1000L).toInt().coerceAtLeast(48)
            val trackLang = aud.audioTrackName?.trim().orEmpty()
            val dedupKey = "${trackLang}_$kbps"
            if (distinctAudioKeys.add(dedupKey)) {
                val extLabel = if (aud.mimeType.startsWith("audio/mp4", ignoreCase = true)) "M4A" else "Audio"
                val baseTag = if (trackLang.isNotBlank()) "$extLabel ($trackLang) · ${kbps}k" else "$extLabel · ${kbps}k"
                result += StreamVariant(
                    label = formatLabelWithSize(baseTag, aud.contentLength),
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

    private fun extractBalancedJsonObject(source: String, marker: String): String? {
        val markerIdx = source.indexOf(marker)
        if (markerIdx < 0) return null
        val start = source.indexOf('{', markerIdx)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until source.length) {
            val c = source[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return source.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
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
        val requiresWebOrigin: Boolean = false,
        val useCookies: Boolean = false,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
        val embedUrl: String? = null
    )

    companion object {
        private const val CACHE_TTL_MS = 15 * 60 * 1000L
        private const val VISITOR_TTL_MS = 30 * 60 * 1000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
        private val VISITOR_DATA_JSON_REGEX = Regex(""""(Cg[A-Za-z0-9_%-]{15,})"""")
        private val VISITOR_DATA_HTML_REGEX = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val STS_REGEX = Regex(""""STS"\s*:\s*(\d+)""")
        private val PLAYER_JS_REGEX = Regex(""""(?:PLAYER_JS_URL|jsUrl)"\s*:\s*"([^"]+)"""")

        private val nativeClientProfiles = listOf(
            InnerTubeClientProfile(
                clientId = "28",
                clientName = "ANDROID_VR",
                clientVersion = "1.65.10",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                requiresWebOrigin = false,
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                androidSdkVersion = 32
            ),
            InnerTubeClientProfile(
                clientId = "5",
                clientName = "IOS",
                clientVersion = "20.10.4",
                userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)",
                requiresWebOrigin = false,
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82"
            ),
            InnerTubeClientProfile(
                clientId = "3",
                clientName = "ANDROID",
                clientVersion = "20.10.38",
                userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 15) gzip",
                requiresWebOrigin = false,
                deviceMake = "Google",
                deviceModel = "Pixel 8",
                osName = "Android",
                osVersion = "15",
                androidSdkVersion = 35
            ),
            InnerTubeClientProfile(
                clientId = "55",
                clientName = "ANDROID_EMBEDDED_PLAYER",
                clientVersion = "20.10.38",
                userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                requiresWebOrigin = false,
                osName = "Android",
                osVersion = "14",
                androidSdkVersion = 34,
                embedUrl = "https://www.youtube.com"
            )
        )

        private val webClientProfiles = listOf(
            InnerTubeClientProfile(
                clientId = "56",
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20250312.01.00",
                userAgent = CookieBridge.DEFAULT_USER_AGENT,
                requiresWebOrigin = true,
                useCookies = true,
                embedUrl = "https://www.youtube.com"
            ),
            InnerTubeClientProfile(
                clientId = "85",
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                requiresWebOrigin = true,
                useCookies = true,
                embedUrl = "https://www.youtube.com"
            ),
            InnerTubeClientProfile(
                clientId = "2",
                clientName = "MWEB",
                clientVersion = "2.20250317.01.00",
                userAgent = CookieBridge.DEFAULT_USER_AGENT,
                requiresWebOrigin = true,
                useCookies = true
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
