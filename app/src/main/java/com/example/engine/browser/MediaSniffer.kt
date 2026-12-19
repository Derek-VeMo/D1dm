package com.example.engine.browser

import com.example.core.storage.FileTypeClassifier
import com.example.domain.model.MediaCandidate
import com.example.domain.model.MediaDetectionSource
import com.example.domain.model.StreamFormat
import com.example.engine.media.YouTubeExtractor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.Locale

class MediaSniffer(
    private val adBlocker: AdBlocker = AdBlocker()
) {

    private val _candidatesByTab = MutableStateFlow<Map<String, List<MediaCandidate>>>(emptyMap())
    val candidatesByTab: StateFlow<Map<String, List<MediaCandidate>>> = _candidatesByTab.asStateFlow()

    private val mediaExtensions = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "avi", "flv", "3gp",
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav",
        "m3u8", "mpd"
    )

    private val ignoredSegmentExtensions = setOf(
        "ts", "m4s", "vtt", "srt", "key", "gif", "webp", "png", "jpg", "jpeg", "svg", "ico", "lottie", "tgs"
    )

    // Obvious reaction-GIF, sticker, emoji, and tracking spacer sources that should never clutter the list
    private val ignoredNoisePatterns = listOf(
        "giphy.com",
        "tenor.com",
        "gfycat.com",
        "imgflip.com",
        "makeagif.com",
        "tweet_video/",
        "external-preview.redd.it",
        "/stickers/",
        "/sticker/",
        "/emojis/",
        "/emoji/",
        "1x1",
        "blank.mp4",
        "spacer",
        "googlevideo.com/videoplayback"
    )

    private val adVideoNoisePatterns = listOf(
        "/preroll",
        "preroll_",
        "preroll.",
        "/midroll",
        "midroll_",
        "/postroll",
        "postroll_",
        "vast.xml",
        "vmap.xml",
        "/vast/",
        "/vast?",
        "vast=",
        "vpaid",
        "/ad/",
        "/ads/",
        "adserver",
        "adservice",
        "doubleclick",
        "googlesyndication",
        "googleadservices",
        "exoclick",
        "realsrv",
        "magsrv",
        "tsyndicate",
        "trafficjunky",
        "trafficstars",
        "trafficfactory",
        "juicyads",
        "adsterra",
        "popads",
        "strpst",
        "adspyglass"
    )

    private val gifOrJunkHints = listOf(
        "/gif/",
        ".gif",
        "gifv",
        "preview",
        "thumbnail",
        "thumb_",
        "/thumb/",
        "/thumbs/",
        "mediabook",
        "storyboard",
        "hover",
        "sprite",
        "promo",
        "trailer",
        "silent",
        "_180p",
        "_240p",
        "_t.mp4",
        "_p.mp4",
        "teaser",
        "avatar"
    )

    private fun isAdVideoUrl(lowerUrl: String): Boolean {
        return adVideoNoisePatterns.any { lowerUrl.contains(it) }
    }

    private fun isMasterManifestUrl(url: String): Boolean {
        val clean = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return clean.endsWith("master.m3u8") ||
            clean.endsWith("playlist.m3u8") ||
            clean.endsWith("index.m3u8") ||
            clean.endsWith("manifest.mpd")
    }

    private fun findPathEnd(url: String): Int {
        for (i in 0 until url.length) {
            val c = url[i]
            if (c == '?' || c == '#') return i
        }
        return url.length
    }

    private fun extractPathExtension(url: String, pathEnd: Int): String {
        var lastDot = -1
        for (i in pathEnd - 1 downTo 0) {
            val c = url[i]
            if (c == '/') break
            if (c == '.') {
                lastDot = i
                break
            }
        }
        if (lastDot < 0 || lastDot >= pathEnd - 1) return ""
        return url.substring(lastDot + 1, pathEnd)
    }

    private fun isExtensionInSet(ext: String, set: Set<String>): Boolean {
        if (ext.isEmpty()) return false
        val len = ext.length
        for (item in set) {
            if (item.length == len && item.regionMatches(0, ext, 0, len, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun clearTab(tabId: String) {
        _candidatesByTab.update { it - tabId }
    }

    /**
     * Clears detected media when main-frame URL changes, while preserving an extracted YouTube
     * candidate if the navigation is simply a redirect or SPA update for the SAME videoId.
     */
    fun clearTabForNavigation(tabId: String, nextPageUrl: String) {
        val nextVideoId = YouTubeExtractor.extractVideoId(nextPageUrl)
        val nextCanonicalPath = nextPageUrl.substringBefore('?').substringBefore('#').trimEnd('/')
        _candidatesByTab.update { current ->
            val existing = current[tabId].orEmpty()
            if (existing.isEmpty()) return@update current - tabId
            if (nextVideoId != null) {
                val keepYt = existing.filter { it.id == "${tabId}_yt_$nextVideoId" }
                if (keepYt.isNotEmpty()) {
                    return@update current + (tabId to keepYt)
                }
            }
            val keepSamePath = existing.filter { cand ->
                val prevPath = cand.sourcePageUrl.substringBefore('?').substringBefore('#').trimEnd('/')
                prevPath.isNotBlank() && prevPath.equals(nextCanonicalPath, ignoreCase = true)
            }
            if (keepSamePath.isNotEmpty()) current + (tabId to keepSamePath) else current - tabId
        }
    }

    fun clearShortOrGif(tabId: String) {
        _candidatesByTab.update { current ->
            val filtered = current[tabId].orEmpty().filterNot { it.isShortOrGif }
            if (filtered.isEmpty()) current - tabId else current + (tabId to filtered)
        }
    }

    fun registerExtractedCandidate(tabId: String, candidate: MediaCandidate) {
        val resolved = if (candidate.id.contains("_yt_") && candidate.source == MediaDetectionSource.NETWORK) {
            candidate.copy(source = MediaDetectionSource.YOUTUBE_EXTRACTOR)
        } else {
            candidate
        }
        upsertCandidate(tabId, resolved, hasPlaybackState = true)
    }

    fun registerExtractedCandidates(tabId: String, candidates: List<MediaCandidate>) {
        candidates.forEach { candidate ->
            upsertCandidate(tabId, candidate, hasPlaybackState = true)
        }
    }

    fun hasYouTubeCandidate(tabId: String, videoId: String): Boolean {
        return _candidatesByTab.value[tabId].orEmpty().any { it.id == "${tabId}_yt_$videoId" }
    }

    fun inspectRequestUrl(
        tabId: String,
        url: String,
        pageUrl: String,
        pageTitle: String,
        mimeHint: String? = null,
        pageHost: String? = null,
        adAlreadyChecked: Boolean = false
    ): MediaCandidate? {
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        // Cheap rejection before allocating a lowercased copy of potentially long URLs
        val pathEnd = findPathEnd(url)
        val rawExt = extractPathExtension(url, pathEnd)
        if (isExtensionInSet(rawExt, ignoredSegmentExtensions)) return null

        val lowerMime = mimeHint?.lowercase(Locale.ROOT).orEmpty()
        if (lowerMime.contains("image/") ||
            lowerMime.contains("mp2t") ||
            lowerMime.contains("iso.segment")
        ) {
            return null
        }

        val isMediaExt = isExtensionInSet(rawExt, mediaExtensions)
        val isMediaMime = lowerMime.startsWith("video/") ||
            lowerMime.startsWith("audio/") ||
            lowerMime.contains("mpegurl") ||
            lowerMime.contains("dash+xml")

        if (!isMediaExt && !isMediaMime &&
            !url.contains(".m3u8", ignoreCase = true) &&
            !url.contains(".mpd", ignoreCase = true)
        ) {
            return null
        }

        val lowerUrl = url.lowercase(Locale.ROOT)
        val ext = if (rawExt.isEmpty()) "" else rawExt.lowercase(Locale.ROOT)
        val format = FileTypeClassifier.detectStreamFormat(url, mimeHint)

        if (!adAlreadyChecked) {
            val resolvedHost = pageHost ?: AdBlocker.extractHostLower(pageUrl)
            if (adBlocker.shouldBlock(url, resolvedHost)) return null
        }

        if (ignoredNoisePatterns.any { lowerUrl.contains(it) } || isAdVideoUrl(lowerUrl)) return null

        val resolvedMime = when {
            format == StreamFormat.HLS -> "application/vnd.apple.mpegurl"
            format == StreamFormat.DASH -> "application/dash+xml"
            isMediaMime -> lowerMime.substringBefore(';').trim()
            ext in setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav") -> "audio/$ext"
            else -> "video/${ext.ifBlank { "mp4" }}"
        }

        val likelyShortOrGif = format == StreamFormat.DIRECT &&
            gifOrJunkHints.any { lowerUrl.contains(it) }

        val title = buildCandidateTitle(url, pageTitle, format, ext, null)
        val headers = if (pageUrl.isNotBlank()) mapOf("Referer" to pageUrl) else emptyMap()
        val candidate = MediaCandidate(
            id = "${tabId}_${url.hashCode()}",
            url = url,
            title = title,
            mimeType = resolvedMime,
            format = format,
            sourcePageUrl = pageUrl,
            headers = headers,
            isShortOrGif = likelyShortOrGif,
            source = MediaDetectionSource.NETWORK,
            canonicalKey = url.substringBefore('?').substringBefore('#')
        )

        return upsertCandidate(tabId, candidate, hasPlaybackState = false)
    }

    fun registerJsDetectedMedia(
        tabId: String,
        url: String,
        mimeType: String?,
        pageUrl: String,
        pageTitle: String,
        durationSec: Double = 0.0,
        width: Int = 0,
        height: Int = 0,
        isPlaying: Boolean = false,
        isLoopMuted: Boolean = false,
        label: String? = null
    ): MediaCandidate? {
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        val pageHost = AdBlocker.extractHostLower(pageUrl)
        if (adBlocker.shouldBlock(url, pageHost)) return null

        val lowerUrl = url.lowercase(Locale.ROOT)
        if (ignoredNoisePatterns.any { lowerUrl.contains(it) } || isAdVideoUrl(lowerUrl)) return null

        val cleanPath = lowerUrl.substringBefore('?').substringBefore('#')
        val ext = cleanPath.substringAfterLast('.', "")
        if (ext in ignoredSegmentExtensions) return null
        val lowerMime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        if (lowerMime.startsWith("image/") ||
            lowerMime.contains("mp2t") ||
            lowerMime.contains("iso.segment")
        ) {
            return null
        }

        val format = FileTypeClassifier.detectStreamFormat(url, mimeType)
        val resolvedMime = when {
            format == StreamFormat.HLS -> "application/vnd.apple.mpegurl"
            format == StreamFormat.DASH -> "application/dash+xml"
            !mimeType.isNullOrBlank() -> mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
            ext in setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav") -> "audio/$ext"
            else -> "video/${ext.ifBlank { "mp4" }}"
        }

        // Classify muted looping videos (GIF/hover card replacements), short < 18s clips, or small preview thumbnails
        val shortDuration = durationSec > 0.0 && durationSec < 18.0 && format == StreamFormat.DIRECT
        val tinyVideo = width in 1..300 && height in 1..260 && format == StreamFormat.DIRECT
        val gifHint = format == StreamFormat.DIRECT && gifOrJunkHints.any { lowerUrl.contains(it) }
        val shortOrGif = isLoopMuted || shortDuration || tinyVideo || gifHint
        val headers = if (pageUrl.isNotBlank()) mapOf("Referer" to pageUrl) else emptyMap()

        val candidate = MediaCandidate(
            id = "${tabId}_${url.hashCode()}",
            url = url,
            title = buildCandidateTitle(url, pageTitle, format, ext, label),
            mimeType = resolvedMime,
            format = format,
            sourcePageUrl = pageUrl,
            headers = headers,
            durationSec = durationSec,
            width = width,
            height = height,
            isPlaying = if (shortOrGif) false else isPlaying,
            isShortOrGif = shortOrGif,
            source = MediaDetectionSource.PLAYER_HOOK,
            canonicalKey = url.substringBefore('?').substringBefore('#')
        )
        return upsertCandidate(tabId, candidate, hasPlaybackState = true)
    }

    fun updateCandidateMetadata(tabId: String, updated: MediaCandidate) {
        _candidatesByTab.update { current ->
            val list = current[tabId].orEmpty()
            val replaced = list.map { if (it.url == updated.url) updated else it }
                .sortedWith(candidateComparator())
            current + (tabId to replaced)
        }
    }

    private fun upsertCandidate(
        tabId: String,
        incoming: MediaCandidate,
        hasPlaybackState: Boolean
    ): MediaCandidate {
        var resultCandidate = incoming
        _candidatesByTab.update { current ->
            val existingList = current[tabId].orEmpty()
            val existing = existingList.firstOrNull { cand ->
                cand.url == incoming.url ||
                    (incoming.id.contains("_yt_") && cand.id == incoming.id) ||
                    (incoming.source == MediaDetectionSource.JSON_EXTRACTOR &&
                        cand.source == MediaDetectionSource.JSON_EXTRACTOR &&
                        incoming.canonicalKey.isNotBlank() &&
                        cand.canonicalKey == incoming.canonicalKey &&
                        cand.isShortOrGif == incoming.isShortOrGif)
            }
            val merged = if (existing != null) {
                val resolvedShortOrGif = if (incoming.format != StreamFormat.DIRECT || incoming.durationSec >= 20.0) {
                    incoming.isShortOrGif
                } else {
                    existing.isShortOrGif || incoming.isShortOrGif
                }
                val resolvedPlaying = when {
                    resolvedShortOrGif -> false
                    hasPlaybackState -> incoming.isPlaying
                    else -> existing.isPlaying
                }
                val mergedVariants = if (incoming.variants.isNotEmpty() || existing.variants.isNotEmpty()) {
                    (incoming.variants + existing.variants)
                        .distinctBy { it.url }
                        .sortedWith(
                            compareByDescending<com.example.domain.model.StreamVariant> {
                                it.formatOverride == StreamFormat.HLS || it.formatOverride == StreamFormat.DASH
                            }.thenByDescending { it.height }.thenByDescending { it.bandwidth }
                        )
                } else {
                    emptyList()
                }
                val bestSource = when {
                    existing.source == MediaDetectionSource.YOUTUBE_EXTRACTOR ||
                        incoming.source == MediaDetectionSource.YOUTUBE_EXTRACTOR -> MediaDetectionSource.YOUTUBE_EXTRACTOR
                    existing.source == MediaDetectionSource.JSON_EXTRACTOR ||
                        incoming.source == MediaDetectionSource.JSON_EXTRACTOR -> MediaDetectionSource.JSON_EXTRACTOR
                    existing.source == MediaDetectionSource.PLAYER_HOOK ||
                        incoming.source == MediaDetectionSource.PLAYER_HOOK -> MediaDetectionSource.PLAYER_HOOK
                    else -> MediaDetectionSource.NETWORK
                }
                existing.copy(
                    url = if (incoming.variants.size >= existing.variants.size) incoming.url else existing.url,
                    title = if (incoming.title.isNotBlank() && !incoming.title.startsWith("media_d1dm")) incoming.title else existing.title,
                    mimeType = if (existing.mimeType.isBlank()) incoming.mimeType else existing.mimeType,
                    sizeBytes = maxOf(existing.sizeBytes, incoming.sizeBytes),
                    variants = mergedVariants,
                    durationSec = if (incoming.durationSec > 0.0) incoming.durationSec else existing.durationSec,
                    width = if (incoming.width > 0) incoming.width else existing.width,
                    height = if (incoming.height > 0) incoming.height else existing.height,
                    isPlaying = resolvedPlaying,
                    isShortOrGif = resolvedShortOrGif,
                    author = incoming.author.ifBlank { existing.author },
                    source = bestSource,
                    canonicalKey = existing.canonicalKey.ifBlank { incoming.canonicalKey }
                )
            } else {
                incoming
            }
            resultCandidate = merged
            val sorted = (listOf(merged) + existingList.filterNot { it.url == incoming.url || it.id == merged.id })
                .sortedWith(candidateComparator())
            val mainCapped = sorted.filterNot { it.isShortOrGif }.take(25)
            val shortCapped = sorted.filter { it.isShortOrGif }.take(10)
            current + (tabId to (mainCapped + shortCapped))
        }
        return resultCandidate
    }

    private fun candidateComparator(): Comparator<MediaCandidate> =
        compareBy<MediaCandidate> { it.isShortOrGif }
            .thenByDescending { it.id.contains("_yt_") }
            .thenByDescending { it.variants.size > 1 }
            .thenByDescending { it.format != StreamFormat.DIRECT }
            .thenByDescending { isMasterManifestUrl(it.url) }
            .thenByDescending { it.durationSec >= 30.0 }
            .thenByDescending { it.isPlaying }
            .thenByDescending { it.sizeBytes }
            .thenByDescending { it.durationSec }
            .thenByDescending { it.height }
            .thenByDescending { it.detectedAt }

    private fun buildCandidateTitle(
        url: String,
        pageTitle: String,
        format: StreamFormat,
        ext: String,
        label: String?
    ): String {
        val cleanLabel = label?.replace(Regex("""[\\/:*?"<>|]"""), "_")?.trim()?.take(55)
        if (!cleanLabel.isNullOrBlank() && cleanLabel.length >= 3) {
            val suffix = if (format != StreamFormat.DIRECT) "mp4" else ext.ifBlank { "mp4" }
            return if (cleanLabel.endsWith(".$suffix", true)) cleanLabel else "$cleanLabel.$suffix"
        }

        val urlName = FileTypeClassifier.extractFileNameFromUrl(url)
            ?.takeIf {
                it.length in 3..60 &&
                    !it.equals("master.m3u8", true) &&
                    !it.equals("playlist.m3u8", true) &&
                    !it.equals("index.m3u8", true) &&
                    !it.equals("manifest.mpd", true)
            }
        if (urlName != null) {
            return if (format != StreamFormat.DIRECT) {
                urlName.substringBeforeLast('.', urlName) + ".mp4"
            } else {
                urlName
            }
        }
        val cleanPage = pageTitle
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .trim()
            .take(45)
            .ifBlank { "media_d1dm" }
        val finalExt = if (format != StreamFormat.DIRECT) "mp4" else ext.ifBlank { "mp4" }
        return "$cleanPage.$finalExt"
    }
}

object JsBridgeScripts {
    const val BRIDGE_NAME = "D1dmMediaBridge"
    const val PASSWORD_BRIDGE_NAME = "D1dmPasswordBridge"

    val MEDIA_DETECTOR_JS = """
        (function() {
            if (window.__d1dmHooked) return;
            window.__d1dmHooked = true;
            function hasGifToken(cls) {
                if (!cls || typeof cls !== 'string') return false;
                var c = cls.toLowerCase();
                return c.indexOf('gif') !== -1 ||
                    c.indexOf('sticker') !== -1 ||
                    c.indexOf('emoji') !== -1 ||
                    c.indexOf('avatar') !== -1 ||
                    c.indexOf('mediabook') !== -1 ||
                    c.indexOf('storyboard') !== -1 ||
                    c.indexOf('preview') !== -1 ||
                    c.indexOf('thumb') !== -1 ||
                    c.indexOf('hover') !== -1 ||
                    c.indexOf('sprite') !== -1;
            }

            function isGifContainer(el) {
                return hasGifToken(el.className) || (el.parentElement && hasGifToken(el.parentElement.className));
            }

            var adSkipRe = /(doubleclick|googlesyndication|googleadservices|exoclick|realsrv|magsrv|tsyndicate|trafficjunky|trafficstars|trafficfactory|juicyads|adsterra|popads|strpst|adspyglass|preroll|midroll|postroll|vast\.xml|vmap\.xml)/i;

            function reportEl(el, forcePlaying) {
                if (!el) return;
                var url = el.currentSrc || el.src || el.getAttribute('src');
                if (!url) {
                    var source = el.querySelector && el.querySelector('source');
                    if (source) url = source.src || source.getAttribute('src');
                }
                if (!url || typeof url !== 'string') return;
                if (url.startsWith('blob:') || url.startsWith('data:') || adSkipRe.test(url)) return;
                var mime = el.getAttribute('type') || (el.tagName === 'AUDIO' ? 'audio/mp4' : 'video/mp4');
                var dur = (typeof el.duration === 'number' && isFinite(el.duration)) ? el.duration : 0;
                var w = el.videoWidth || el.clientWidth || 0;
                var h = el.videoHeight || el.clientHeight || 0;
                var hasControls = !!(el.controls || (el.hasAttribute && el.hasAttribute('controls')));
                var insideAnchor = !!(el.closest && el.closest('a[href]'));
                var loopMuted = insideAnchor ||
                    isGifContainer(el) ||
                    !!(el.loop && el.muted) ||
                    (el.muted && !hasControls && (dur === 0 || dur < 25)) ||
                    (el.muted && w > 0 && w < 300 && h > 0 && h < 240);
                var playing = !loopMuted && (!!forcePlaying || (!el.paused && !el.ended && el.readyState >= 2));
                var dedupKey = url + '|' + (playing ? '1' : '0') + '|' + (loopMuted ? '1' : '0') + '|' + Math.round(dur);
                if (el.__d1dmLastKey === dedupKey) return;
                el.__d1dmLastKey = dedupKey;
                var label = el.getAttribute('title') || el.getAttribute('aria-label') || el.getAttribute('data-title') || '';
                try {
                    window.$BRIDGE_NAME.onMediaDetected(url, mime, dur, w, h, playing, loopMuted, label);
                } catch (e) {}
            }

            var reportedUrls = window.__d1dmReportedUrls || (window.__d1dmReportedUrls = {});
            function reportUrl(url, mime, playing) {
                if (!url || typeof url !== 'string') return;
                if (url.startsWith('blob:') || url.startsWith('data:') || adSkipRe.test(url)) return;
                var key = url + '|' + (mime || '');
                if (reportedUrls[key]) return;
                reportedUrls[key] = 1;
                try {
                    window.$BRIDGE_NAME.onMediaDetected(url, mime || '', 0, 0, 0, !!playing, false, '');
                } catch (e) {}
            }

            function isMediaContentType(ct) {
                if (!ct || typeof ct !== 'string') return false;
                var c = ct.toLowerCase();
                if (c.indexOf('mp2t') !== -1 || c.indexOf('iso.segment') !== -1 || c.indexOf('image/') !== -1) return false;
                return c.indexOf('mpegurl') !== -1 ||
                    c.indexOf('dash+xml') !== -1 ||
                    c.indexOf('video/') === 0 ||
                    c.indexOf('audio/') === 0;
            }

            var mediaRe = /\.(m3u8|mpd|mp4|m4a|mp3|webm|mkv|mov)(\?|#|$)/i;
            var jsonHintRe = /("mediaDefinitions"|"xplayerSettings"|"videoUrl"|"contentUrl"|flashvars_|\.m3u8|\.mpd)/i;
            var reportedPayloads = window.__d1dmReportedPayloads || (window.__d1dmReportedPayloads = {});

            function reportJsonPayload(payload) {
                try {
                    if (!payload || typeof payload !== 'string' || payload.length < 18 || payload.length > 220000) return;
                    if (!jsonHintRe.test(payload)) return;
                    var sig = payload.length + ':' + payload.slice(0, 64) + ':' + payload.slice(-32);
                    if (reportedPayloads[sig]) return;
                    reportedPayloads[sig] = 1;
                    if (window.$BRIDGE_NAME && typeof window.$BRIDGE_NAME.onJsonMediaPayload === 'function') {
                        window.$BRIDGE_NAME.onJsonMediaPayload(payload);
                    }
                } catch (e) {}
            }

            function scanPerformanceEntries() {
                try {
                    if (!window.performance || typeof window.performance.getEntriesByType !== 'function') return;
                    var entries = window.performance.getEntriesByType('resource');
                    if (!entries) return;
                    for (var i = 0; i < entries.length && i < 200; i++) {
                        var name = entries[i] && entries[i].name;
                        if (typeof name === 'string' && !adSkipRe.test(name)) {
                            if (mediaRe.test(name) || name.indexOf('/get_file/') !== -1) {
                                reportUrl(name, '', false);
                            }
                        }
                    }
                } catch (e) {}
            }

            function scanInlineScriptsAndMeta() {
                try {
                    var isTop = true;
                    try { isTop = (window === window.top); } catch (e) { isTop = false; }
                    if (!isTop) return;

                    var metas = document.querySelectorAll('meta[property^="og:video"], meta[name="twitter:player:stream"]');
                    for (var m = 0; m < metas.length && m < 12; m++) {
                        var content = metas[m].getAttribute('content') || '';
                        if (content && (content.indexOf('http://') === 0 || content.indexOf('https://') === 0)) {
                            reportUrl(content, metas[m].getAttribute('type') || '', false);
                        }
                    }

                    var ldScripts = document.querySelectorAll('script[type="application/ld+json"]');
                    for (var j = 0; j < ldScripts.length && j < 8; j++) {
                        var txt = ldScripts[j].textContent || '';
                        if (txt.indexOf('contentUrl') !== -1 || txt.indexOf('VideoObject') !== -1) {
                            reportJsonPayload(txt);
                        }
                    }

                    var scripts = document.scripts;
                    if (scripts) {
                        for (var i = 0; i < scripts.length && i < 45; i++) {
                            var s = scripts[i];
                            if (s.src) continue;
                            var st = s.textContent || '';
                            if (st.length < 30 || st.length > 220000) continue;
                            if (jsonHintRe.test(st)) {
                                reportJsonPayload(st);
                            }
                        }
                    }
                } catch (e) {}
            }

            function attachDocListeners(doc) {
                try {
                    if (!doc || doc.__d1dmMediaDocHooked) return;
                    doc.__d1dmMediaDocHooked = true;
                    var onMediaEvt = function(forcePlay) {
                        return function(e) {
                            var t = e && e.target;
                            if (t && (t.tagName === 'VIDEO' || t.tagName === 'AUDIO')) {
                                reportEl(t, forcePlay);
                                if (forcePlay) {
                                    scanPerformanceEntries();
                                }
                            }
                        };
                    };
                    doc.addEventListener('play', onMediaEvt(true), true);
                    doc.addEventListener('playing', onMediaEvt(true), true);
                    doc.addEventListener('pause', onMediaEvt(false), true);
                    doc.addEventListener('loadedmetadata', onMediaEvt(false), true);
                    doc.addEventListener('canplay', onMediaEvt(false), true);
                    doc.addEventListener('durationchange', onMediaEvt(false), true);
                    doc.addEventListener('volumechange', onMediaEvt(false), true);
                } catch (e) {}
            }

            function scanDoc(doc) {
                try {
                    if (!doc || !doc.querySelectorAll) return;
                    attachDocListeners(doc);
                    var nodes = doc.querySelectorAll('video, audio');
                    for (var i = 0; i < nodes.length && i < 80; i++) {
                        reportEl(nodes[i], false);
                    }
                    var frames = doc.querySelectorAll('iframe');
                    for (var f = 0; f < frames.length && f < 16; f++) {
                        try {
                            var fDoc = frames[f].contentDocument || (frames[f].contentWindow && frames[f].contentWindow.document);
                            if (fDoc) scanDoc(fDoc);
                        } catch (e) {}
                    }
                } catch (e) {}
            }

            var deepScanDone = false;
            function scanDom(forceDeep) {
                scanDoc(document);
                if (forceDeep || !deepScanDone) {
                    deepScanDone = true;
                    scanPerformanceEntries();
                    scanInlineScriptsAndMeta();
                }
            }

            window.__d1dmForceMediaRescan = function() {
                try {
                    reportedUrls = window.__d1dmReportedUrls = {};
                    reportedPayloads = window.__d1dmReportedPayloads = {};
                    var nodes = document.querySelectorAll('video, audio');
                    for (var i = 0; i < nodes.length && i < 80; i++) {
                        nodes[i].__d1dmLastKey = '';
                    }
                    scanDom(true);
                } catch (e) {}
            };

            attachDocListeners(document);

            var origFetch = window.fetch;
            if (origFetch) {
                window.fetch = function() {
                    var reqArg = arguments[0];
                    var url = (reqArg && typeof reqArg === 'object' && reqArg.url) ? reqArg.url : reqArg;
                    if (typeof url === 'string' && url.indexOf('.') !== -1 && mediaRe.test(url)) {
                        reportUrl(url, '', false);
                    }
                    return origFetch.apply(this, arguments).then(function(resp) {
                        try {
                            if (resp && resp.headers && typeof resp.headers.get === 'function') {
                                var ct = (resp.headers.get('content-type') || '').toLowerCase();
                                var finalUrl = resp.url || url || '';
                                if (finalUrl && isMediaContentType(ct)) {
                                    reportUrl(finalUrl, ct.split(';')[0].trim(), false);
                                } else if (ct.indexOf('json') !== -1 && resp.clone) {
                                    var cl = parseInt(resp.headers.get('content-length') || '0', 10);
                                    if (!cl || cl < 200000) {
                                        resp.clone().text().then(function(txt) {
                                            if (txt && jsonHintRe.test(txt)) {
                                                reportJsonPayload(txt);
                                            }
                                        }).catch(function() {});
                                    }
                                }
                            }
                        } catch (e) {}
                        return resp;
                    });
                };
            }

            var origOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function(method, url) {
                if (typeof url === 'string') {
                    this.__d1dmMediaUrl = url;
                    if (url.indexOf('.') !== -1 && mediaRe.test(url)) {
                        reportUrl(url, '', false);
                    }
                }
                if (!this.__d1dmMediaObs) {
                    this.__d1dmMediaObs = true;
                    this.addEventListener('loadend', function() {
                        try {
                            var ct = ((this.getResponseHeader && this.getResponseHeader('content-type')) || '').toLowerCase();
                            var finalUrl = this.responseURL || this.__d1dmMediaUrl || '';
                            if (finalUrl && (isMediaContentType(ct) || (finalUrl.indexOf('.') !== -1 && mediaRe.test(finalUrl)))) {
                                reportUrl(finalUrl, ct ? ct.split(';')[0].trim() : '', false);
                            } else if ((ct.indexOf('json') !== -1 || ct.indexOf('javascript') !== -1) &&
                                (!this.responseType || this.responseType === 'text') &&
                                typeof this.responseText === 'string' &&
                                this.responseText.length < 200000 &&
                                jsonHintRe.test(this.responseText)
                            ) {
                                reportJsonPayload(this.responseText);
                            }
                        } catch (e) {}
                    });
                }
                return origOpen.apply(this, arguments);
            };

            var scanTimer = null;
            function attachObserver() {
                try {
                    if (window.__d1dmMediaObserver || !window.MutationObserver) return;
                    var rootNode = document.documentElement || document.body;
                    if (!rootNode) return;
                    var obs = new MutationObserver(function() {
                        if (scanTimer) return;
                        scanTimer = setTimeout(function() {
                            scanTimer = null;
                            scanDom(false);
                        }, 1200);
                    });
                    obs.observe(rootNode, { childList: true, subtree: true });
                    window.__d1dmMediaObserver = obs;
                } catch (e) {}
            }
            function onReadyAttach() {
                attachObserver();
                scanDom(true);
            }
            attachObserver();
            if (!window.__d1dmMediaObserver) {
                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', onReadyAttach, { once: true });
                } else {
                    setTimeout(onReadyAttach, 180);
                }
            }
            scanDom(false);
            setTimeout(function() { scanDom(true); }, 1400);
            setTimeout(function() { scanDom(true); }, 3600);
        })();
    """.trimIndent()

    val YOUTUBE_SPA_HOOK_JS = """
        (function() {
            var host = (location.hostname || '').toLowerCase();
            if (host.indexOf('youtube.com') === -1 && host.indexOf('youtu.be') === -1) return;

            function emitYouTubeSnapshot() {
                try {
                    var href = location.href || '';
                    var visitor = '';
                    var jsUrl = '';
                    if (window.ytcfg && window.ytcfg.data_) {
                        visitor = window.ytcfg.data_.VISITOR_DATA || '';
                        jsUrl = window.ytcfg.data_.PLAYER_JS_URL || '';
                    }
                    if (!jsUrl && window.ytplayer && window.ytplayer.web_player_context_config) {
                        jsUrl = window.ytplayer.web_player_context_config.jsUrl || '';
                    }
                    if (jsUrl && jsUrl.indexOf('/') === 0) {
                        jsUrl = 'https://www.youtube.com' + jsUrl;
                    }
                    var playerResp = null;
                    var mp = document.getElementById('movie_player');
                    if (mp && typeof mp.getPlayerResponse === 'function') {
                        playerResp = mp.getPlayerResponse();
                    }
                    if (!playerResp && window.ytInitialPlayerResponse) {
                        playerResp = window.ytInitialPlayerResponse;
                    }
                    var respJson = '';
                    if (playerResp && playerResp.streamingData) {
                        respJson = JSON.stringify(playerResp);
                    }
                    var sig = href + '|' + (respJson ? respJson.length : 0);
                    if (window.__d1dmLastYtSig === sig) return;
                    window.__d1dmLastYtSig = sig;
                    window.$BRIDGE_NAME.onYouTubeState(href, visitor, respJson, jsUrl);
                } catch (e) {}
            }

            window.__d1dmEmitYouTubeSnapshot = emitYouTubeSnapshot;

            if (!window.__d1dmYtHooked) {
                window.__d1dmYtHooked = true;
                var notifyDelayed = function() {
                    setTimeout(emitYouTubeSnapshot, 180);
                    setTimeout(emitYouTubeSnapshot, 900);
                };
                var wrapHistory = function(fnName) {
                    var orig = history[fnName];
                    if (typeof orig === 'function') {
                        history[fnName] = function() {
                            var res = orig.apply(this, arguments);
                            notifyDelayed();
                            return res;
                        };
                    }
                };
                wrapHistory('pushState');
                wrapHistory('replaceState');
                window.addEventListener('popstate', notifyDelayed);
                window.addEventListener('yt-navigate-finish', notifyDelayed);
                document.addEventListener('yt-navigate-finish', notifyDelayed);
                document.addEventListener('play', function(e) {
                    if (e && e.target && e.target.tagName === 'VIDEO') {
                        emitYouTubeSnapshot();
                    }
                }, true);
            }
            emitYouTubeSnapshot();
        })();
    """.trimIndent()

    val PASSWORD_AUTOFILL_JS = """
        (function() {
            function isVisible(el) {
                if (!el || el.disabled || el.readOnly) return false;
                var style = window.getComputedStyle(el);
                if (!style || style.display === 'none' || style.visibility === 'hidden') return false;
                var rect = el.getBoundingClientRect();
                return rect.width > 0 && rect.height > 0;
            }

            function findUsernameForPassword(passEl) {
                var scope = (passEl && passEl.form) || document;
                var inputs = scope.querySelectorAll('input');
                var candidate = null;
                for (var i = 0; i < inputs.length; i++) {
                    var inp = inputs[i];
                    if (inp === passEl) break;
                    var type = (inp.type || 'text').toLowerCase();
                    if (type === 'text' || type === 'email' || type === 'tel') {
                        if (isVisible(inp) || (inp.value && inp.value.trim().length > 0)) {
                            candidate = inp;
                        }
                    }
                }
                if (!candidate && scope !== document) {
                    var docInputs = document.querySelectorAll('input[type="email"], input[autocomplete*="username"], input[name*="user"], input[name*="email"], input[name*="login"], input[type="text"]');
                    for (var j = 0; j < docInputs.length; j++) {
                        if (isVisible(docInputs[j]) || (docInputs[j].value && docInputs[j].value.trim().length > 0)) {
                            candidate = docInputs[j];
                            break;
                        }
                    }
                }
                return candidate;
            }

            function scanLoginForms() {
                try {
                    var passFields = document.querySelectorAll('input[type="password"]');
                    var hasLogin = false;
                    for (var i = 0; i < passFields.length; i++) {
                        if (isVisible(passFields[i])) {
                            hasLogin = true;
                            break;
                        }
                    }
                    window.$PASSWORD_BRIDGE_NAME.onLoginFormState(location.href || '', hasLogin);
                } catch (e) {}
            }

            function captureCredentialsFromContainer(container) {
                try {
                    var root = container || document;
                    var passEl = root.querySelector('input[type="password"]');
                    if (!passEl || !passEl.value) {
                        var allPass = document.querySelectorAll('input[type="password"]');
                        for (var i = 0; i < allPass.length; i++) {
                            if (allPass[i].value && allPass[i].value.length > 0) {
                                passEl = allPass[i];
                                break;
                            }
                        }
                    }
                    if (!passEl || !passEl.value || passEl.value.length === 0) return;
                    var userEl = findUsernameForPassword(passEl);
                    var username = userEl ? (userEl.value || '').trim() : '';
                    var password = passEl.value || '';
                    if (password.length > 0) {
                        window.__d1dmPendingCreds = {
                            url: location.href || '',
                            title: document.title || '',
                            username: username,
                            password: password,
                            ts: Date.now()
                        };
                    }
                } catch (e) {}
            }

            function flushPendingCredentials() {
                var c = window.__d1dmPendingCreds;
                if (!c || !c.password) return;
                window.__d1dmPendingCreds = null;
                try {
                    window.$PASSWORD_BRIDGE_NAME.onCredentialsSubmitted(
                        c.url || location.href || '',
                        c.title || document.title || '',
                        c.username || '',
                        c.password
                    );
                } catch (e) {}
            }

            if (!window.__d1dmPwHooked) {
                window.__d1dmPwHooked = true;

                document.addEventListener('submit', function(e) {
                    captureCredentialsFromContainer(e.target);
                    flushPendingCredentials();
                }, true);

                document.addEventListener('input', function(e) {
                    var t = e.target;
                    if (t && t.tagName === 'INPUT') {
                        var type = (t.type || '').toLowerCase();
                        if (type === 'password' || type === 'email' || type === 'text') {
                            captureCredentialsFromContainer(t.form || document);
                        }
                    }
                }, true);

                document.addEventListener('click', function(e) {
                    var btn = e.target && e.target.closest && e.target.closest('button, input[type="submit"], [role="button"]');
                    if (btn) {
                        captureCredentialsFromContainer(btn.form || document);
                        if (window.__d1dmPendingCreds && window.__d1dmPendingCreds.password) {
                            setTimeout(flushPendingCredentials, 350);
                        }
                    }
                }, true);

                document.addEventListener('keydown', function(e) {
                    if (e.key === 'Enter' && e.target && e.target.tagName === 'INPUT') {
                        captureCredentialsFromContainer(e.target.form || document);
                        if (window.__d1dmPendingCreds && window.__d1dmPendingCreds.password) {
                            setTimeout(flushPendingCredentials, 350);
                        }
                    }
                }, true);

                document.addEventListener('focusin', function(e) {
                    var t = e.target;
                    if (t && t.tagName === 'INPUT') {
                        var type = (t.type || 'text').toLowerCase();
                        if (type === 'password' || type === 'email' || type === 'text') {
                            scanLoginForms();
                        }
                    }
                }, true);

                if (window.MutationObserver) {
                    var pwTimer = null;
                    var obs = new MutationObserver(function() {
                        if (pwTimer) return;
                        pwTimer = setTimeout(function() {
                            pwTimer = null;
                            scanLoginForms();
                        }, 450);
                    });
                    var rootNode = document.documentElement || document.body;
                    if (rootNode) obs.observe(rootNode, { childList: true, subtree: true });
                }
            }

            scanLoginForms();
        })();
    """.trimIndent()

    fun buildFillCredentialsJs(username: String, password: String): String {
        val userJson = JSONObject.quote(username)
        val passJson = JSONObject.quote(password)
        return """
            (function() {
                var userVal = $userJson;
                var passVal = $passJson;
                function setNativeValue(el, value) {
                    if (!el) return;
                    var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
                    var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
                    if (desc && desc.set) {
                        desc.set.call(el, value);
                    } else {
                        el.value = value;
                    }
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                }
                function isVis(el) {
                    if (!el || el.disabled || el.readOnly) return false;
                    var s = window.getComputedStyle(el);
                    if (!s || s.display === 'none' || s.visibility === 'hidden') return false;
                    var r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0;
                }
                var passFields = document.querySelectorAll('input[type="password"]');
                var targetPass = null;
                for (var i = 0; i < passFields.length; i++) {
                    if (isVis(passFields[i])) {
                        targetPass = passFields[i];
                        break;
                    }
                }
                var targetUser = null;
                var scope = (targetPass && targetPass.form) || document;
                var inputs = scope.querySelectorAll('input');
                for (var j = 0; j < inputs.length; j++) {
                    var inp = inputs[j];
                    if (targetPass && inp === targetPass) break;
                    var t = (inp.type || 'text').toLowerCase();
                    if ((t === 'email' || t === 'text' || t === 'tel') && isVis(inp)) {
                        targetUser = inp;
                    }
                }
                if (!targetUser) {
                    var fallbacks = document.querySelectorAll('input[type="email"], input[autocomplete*="username"], input[name*="user"], input[name*="email"], input[name*="login"], input[type="text"]');
                    for (var k = 0; k < fallbacks.length; k++) {
                        if (isVis(fallbacks[k])) {
                            targetUser = fallbacks[k];
                            break;
                        }
                    }
                }
                if (targetUser && userVal) setNativeValue(targetUser, userVal);
                if (targetPass && passVal) setNativeValue(targetPass, passVal);
            })();
        """.trimIndent()
    }

    val STEALTH_JS = """
        (function() {
            if (window.__d1dmStealthApplied) return;
            window.__d1dmStealthApplied = true;
            try {
                Object.defineProperty(navigator, 'webdriver', { get: function() { return undefined; }, configurable: true });
            } catch (e) {}
            try {
                Object.defineProperty(navigator, 'languages', { get: function() { return ['es-ES', 'es', 'en-US', 'en']; }, configurable: true });
            } catch (e) {}
            try {
                Object.defineProperty(navigator, 'plugins', { get: function() { return [1, 2, 3, 4, 5]; }, configurable: true });
            } catch (e) {}
            try {
                if (!window.chrome) {
                    window.chrome = { runtime: {} };
                }
            } catch (e) {}
        })();
    """.trimIndent()

    // Kept as a safe no-op: mutating layout/viewport/scroll from JS caused page rendering glitches.
    val MOBILE_LAYOUT_GUARD_JS = """
        (function() {
            window.__d1dmClampMobileLayout = function() {};
        })();
    """.trimIndent()

    val REMOVE_MOBILE_LAYOUT_GUARD_JS = """
        (function() {
            try {
                var st = document.getElementById('__d1dm_mobile_fit');
                if (st && st.parentNode) st.parentNode.removeChild(st);
            } catch (e) {}
        })();
    """.trimIndent()
}
