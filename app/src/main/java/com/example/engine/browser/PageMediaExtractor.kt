package com.example.engine.browser

import com.example.domain.model.MediaCandidate
import com.example.domain.model.MediaDetectionSource
import com.example.domain.model.StreamFormat
import com.example.domain.model.StreamVariant
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Extracts structured video streams (`mediaDefinitions`, `flashvars_*`, `xplayerSettings`,
 * generic `sources` arrays, JSON-LD `VideoObject`, `og:video`, and signed `.m3u8`/`.mpd`/`.mp4`
 * URLs) from page HTML or XHR JSON payloads so modern `blob:` / MSE players expose every quality.
 */
object PageMediaExtractor {

    private val mediaUrlRegex = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|webm)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val escapedMediaUrlRegex = Regex(
        """https?:\\/\\/[^\s"'<>]+?\.(?:m3u8|mpd|mp4|webm)(?:\?[^\s"'<>]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val qualityRegex = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE)
    private val adSkipRegex = Regex(
        """(doubleclick|googlesyndication|exoclick|realsrv|magsrv|tsyndicate|trafficjunky|trafficstars|trafficfactory|juicyads|adsterra|popads|strpst|adspyglass|preroll|midroll|postroll|vast\.xml|vmap\.xml)""",
        RegexOption.IGNORE_CASE
    )
    private val durationFieldRegex = Regex(
        """"(?:video_duration|duration)"\s*:\s*"?(\d+(?:\.\d+)?)"?""",
        RegexOption.IGNORE_CASE
    )
    private val titleFieldRegex = Regex(
        """"(?:video_title|title)"\s*:\s*"([^"\\]{3,120})"""",
        RegexOption.IGNORE_CASE
    )

    private val previewHints = listOf(
        "mediabook", "storyboard", "preview", "hover", "sprite", "thumb", "_t.mp4", "_p.mp4", "teaser", "trailer"
    )

    /**
     * Parses a JSON payload emitted by the page detector (e.g. `mediaDefinitions`, `sources`,
     * `xplayerSettings`, JSON-LD `VideoObject`, or raw manifest strings) into grouped [MediaCandidate]s.
     */
    fun extractFromPayload(
        tabId: String,
        pageUrl: String,
        pageTitle: String,
        rawPayload: String
    ): List<MediaCandidate> {
        if (rawPayload.isBlank()) return emptyList()
        val unescaped = rawPayload
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\u003D", "=")
            .replace("&amp;", "&")

        val extractedVariants = LinkedHashMap<String, StreamVariant>()
        var detectedTitle = pageTitle
        var detectedDurationSec = 0.0

        val trimmed = unescaped.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            runCatching {
                val parsed = if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONArray(trimmed)
                val meta = ParseMeta(title = detectedTitle, durationSec = detectedDurationSec)
                walkJson(parsed, pageUrl, extractedVariants, meta, depth = 0)
                detectedTitle = meta.title
                detectedDurationSec = meta.durationSec
            }
        }

        // Also scan for standalone signed stream URLs embedded inside inline JS configs or escaped strings
        if (extractedVariants.isEmpty()) {
            mediaUrlRegex.findAll(unescaped).forEach { match ->
                registerVariantUrl(match.value, pageUrl, extractedVariants)
            }
            escapedMediaUrlRegex.findAll(rawPayload).forEach { match ->
                val clean = match.value.replace("\\/", "/").replace("\\u0026", "&")
                registerVariantUrl(clean, pageUrl, extractedVariants)
            }
        }
        if (detectedDurationSec <= 0.0) {
            durationFieldRegex.find(unescaped)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                ?.takeIf { it > 0 && it < 36_000.0 }
                ?.let { detectedDurationSec = it }
        }
        if (detectedTitle.isBlank() || detectedTitle.startsWith("http")) {
            titleFieldRegex.find(unescaped)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.length in 3..120 }
                ?.let { detectedTitle = it }
        }

        if (extractedVariants.isEmpty()) return emptyList()

        val allVariants = extractedVariants.values
            .filterNot { adSkipRegex.containsMatchIn(it.url) }
            .distinctBy { it.url }

        if (allVariants.isEmpty()) return emptyList()

        val mainVariants = allVariants.filterNot { isPreviewUrl(it.url) }
        val previewVariants = allVariants.filter { isPreviewUrl(it.url) }

        val headers = if (pageUrl.isNotBlank()) mapOf("Referer" to pageUrl) else emptyMap()
        val results = mutableListOf<MediaCandidate>()

        if (mainVariants.isNotEmpty()) {
            val sorted = mainVariants.sortedWith(
                compareByDescending<StreamVariant> { it.formatOverride == StreamFormat.HLS || it.formatOverride == StreamFormat.DASH }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bandwidth }
            )
            val best = sorted.first()
            val canonicalKey = buildCanonicalKey(pageUrl, best.url)
            val cleanTitle = sanitizeTitle(detectedTitle, best.formatOverride ?: StreamFormat.DIRECT)
            results.add(
                MediaCandidate(
                    id = "${tabId}_json_${canonicalKey.hashCode()}",
                    url = best.url,
                    title = cleanTitle,
                    mimeType = best.mimeType ?: mimeForFormat(best.formatOverride ?: StreamFormat.DIRECT),
                    format = best.formatOverride ?: StreamFormat.DIRECT,
                    sourcePageUrl = pageUrl,
                    headers = headers,
                    variants = if (sorted.size > 1) sorted else emptyList(),
                    durationSec = detectedDurationSec,
                    width = best.width,
                    height = best.height,
                    isPlaying = true,
                    isShortOrGif = false,
                    source = MediaDetectionSource.JSON_EXTRACTOR,
                    canonicalKey = canonicalKey
                )
            )
        } else if (previewVariants.isNotEmpty()) {
            val first = previewVariants.first()
            results.add(
                MediaCandidate(
                    id = "${tabId}_json_prev_${first.url.hashCode()}",
                    url = first.url,
                    title = sanitizeTitle(detectedTitle, first.formatOverride ?: StreamFormat.DIRECT),
                    mimeType = first.mimeType ?: mimeForFormat(first.formatOverride ?: StreamFormat.DIRECT),
                    format = first.formatOverride ?: StreamFormat.DIRECT,
                    sourcePageUrl = pageUrl,
                    headers = headers,
                    durationSec = detectedDurationSec,
                    height = first.height,
                    isPlaying = false,
                    isShortOrGif = true,
                    source = MediaDetectionSource.JSON_EXTRACTOR,
                    canonicalKey = buildCanonicalKey(pageUrl, first.url)
                )
            )
        }

        return results
    }

    private data class ParseMeta(var title: String, var durationSec: Double)

    private fun walkJson(
        node: Any?,
        pageUrl: String,
        out: MutableMap<String, StreamVariant>,
        meta: ParseMeta,
        depth: Int
    ) {
        if (node == null || depth > 8 || out.size >= 40) return
        when (node) {
            is JSONObject -> {
                val objTitle = node.optString("video_title").ifBlank {
                    node.optString("title").ifBlank { node.optString("name") }
                }
                if (objTitle.isNotBlank() && objTitle.length in 3..120 &&
                    (meta.title.isBlank() || meta.title.startsWith("http"))
                ) {
                    meta.title = objTitle
                }
                val dur = node.optDouble("video_duration", -1.0).takeIf { it > 0 }
                    ?: node.optDouble("duration", -1.0).takeIf { it > 0 }
                if (dur != null && dur > meta.durationSec && dur < 36_000.0) {
                    meta.durationSec = dur
                }

                // Direct source object: { videoUrl/file/src/url/contentUrl, quality/label, format }
                val rawUrl = node.optString("videoUrl").ifBlank {
                    node.optString("contentUrl").ifBlank {
                        node.optString("hls").ifBlank {
                            node.optString("file").ifBlank {
                                node.optString("src").ifBlank {
                                    node.optString("url")
                                }
                            }
                        }
                    }
                }
                val formatHint = node.optString("format").lowercase(Locale.ROOT)
                val qualityHint = when (val q = node.opt("quality")) {
                    is Number -> "${q.toInt()}p"
                    is String -> q.trim()
                    else -> node.optString("label").trim()
                }
                if (rawUrl.isNotBlank() && looksLikeVideoUrlOrFormat(rawUrl, formatHint)) {
                    registerVariantUrl(
                        rawUrl = rawUrl,
                        pageUrl = pageUrl,
                        out = out,
                        qualityHint = qualityHint,
                        formatHint = formatHint
                    )
                }

                // Nested xplayer / flashvars / generic JSON arrays
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val child = node.opt(key)
                    if (child is String) {
                        if (looksLikeVideoUrlOrFormat(child, key.lowercase(Locale.ROOT)) &&
                            (key.contains("hls", true) ||
                                key.contains("dash", true) ||
                                key.contains("mp4", true) ||
                                key.contains("url", true) ||
                                key.contains("fallback", true) ||
                                child.contains(".m3u8", true) ||
                                child.contains(".mpd", true))
                        ) {
                            registerVariantUrl(
                                rawUrl = child,
                                pageUrl = pageUrl,
                                out = out,
                                qualityHint = key,
                                formatHint = key.lowercase(Locale.ROOT)
                            )
                        }
                    } else if (child is JSONObject || child is JSONArray) {
                        walkJson(child, pageUrl, out, meta, depth + 1)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until minOf(node.length(), 40)) {
                    walkJson(node.opt(i), pageUrl, out, meta, depth + 1)
                }
            }
        }
    }

    private fun registerVariantUrl(
        rawUrl: String,
        pageUrl: String,
        out: MutableMap<String, StreamVariant>,
        qualityHint: String = "",
        formatHint: String = ""
    ) {
        val resolved = resolveUrl(pageUrl, rawUrl.trim()) ?: return
        if (!resolved.startsWith("http://", true) && !resolved.startsWith("https://", true)) return
        if (adSkipRegex.containsMatchIn(resolved)) return

        val lower = resolved.lowercase(Locale.ROOT)
        val cleanPath = lower.substringBefore('?').substringBefore('#')
        if (cleanPath.endsWith(".jpg") || cleanPath.endsWith(".jpeg") ||
            cleanPath.endsWith(".png") || cleanPath.endsWith(".webp") ||
            cleanPath.endsWith(".gif") || cleanPath.endsWith(".vtt") ||
            cleanPath.endsWith(".srt") || cleanPath.endsWith(".json") ||
            cleanPath.endsWith(".ts") || cleanPath.endsWith(".m4s")
        ) {
            return
        }

        val format = when {
            cleanPath.endsWith(".m3u8") || lower.contains(".m3u8") || formatHint.contains("hls") -> StreamFormat.HLS
            cleanPath.endsWith(".mpd") || lower.contains(".mpd") || formatHint.contains("dash") -> StreamFormat.DASH
            else -> StreamFormat.DIRECT
        }

        val height = parseHeight(qualityHint).takeIf { it > 0 } ?: parseHeight(resolved)
        val label = when {
            format == StreamFormat.HLS && height > 0 -> "HLS ${height}p"
            format == StreamFormat.HLS -> "HLS Adaptativo"
            format == StreamFormat.DASH && height > 0 -> "DASH ${height}p"
            format == StreamFormat.DASH -> "DASH Adaptativo"
            height > 0 -> "MP4 ${height}p"
            qualityHint.isNotBlank() && qualityHint.length <= 16 -> qualityHint
            else -> "Video directo"
        }

        out.putIfAbsent(
            resolved,
            StreamVariant(
                label = label,
                url = resolved,
                height = height,
                width = if (height > 0) (height * 16) / 9 else 0,
                formatOverride = format,
                mimeType = mimeForFormat(format)
            )
        )
    }

    private fun looksLikeVideoUrlOrFormat(raw: String, formatHint: String): Boolean {
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("blob:")) return false
        if (lower.contains(".m3u8") || lower.contains(".mpd") ||
            lower.contains(".mp4") || lower.contains(".webm")
        ) {
            return true
        }
        return (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("//")) &&
            (formatHint == "hls" || formatHint == "dash" || formatHint == "mp4" ||
                lower.contains("/get_file/") || lower.contains("/video/"))
    }

    private fun isPreviewUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return previewHints.any { lower.contains(it) }
    }

    private fun parseHeight(text: String): Int {
        val direct = qualityRegex.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (direct != null && direct in 144..4320) return direct
        val numericOnly = text.trim().toIntOrNull()
        if (numericOnly != null && numericOnly in listOf(144, 240, 360, 480, 720, 1080, 1440, 2160)) {
            return numericOnly
        }
        return 0
    }

    private fun resolveUrl(baseUrl: String, candidate: String): String? {
        if (candidate.startsWith("http://", true) || candidate.startsWith("https://", true)) return candidate
        if (candidate.startsWith("//")) return "https:$candidate"
        return runCatching { URI(baseUrl).resolve(candidate).toString() }.getOrNull()
    }

    private fun mimeForFormat(format: StreamFormat): String = when (format) {
        StreamFormat.HLS -> "application/vnd.apple.mpegurl"
        StreamFormat.DASH -> "application/dash+xml"
        else -> "video/mp4"
    }

    private fun sanitizeTitle(pageTitle: String, format: StreamFormat): String {
        val clean = pageTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(60).ifBlank { "video_d1dm" }
        val ext = if (format != StreamFormat.DIRECT) "mp4" else "mp4"
        return if (clean.endsWith(".$ext", true)) clean else "$clean.$ext"
    }

    fun buildCanonicalKey(pageUrl: String, streamUrl: String): String {
        val pageHost = runCatching { URI(pageUrl).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
        val pagePath = runCatching { URI(pageUrl).path?.trimEnd('/').orEmpty() }.getOrDefault("")
        return if (pageHost.isNotBlank() && pagePath.length > 1) {
            "$pageHost$pagePath"
        } else {
            streamUrl.substringBefore('?').substringBefore('#')
        }
    }
}
