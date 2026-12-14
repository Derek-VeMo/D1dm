package com.example.engine.browser

import com.example.core.network.CookieBridge
import com.example.core.storage.FileTypeClassifier
import com.example.domain.model.MediaCandidate
import com.example.domain.model.StreamFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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

    private val gifOrJunkHints = listOf(
        "/gif/",
        ".gif",
        "gifv",
        "preview",
        "thumbnail",
        "thumb_",
        "teaser",
        "avatar",
        "preroll",
        "vast"
    )

    fun clearTab(tabId: String) {
        _candidatesByTab.update { it - tabId }
    }

    fun clearShortOrGif(tabId: String) {
        _candidatesByTab.update { current ->
            val filtered = current[tabId].orEmpty().filterNot { it.isShortOrGif }
            if (filtered.isEmpty()) current - tabId else current + (tabId to filtered)
        }
    }

    fun registerExtractedCandidate(tabId: String, candidate: MediaCandidate) {
        upsertCandidate(tabId, candidate, hasPlaybackState = true)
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

        val lowerUrl = url.lowercase(Locale.ROOT)
        val cleanPath = lowerUrl.substringBefore('?').substringBefore('#')
        val ext = cleanPath.substringAfterLast('.', "")
        if (ext in ignoredSegmentExtensions) return null

        val lowerMime = mimeHint?.lowercase(Locale.ROOT).orEmpty()
        if (lowerMime.contains("image/")) return null

        val isMediaExt = ext in mediaExtensions
        val isMediaMime = lowerMime.startsWith("video/") ||
            lowerMime.startsWith("audio/") ||
            lowerMime.contains("mpegurl") ||
            lowerMime.contains("dash+xml")
        val hasManifestHint = lowerUrl.contains(".m3u8") || lowerUrl.contains(".mpd")

        if (!isMediaExt && !isMediaMime && !hasManifestHint) return null

        val format = FileTypeClassifier.detectStreamFormat(url, mimeHint)

        if (!adAlreadyChecked) {
            val resolvedHost = pageHost ?: AdBlocker.extractHostLower(pageUrl)
            if (adBlocker.shouldBlock(url, resolvedHost)) return null
        }

        if (ignoredNoisePatterns.any { lowerUrl.contains(it) }) return null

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
            isShortOrGif = likelyShortOrGif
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
        if (ignoredNoisePatterns.any { lowerUrl.contains(it) }) return null

        val cleanPath = lowerUrl.substringBefore('?').substringBefore('#')
        val ext = cleanPath.substringAfterLast('.', "")
        if (ext in ignoredSegmentExtensions) return null
        if (mimeType?.lowercase(Locale.ROOT)?.startsWith("image/") == true) return null

        val format = FileTypeClassifier.detectStreamFormat(url, mimeType)
        val resolvedMime = when {
            format == StreamFormat.HLS -> "application/vnd.apple.mpegurl"
            format == StreamFormat.DASH -> "application/dash+xml"
            !mimeType.isNullOrBlank() -> mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
            ext in setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav") -> "audio/$ext"
            else -> "video/${ext.ifBlank { "mp4" }}"
        }

        // Classify muted looping videos (GIF replacements), very short < 10s clips, or tiny thumbnails
        val shortDuration = durationSec > 0.0 && durationSec < 10.0 && format == StreamFormat.DIRECT
        val tinyVideo = width in 1..220 && height in 1..220 && format == StreamFormat.DIRECT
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
            isShortOrGif = shortOrGif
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
            val existing = existingList.firstOrNull { it.url == incoming.url }
            val merged = if (existing != null) {
                val resolvedShortOrGif = if (incoming.format != StreamFormat.DIRECT || incoming.durationSec >= 12.0) {
                    incoming.isShortOrGif
                } else {
                    existing.isShortOrGif || incoming.isShortOrGif
                }
                val resolvedPlaying = when {
                    resolvedShortOrGif -> false
                    hasPlaybackState -> incoming.isPlaying
                    else -> existing.isPlaying
                }
                existing.copy(
                    title = if (incoming.title.isNotBlank() && !incoming.title.startsWith("media_d1dm")) incoming.title else existing.title,
                    mimeType = if (existing.mimeType.isBlank()) incoming.mimeType else existing.mimeType,
                    sizeBytes = maxOf(existing.sizeBytes, incoming.sizeBytes),
                    durationSec = if (incoming.durationSec > 0.0) incoming.durationSec else existing.durationSec,
                    width = if (incoming.width > 0) incoming.width else existing.width,
                    height = if (incoming.height > 0) incoming.height else existing.height,
                    isPlaying = resolvedPlaying,
                    isShortOrGif = resolvedShortOrGif
                )
            } else {
                incoming
            }
            resultCandidate = merged
            val sorted = (listOf(merged) + existingList.filterNot { it.url == incoming.url })
                .sortedWith(candidateComparator())
            val mainCapped = sorted.filterNot { it.isShortOrGif }.take(25)
            val shortCapped = sorted.filter { it.isShortOrGif }.take(10)
            current + (tabId to (mainCapped + shortCapped))
        }
        return resultCandidate
    }

    private fun candidateComparator(): Comparator<MediaCandidate> =
        compareBy<MediaCandidate> { it.isShortOrGif }
            .thenByDescending { it.isPlaying }
            .thenByDescending { it.format != StreamFormat.DIRECT }
            .thenByDescending { it.sizeBytes }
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

    val MEDIA_DETECTOR_JS = """
        (function() {
            function hasGifToken(cls) {
                if (!cls || typeof cls !== 'string') return false;
                var c = cls.toLowerCase();
                return c.indexOf('gif') !== -1 || c.indexOf('sticker') !== -1 || c.indexOf('emoji') !== -1 || c.indexOf('avatar') !== -1;
            }

            function isGifContainer(el) {
                return hasGifToken(el.className) || (el.parentElement && hasGifToken(el.parentElement.className));
            }

            function reportEl(el, forcePlaying) {
                if (!el) return;
                var url = el.currentSrc || el.src || el.getAttribute('src');
                if (!url) {
                    var source = el.querySelector && el.querySelector('source');
                    if (source) url = source.src || source.getAttribute('src');
                }
                if (!url || typeof url !== 'string') return;
                if (url.startsWith('blob:') || url.startsWith('data:')) return;
                var mime = el.getAttribute('type') || (el.tagName === 'AUDIO' ? 'audio/mp4' : 'video/mp4');
                var dur = (typeof el.duration === 'number' && isFinite(el.duration)) ? el.duration : 0;
                var w = el.videoWidth || el.clientWidth || 0;
                var h = el.videoHeight || el.clientHeight || 0;
                var hasControls = !!(el.controls || (el.hasAttribute && el.hasAttribute('controls')));
                var loopMuted = !!(el.loop && el.muted) ||
                    (el.muted && el.autoplay && !hasControls && (dur === 0 || dur < 15)) ||
                    (el.muted && !hasControls && dur > 0 && dur < 12) ||
                    isGifContainer(el);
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
                if (url.startsWith('blob:') || url.startsWith('data:')) return;
                if (reportedUrls[url]) return;
                reportedUrls[url] = 1;
                try {
                    window.$BRIDGE_NAME.onMediaDetected(url, mime || '', 0, 0, 0, !!playing, false, '');
                } catch (e) {}
            }

            function scanDom() {
                var nodes = document.querySelectorAll('video, audio');
                for (var i = 0; i < nodes.length && i < 20; i++) {
                    reportEl(nodes[i], false);
                }
            }

            if (!window.__d1dmHooked) {
                window.__d1dmHooked = true;

                var onMediaEvt = function(forcePlay) {
                    return function(e) {
                        var t = e && e.target;
                        if (t && (t.tagName === 'VIDEO' || t.tagName === 'AUDIO')) {
                            reportEl(t, forcePlay);
                        }
                    };
                };
                document.addEventListener('play', onMediaEvt(true), true);
                document.addEventListener('playing', onMediaEvt(true), true);
                document.addEventListener('pause', onMediaEvt(false), true);
                document.addEventListener('loadedmetadata', onMediaEvt(false), true);

                var mediaRe = /\.(m3u8|mpd|mp4|m4a|mp3|webm)(\?|#|$)/i;
                var origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = function() {
                        var url = arguments[0];
                        if (url && typeof url === 'object' && url.url) url = url.url;
                        if (typeof url === 'string' && url.indexOf('.') !== -1 && mediaRe.test(url)) {
                            reportUrl(url, '', false);
                        }
                        return origFetch.apply(this, arguments);
                    };
                }

                var origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(method, url) {
                    if (typeof url === 'string' && url.indexOf('.') !== -1 && mediaRe.test(url)) {
                        reportUrl(url, '', false);
                    }
                    return origOpen.apply(this, arguments);
                };
            }

            scanDom();
        })();
    """.trimIndent()

    val STEALTH_JS = """
        (function() {
            try {
                Object.defineProperty(navigator, 'webdriver', { get: () => undefined });
                Object.defineProperty(navigator, 'languages', { get: () => ['es-ES', 'es', 'en-US', 'en'] });
                Object.defineProperty(navigator, 'plugins', { get: () => [1, 2, 3, 4, 5] });
                if (!window.chrome) {
                    window.chrome = { runtime: {} };
                }
                if (window.MediaSource && typeof window.MediaSource.isTypeSupported === 'function' && !window.__d1dmCodecGuard) {
                    window.__d1dmCodecGuard = true;
                    var origIsSupported = window.MediaSource.isTypeSupported.bind(window.MediaSource);
                    window.MediaSource.isTypeSupported = function(mime) {
                        if (typeof mime === 'string') {
                            var lower = mime.toLowerCase();
                            if (lower.indexOf('av01') !== -1 || lower.indexOf('hev1') !== -1 || lower.indexOf('hvc1') !== -1) {
                                return false;
                            }
                        }
                        return origIsSupported(mime);
                    };
                }
            } catch (e) {}
        })();
    """.trimIndent()
}
