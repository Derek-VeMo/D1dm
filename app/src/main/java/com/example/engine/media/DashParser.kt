package com.example.engine.media

import com.example.domain.model.StreamVariant
import com.example.domain.model.SubtitleTrack
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

data class DashTrack(
    val id: String,
    val isVideo: Boolean,
    val isAudio: Boolean,
    val bandwidth: Long,
    val width: Int,
    val height: Int,
    val codecs: String?,
    val mimeType: String?,
    val initUrl: String?,
    val segmentUrls: List<String>
)

data class DashManifest(
    val manifestUrl: String,
    val durationSec: Double,
    val videoTracks: List<DashTrack>,
    val audioTracks: List<DashTrack>,
    val subtitleTracks: List<SubtitleTrack> = emptyList()
) {
    fun toStreamVariants(): List<StreamVariant> {
        val bestAudio = audioTracks.maxByOrNull { it.bandwidth }
        val videoVariants = videoTracks
            .sortedWith(compareByDescending<DashTrack> { it.height }.thenByDescending { it.bandwidth })
            .map { vt ->
                val label = buildString {
                    if (vt.height > 0) append("${vt.height}p") else append("Video")
                    if (vt.bandwidth > 0) {
                        append(" • ")
                        val mbps = vt.bandwidth / 1_000_000.0
                        append(if (mbps >= 1.0) String.format("%.1f Mbps", mbps) else "${vt.bandwidth / 1000} kbps")
                    }
                }
                StreamVariant(
                    label = label,
                    url = vt.id,
                    bandwidth = vt.bandwidth,
                    width = vt.width,
                    height = vt.height,
                    codecs = vt.codecs,
                    isAudioOnly = false,
                    audioUrl = bestAudio?.id
                )
            }
        val audioVariants = audioTracks
            .sortedByDescending { it.bandwidth }
            .map { at ->
                StreamVariant(
                    label = "Solo audio • ${at.bandwidth / 1000} kbps",
                    url = at.id,
                    bandwidth = at.bandwidth,
                    width = 0,
                    height = 0,
                    codecs = at.codecs,
                    isAudioOnly = true,
                    audioUrl = at.id
                )
            }
        return videoVariants + audioVariants
    }
}

object DashParser {

    private data class SegmentTemplateInfo(
        val media: String? = null,
        val initialization: String? = null,
        val timescale: Long = 1L,
        val duration: Long = 0L,
        val startNumber: Long = 1L,
        val timeline: List<TimelineEntry> = emptyList()
    )

    private data class TimelineEntry(
        val t: Long?,
        val d: Long,
        val r: Int
    )

    private val drmSchemeUuids = setOf(
        "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", // Widevine
        "9a04f079-9840-4286-ab92-e65be0885f95", // PlayReady
        "94ce86fb-07ff-4f43-adb8-93d2fa968ca2"  // FairPlay
    )

    fun parse(manifestUrl: String, xmlContent: String): DashManifest {
        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(InputSource(StringReader(xmlContent)))
        val root = doc.documentElement

        val durationSec = parseIsoDurationSeconds(root.getAttribute("mediaPresentationDuration"))
        checkContentProtection(root)

        val mpdBaseUrl = directChildText(root, "BaseURL")?.let { resolveUrl(manifestUrl, it) } ?: manifestUrl

        val videoTracks = mutableListOf<DashTrack>()
        val audioTracks = mutableListOf<DashTrack>()
        val subtitleTracks = mutableListOf<SubtitleTrack>()

        val periods = directChildren(root, "Period")
        for (period in periods) {
            checkContentProtection(period)
            val periodBase = directChildText(period, "BaseURL")?.let { resolveUrl(mpdBaseUrl, it) } ?: mpdBaseUrl

            for (adaptation in directChildren(period, "AdaptationSet")) {
                checkContentProtection(adaptation)
                val adaptationBase = directChildText(adaptation, "BaseURL")?.let { resolveUrl(periodBase, it) } ?: periodBase
                val contentType = adaptation.getAttribute("contentType").ifBlank { null }
                val adaptationMime = adaptation.getAttribute("mimeType").ifBlank { null }
                val lang = adaptation.getAttribute("lang").ifBlank { "" }
                val adaptationTemplate = parseSegmentTemplate(directChildren(adaptation, "SegmentTemplate").firstOrNull())

                for (rep in directChildren(adaptation, "Representation")) {
                    checkContentProtection(rep)
                    val repId = rep.getAttribute("id").ifBlank { "rep_${videoTracks.size + audioTracks.size}" }
                    val bandwidth = rep.getAttribute("bandwidth").toLongOrNull() ?: 0L
                    val width = rep.getAttribute("width").toIntOrNull() ?: 0
                    val height = rep.getAttribute("height").toIntOrNull() ?: 0
                    val codecs = rep.getAttribute("codecs").ifBlank { null }
                    val repMime = rep.getAttribute("mimeType").ifBlank { null } ?: adaptationMime
                    val repBase = directChildText(rep, "BaseURL")?.let { resolveUrl(adaptationBase, it) }

                    val isTextSubtitle = contentType.equals("text", true) ||
                        repMime?.contains("vtt", true) == true ||
                        repMime?.contains("ttml", true) == true ||
                        repMime?.contains("subrip", true) == true
                    if (isTextSubtitle && !repBase.isNullOrBlank()) {
                        subtitleTracks.add(
                            SubtitleTrack(
                                label = lang.uppercase().ifBlank { repId },
                                languageCode = lang,
                                url = repBase,
                                mimeType = repMime ?: "text/vtt"
                            )
                        )
                        continue
                    }

                    val repTemplate = parseSegmentTemplate(directChildren(rep, "SegmentTemplate").firstOrNull())
                    val mergedTemplate = mergeTemplates(adaptationTemplate, repTemplate)

                    val segListEl = directChildren(rep, "SegmentList").firstOrNull()
                    val explicitInit = segListEl?.let { sl ->
                        directChildren(sl, "Initialization").firstOrNull()
                            ?.getAttribute("sourceURL")
                            ?.takeIf { it.isNotBlank() }
                            ?.let { resolveUrl(repBase ?: adaptationBase, it) }
                    }
                    val segmentListUrls = segListEl?.let { sl ->
                        directChildren(sl, "SegmentURL")
                            .mapNotNull { it.getAttribute("media").takeIf { m -> m.isNotBlank() } }
                            .map { resolveUrl(repBase ?: adaptationBase, it) }
                    }.orEmpty()

                    val effectiveBase = repBase ?: adaptationBase
                    val (initResolved, segmentsResolved) = resolveTrackUrls(
                        effectiveBase = effectiveBase,
                        repId = repId,
                        bandwidth = bandwidth,
                        durationSec = durationSec,
                        template = mergedTemplate,
                        directBaseUrl = repBase,
                        explicitInit = explicitInit,
                        segmentList = segmentListUrls
                    )

                    val isVideo = contentType.equals("video", true) ||
                        repMime?.startsWith("video/", true) == true ||
                        height > 0
                    val isAudio = !isVideo && (
                        contentType.equals("audio", true) ||
                            repMime?.startsWith("audio/", true) == true
                        )

                    if (segmentsResolved.isNotEmpty()) {
                        val track = DashTrack(
                            id = repId,
                            isVideo = isVideo,
                            isAudio = isAudio,
                            bandwidth = bandwidth,
                            width = width,
                            height = height,
                            codecs = codecs,
                            mimeType = repMime,
                            initUrl = initResolved,
                            segmentUrls = segmentsResolved
                        )
                        if (isVideo) videoTracks.add(track) else if (isAudio) audioTracks.add(track)
                    }
                }
            }
        }

        return DashManifest(
            manifestUrl = manifestUrl,
            durationSec = durationSec,
            videoTracks = videoTracks,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks.distinctBy { it.url }
        )
    }

    private fun checkContentProtection(element: Element) {
        for (cp in directChildren(element, "ContentProtection")) {
            val scheme = cp.getAttribute("schemeIdUri").lowercase()
            if (drmSchemeUuids.any { scheme.contains(it) }) {
                throw DrmProtectedStreamException("El stream DASH está protegido con DRM y no se puede descargar")
            }
        }
    }

    private fun parseSegmentTemplate(el: Element?): SegmentTemplateInfo? {
        if (el == null) return null
        val timelineEl = directChildren(el, "SegmentTimeline").firstOrNull()
        val timeline = timelineEl?.let { tl ->
            directChildren(tl, "S").mapNotNull { s ->
                val d = s.getAttribute("d").toLongOrNull() ?: 0L
                val t = s.getAttribute("t").toLongOrNull()
                val r = s.getAttribute("r").toIntOrNull() ?: 0
                if (d > 0L) TimelineEntry(t = t, d = d, r = r) else null
            }
        }.orEmpty()

        return SegmentTemplateInfo(
            media = el.getAttribute("media").ifBlank { null },
            initialization = el.getAttribute("initialization").ifBlank { null },
            timescale = el.getAttribute("timescale").toLongOrNull() ?: 1L,
            duration = el.getAttribute("duration").toLongOrNull() ?: 0L,
            startNumber = el.getAttribute("startNumber").toLongOrNull() ?: 1L,
            timeline = timeline
        )
    }

    private fun directChildren(parent: Element, tagName: String): List<Element> {
        val list = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName.equals(tagName, ignoreCase = true)) {
                list.add(node)
            }
        }
        return list
    }

    private fun directChildText(parent: Element, tagName: String): String? =
        directChildren(parent, tagName).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun mergeTemplates(parent: SegmentTemplateInfo?, child: SegmentTemplateInfo?): SegmentTemplateInfo? {
        if (parent == null) return child
        if (child == null) return parent
        return SegmentTemplateInfo(
            media = child.media ?: parent.media,
            initialization = child.initialization ?: parent.initialization,
            timescale = if (child.timescale != 1L) child.timescale else parent.timescale,
            duration = if (child.duration > 0L) child.duration else parent.duration,
            startNumber = if (child.startNumber != 1L) child.startNumber else parent.startNumber,
            timeline = child.timeline.ifEmpty { parent.timeline }
        )
    }

    private fun resolveTrackUrls(
        effectiveBase: String,
        repId: String,
        bandwidth: Long,
        durationSec: Double,
        template: SegmentTemplateInfo?,
        directBaseUrl: String?,
        explicitInit: String?,
        segmentList: List<String>
    ): Pair<String?, List<String>> {
        if (segmentList.isNotEmpty()) {
            return explicitInit to segmentList
        }

        if (template != null && !template.media.isNullOrBlank()) {
            val initUrl = template.initialization?.let {
                resolveUrl(effectiveBase, expandTemplate(it, repId, bandwidth, 0L, 0L))
            }
            val segments = mutableListOf<String>()
            if (template.timeline.isNotEmpty()) {
                var currentNumber = template.startNumber
                var currentTime = template.timeline.first().t ?: 0L
                for (entry in template.timeline) {
                    if (entry.t != null) currentTime = entry.t
                    val repeats = entry.r.coerceAtLeast(0)
                    for (step in 0..repeats) {
                        val expanded = expandTemplate(template.media, repId, bandwidth, currentNumber, currentTime)
                        segments.add(resolveUrl(effectiveBase, expanded))
                        currentNumber++
                        currentTime += entry.d
                    }
                }
            } else if (template.duration > 0L && durationSec > 0.0) {
                val segDurationSec = template.duration.toDouble() / template.timescale.coerceAtLeast(1L)
                val count = kotlin.math.ceil(durationSec / segDurationSec).toInt().coerceIn(1, 10_000)
                for (idx in 0 until count) {
                    val number = template.startNumber + idx
                    val time = idx.toLong() * template.duration
                    val expanded = expandTemplate(template.media, repId, bandwidth, number, time)
                    segments.add(resolveUrl(effectiveBase, expanded))
                }
            }
            return initUrl to segments
        }

        if (!directBaseUrl.isNullOrBlank()) {
            return null to listOf(directBaseUrl)
        }

        return null to emptyList()
    }

    private fun expandTemplate(
        pattern: String,
        repId: String,
        bandwidth: Long,
        number: Long,
        time: Long
    ): String {
        var out = pattern
            .replace("\$RepresentationID\$", repId)
            .replace("\$Bandwidth\$", bandwidth.toString())
            .replace("\$Number\$", number.toString())
            .replace("\$Time\$", time.toString())

        val formattedNumber = Regex("\\\$Number%0(\\d+)d\\\$")
        out = formattedNumber.replace(out) { m ->
            val width = m.groupValues[1].toIntOrNull() ?: 1
            number.toString().padStart(width, '0')
        }
        return out
    }

    fun parseIsoDurationSeconds(iso: String?): Double {
        if (iso.isNullOrBlank()) return 0.0
        val regex = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""")
        val match = regex.find(iso) ?: return 0.0
        val h = match.groupValues[1].toDoubleOrNull() ?: 0.0
        val m = match.groupValues[2].toDoubleOrNull() ?: 0.0
        val s = match.groupValues[3].toDoubleOrNull() ?: 0.0
        return h * 3600.0 + m * 60.0 + s
    }

    private fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
        if (relativeOrAbsolute.startsWith("http://", true) ||
            relativeOrAbsolute.startsWith("https://", true)
        ) {
            return relativeOrAbsolute
        }
        return runCatching { URI(baseUrl).resolve(relativeOrAbsolute).toString() }
            .getOrDefault(relativeOrAbsolute)
    }
}
