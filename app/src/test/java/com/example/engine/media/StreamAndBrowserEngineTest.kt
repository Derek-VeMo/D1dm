package com.example.engine.media

import com.example.engine.browser.AdBlocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamAndBrowserEngineTest {

    @Test
    fun `hlsParser extracts variants from master playlist and resolves relative URLs`() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",URI="audio/eng.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,CODECS="avc1.4d401f",AUDIO="aac"
            720p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080,CODECS="avc1.640028",AUDIO="aac"
            1080p/index.m3u8
        """.trimIndent()

        val result = HlsParser.parse("https://cdn.example.com/videos/master.m3u8", master)
        assertTrue(result is HlsParseResult.Master)
        val variants = (result as HlsParseResult.Master).variants
        assertEquals(2, variants.size)
        assertEquals(1080, variants[0].height)
        assertEquals("https://cdn.example.com/videos/1080p/index.m3u8", variants[0].url)
        assertEquals("https://cdn.example.com/videos/audio/eng.m3u8", variants[0].audioUrl)
    }

    @Test(expected = DrmProtectedStreamException::class)
    fun `hlsParser rejects SAMPLE-AES DRM protected playlist`() {
        val drmPlaylist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://keyserver"
            #EXTINF:6.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        HlsParser.parse("https://cdn.example.com/drm.m3u8", drmPlaylist)
    }

    @Test
    fun `dashParser parses SegmentTemplate timeline into video and audio tracks`() {
        val mpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD mediaPresentationDuration="PT10S">
              <Period>
                <AdaptationSet contentType="video" mimeType="video/mp4">
                  <SegmentTemplate timescale="1000" initialization="init-${'$'}RepresentationID${'$'}.mp4" media="chunk-${'$'}RepresentationID${'$'}-${'$'}Number%03d${'$'}.m4s" startNumber="1">
                    <SegmentTimeline>
                      <S t="0" d="5000" r="1"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v720" bandwidth="2000000" width="1280" height="720" codecs="avc1.4d401f"/>
                </AdaptationSet>
                <AdaptationSet contentType="audio" mimeType="audio/mp4">
                  <SegmentTemplate timescale="1000" initialization="init-a.mp4" media="chunk-a-${'$'}Number${'$'}.m4s" startNumber="1" duration="5000"/>
                  <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val manifest = DashParser.parse("https://cdn.example.com/stream/manifest.mpd", mpd)
        assertEquals(1, manifest.videoTracks.size)
        assertEquals(1, manifest.audioTracks.size)
        val v = manifest.videoTracks.first()
        assertEquals("https://cdn.example.com/stream/init-v720.mp4", v.initUrl)
        assertEquals(
            listOf(
                "https://cdn.example.com/stream/chunk-v720-001.m4s",
                "https://cdn.example.com/stream/chunk-v720-002.m4s"
            ),
            v.segmentUrls
        )
        val a = manifest.audioTracks.first()
        assertEquals(2, a.segmentUrls.size)
    }

    @Test(expected = DrmProtectedStreamException::class)
    fun `dashParser rejects Widevine DRM manifests`() {
        val drmMpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD mediaPresentationDuration="PT10S">
              <Period>
                <AdaptationSet contentType="video">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="v1" bandwidth="1000000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        DashParser.parse("https://cdn.example.com/drm.mpd", drmMpd)
    }

    @Test
    fun `adBlocker blocks ad domains, ad subdomains, and ad paths while allowing clean sites`() {
        val blocker = AdBlocker()
        assertTrue(blocker.shouldBlock("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", "example.com"))
        assertTrue(blocker.shouldBlock("https://sub.doubleclick.net/pixel", "example.com"))
        assertTrue(blocker.shouldBlock("https://adservice.google.es/adsid/integrator.js", "google.es"))
        assertTrue(blocker.shouldBlock("https://www.google.com/aclk?sa=l&ai=xyz", "www.google.com"))
        assertTrue(blocker.shouldBlock("https://ads.somepublisher.com/banner.js", "somepublisher.com"))
        assertTrue(blocker.shouldBlock("https://ad2.cdn.somepublisher.com/script.js", "somepublisher.com"))
        assertTrue(blocker.shouldBlock("https://track.anysite.io/collect", "anysite.io"))
        assertTrue(blocker.shouldBlock("https://example.com/ads.js", "example.com"))
        assertFalse(blocker.shouldBlock("https://duckduckgo.com/?q=kotlin", "duckduckgo.com"))
        assertFalse(blocker.shouldBlock("https://www.youtube.com/", "www.youtube.com"))
        assertFalse(blocker.shouldBlock("https://m.youtube.com/watch?v=dQw4w9WgXcQ", "m.youtube.com"))
        assertFalse(blocker.shouldBlock("https://rr1---sn-4g5e6ns7.googlevideo.com/videoplayback?expire=123", "m.youtube.com"))
        assertFalse(blocker.shouldBlock("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", "m.youtube.com"))
        assertTrue(blocker.shouldBlock("https://www.youtube.com/pagead/adview", "www.youtube.com"))
        assertFalse(blocker.shouldBlock("https://example.com/downloads/movie.mp4", "example.com"))
        assertFalse(blocker.shouldBlock("https://example.com/threads/123", "example.com"))
        assertFalse(blocker.shouldBlock("https://cdn.example.com/video.mp4", "example.com"))
    }

    @Test
    fun `mediaSniffer prioritizes active playing videos, drops GIF noise, and supports clearing`() {
        val sniffer = com.example.engine.browser.MediaSniffer(AdBlocker())
        // Reaction-GIF CDNs & tweet_video GIFs should be dropped completely
        sniffer.registerJsDetectedMedia(
            tabId = "t1",
            url = "https://media.giphy.com/media/abc/giphy.mp4",
            mimeType = "video/mp4",
            pageUrl = "https://example.com",
            pageTitle = "Example",
            durationSec = 2.5,
            width = 320,
            height = 240,
            isPlaying = true,
            isLoopMuted = true,
            label = "giphy"
        )
        sniffer.inspectRequestUrl(
            tabId = "t1",
            url = "https://video.twimg.com/tweet_video/abc123.mp4",
            pageUrl = "https://x.com",
            pageTitle = "X",
            mimeHint = "video/mp4"
        )
        // Site-hosted muted looping clip -> kept only in secondary short/GIF bucket
        sniffer.registerJsDetectedMedia(
            tabId = "t1",
            url = "https://cdn.example.com/clips/reaction_loop.mp4",
            mimeType = "video/mp4",
            pageUrl = "https://example.com",
            pageTitle = "Example",
            durationSec = 3.0,
            width = 320,
            height = 240,
            isPlaying = false,
            isLoopMuted = true,
            label = "loop"
        )
        // Actual main playing video
        sniffer.registerJsDetectedMedia(
            tabId = "t1",
            url = "https://cdn.example.com/streams/movie_1080p.mp4",
            mimeType = "video/mp4",
            pageUrl = "https://example.com",
            pageTitle = "Movie Page",
            durationSec = 720.0,
            width = 1920,
            height = 1080,
            isPlaying = true,
            isLoopMuted = false,
            label = "Película Principal"
        )
        // Ad video should be rejected completely
        sniffer.inspectRequestUrl(
            tabId = "t1",
            url = "https://ads.doubleclick.net/preroll.mp4",
            pageUrl = "https://example.com",
            pageTitle = "Movie Page",
            mimeHint = "video/mp4"
        )

        val list = sniffer.candidatesByTab.value["t1"].orEmpty()
        assertEquals(2, list.size)
        assertTrue(list[0].isPlaying)
        assertFalse(list[0].isShortOrGif)
        assertEquals("1080p", list[0].qualityBadge)
        assertEquals("12:00", list[0].durationBadge)
        assertTrue(list[1].isShortOrGif)

        // Purge GIFs only
        sniffer.clearShortOrGif("t1")
        val afterPurge = sniffer.candidatesByTab.value["t1"].orEmpty()
        assertEquals(1, afterPurge.size)
        assertFalse(afterPurge[0].isShortOrGif)

        // Clear full list
        sniffer.clearTab("t1")
        assertTrue(sniffer.candidatesByTab.value["t1"].isNullOrEmpty())
    }

    @Test
    fun `hlsParser marks segments following EXT-X-DISCONTINUITY`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg0.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val parsed = HlsParser.parse("https://cdn.example.com/stream/index.m3u8", playlist)
        assertTrue(parsed is HlsParseResult.Media)
        val segments = (parsed as HlsParseResult.Media).playlist.segments
        assertEquals(2, segments.size)
        assertFalse(segments[0].discontinuityBefore)
        assertTrue(segments[1].discontinuityBefore)
    }

    @Test
    fun `media3Mp4Remuxer safely rejects empty or missing segment inputs`() {
        val tempOut = java.io.File.createTempFile("d1dm_test_out", ".mp4")
        tempOut.delete()
        try {
            assertFalse(Media3Mp4Remuxer.remuxTsSegments(emptyList(), null, tempOut))
            val missing = java.io.File(tempOut.parentFile, "does_not_exist_${System.nanoTime()}.mp4")
            assertFalse(Media3Mp4Remuxer.remuxMp4Files(missing, null, tempOut))
            assertFalse(tempOut.exists())
        } finally {
            tempOut.delete()
        }
    }
}
