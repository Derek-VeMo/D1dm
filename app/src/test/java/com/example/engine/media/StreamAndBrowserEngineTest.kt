package com.example.engine.media

import com.example.domain.model.BlockingStrengthMode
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
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Español",LANGUAGE="es",URI="subs/es.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,CODECS="avc1.4d401f",AUDIO="aac",SUBTITLES="subs"
            720p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080,CODECS="avc1.640028",AUDIO="aac",SUBTITLES="subs"
            1080p/index.m3u8
        """.trimIndent()

        val result = HlsParser.parse("https://cdn.example.com/videos/master.m3u8", master)
        assertTrue(result is HlsParseResult.Master)
        val masterResult = result as HlsParseResult.Master
        val variants = masterResult.variants
        assertEquals(3, variants.size)
        val videoVariants = variants.filterNot { it.isAudioOnly }
        val audioVariants = variants.filter { it.isAudioOnly }
        assertEquals(2, videoVariants.size)
        assertEquals(1, audioVariants.size)
        assertEquals(1080, videoVariants[0].height)
        assertEquals("https://cdn.example.com/videos/1080p/index.m3u8", videoVariants[0].url)
        assertEquals("https://cdn.example.com/videos/audio/eng.m3u8", videoVariants[0].audioUrl)
        assertEquals("https://cdn.example.com/videos/audio/eng.m3u8", audioVariants[0].url)
        assertEquals(1, masterResult.subtitles.size)
        assertEquals("Español", masterResult.subtitles[0].label)
        assertEquals("es", masterResult.subtitles[0].languageCode)
        assertEquals("https://cdn.example.com/videos/subs/es.m3u8", masterResult.subtitles[0].url)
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

    @Test
    fun `adBlocker blocks youtube ad endpoints, rotating popunders, and keeps fonts and videoplayback`() {
        val blocker = AdBlocker()
        assertTrue(blocker.shouldBlock("https://m.youtube.com/youtubei/v1/player/ad_break", "m.youtube.com"))
        assertTrue(blocker.shouldBlock("https://www.youtube.com/api/stats/ads?adformat=1", "www.youtube.com"))
        assertTrue(blocker.shouldBlock("https://randomcdn.xyz/afu.php?zoneid=9911", "streaming.site"))
        assertTrue(blocker.shouldBlock("https://cdn.exdynsrv.com/pop.js", "streaming.site"))
        assertFalse(blocker.shouldBlock("https://fonts.gstatic.com/s/inter/v12/font.woff2", "example.com"))
        assertFalse(blocker.shouldBlock("https://rr2---sn-4g5e6ns7.googlevideo.com/videoplayback?itag=18", "m.youtube.com"))
    }

    @Test
    fun `mediaSniffer preserves extracted YouTube candidate across redirects for same videoId`() {
        val sniffer = com.example.engine.browser.MediaSniffer(AdBlocker())
        val ytCandidate = com.example.domain.model.MediaCandidate(
            id = "t1_yt_dQw4w9WgXcQ",
            url = "https://rr1.googlevideo.com/videoplayback?itag=18",
            title = "Demo.mp4",
            mimeType = "video/mp4",
            sourcePageUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            isPlaying = true
        )
        sniffer.registerExtractedCandidate("t1", ytCandidate)

        // Redirect from www.youtube.com to m.youtube.com for the same videoId must preserve the candidate
        sniffer.clearTabForNavigation("t1", "https://m.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue(sniffer.hasYouTubeCandidate("t1", "dQw4w9WgXcQ"))

        // Navigating to a different video clears the previous one
        sniffer.clearTabForNavigation("t1", "https://m.youtube.com/watch?v=abc12345678")
        assertFalse(sniffer.hasYouTubeCandidate("t1", "dQw4w9WgXcQ"))
    }

    @Test
    fun `passwordRepository hostsMatch matches subdomains cleanly without false positives`() {
        assertTrue(com.example.data.repository.PasswordRepository.hostsMatch("accounts.google.com", "google.com"))
        assertTrue(com.example.data.repository.PasswordRepository.hostsMatch("m.github.com", "github.com"))
        assertTrue(com.example.data.repository.PasswordRepository.hostsMatch("login.yahoo.co.uk", "www.yahoo.co.uk"))
        assertFalse(com.example.data.repository.PasswordRepository.hostsMatch("evilgoogle.com", "google.com"))
    }

    @Test
    fun `abpFilterEngine evaluates third-party, resource types, exceptions, payment allowlist, youtube ads, and per-tab state`() {
        val blocker = AdBlocker()

        // YouTube ad videoplayback blocked, normal main stream preserved
        assertTrue(
            blocker.evaluateRequest(
                requestUrl = "https://rr1---sn-4g5e6ns7.googlevideo.com/videoplayback?itag=18&oad=1&ctier=L",
                pageHost = "m.youtube.com",
                resourceType = com.example.engine.browser.RequestResourceType.MEDIA,
                tabId = "tabA"
            ).blocked
        )
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://rr1---sn-4g5e6ns7.googlevideo.com/videoplayback?itag=18&clen=50000",
                pageHost = "m.youtube.com",
                resourceType = com.example.engine.browser.RequestResourceType.MEDIA,
                tabId = "tabA"
            ).blocked
        )

        // Auth & payment gateways remain compatible
        assertFalse(blocker.shouldBlock("https://js.stripe.com/v3/", "shop.example.com"))
        assertFalse(blocker.shouldBlock("https://www.paypal.com/sdk/js", "shop.example.com"))
        assertFalse(blocker.shouldBlock("https://accounts.google.com/o/oauth2/auth", "example.com"))

        // Custom ABP rule reload + $domain + @@ exception
        blocker.reloadRules(
            listOf(
                "||customtracker.example^${'$'}script,third-party,domain=news.example.com",
                "@@||allowed.customtracker.example^"
            )
        )
        assertTrue(
            blocker.evaluateRequest(
                requestUrl = "https://cdn.customtracker.example/t.js",
                pageHost = "news.example.com",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT,
                tabId = "tabA"
            ).blocked
        )
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://allowed.customtracker.example/t.js",
                pageHost = "news.example.com",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT,
                tabId = "tabA"
            ).blocked
        )

        // Per-tab logs populated cleanly for tabA and isolated from tabB
        assertTrue(blocker.logsByTab.value["tabA"].orEmpty().size >= 2)
        assertTrue(blocker.logsByTab.value["tabB"].isNullOrEmpty())

        // Per-domain pause disables blocking for news.example.com only
        assertTrue(blocker.toggleDomainPause("news.example.com"))
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://cdn.customtracker.example/t.js",
                pageHost = "news.example.com",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT,
                tabId = "tabA"
            ).blocked
        )
        assertFalse(blocker.toggleDomainPause("news.example.com"))

        // Tracking parameter stripping preserves real query params
        val cleaned = blocker.stripTrackingParams(
            url = "https://news.example.com/article?id=42&utm_source=twitter&fbclid=xyz123",
            pageHost = "news.example.com",
            tabId = "tabA"
        )
        assertEquals("https://news.example.com/article?id=42", cleaned)

        // Tab cleanup wipes logs & counters
        blocker.clearTab("tabA")
        assertTrue(blocker.logsByTab.value["tabA"].isNullOrEmpty())
        assertEquals(null, blocker.statsByTab.value["tabA"])
    }

    @Test
    fun `abpFilterEngine isolates incognito paused domains per tab and applies csp rules without blocking document`() {
        val blocker = AdBlocker()
        blocker.reloadRules(
            listOf(
                "||streaming.example^${'$'}csp=script-src 'self' 'unsafe-inline'"
            )
        )

        // Document load should not be blocked by $csp rule; instead CSP policy is exposed for injection
        val docDecision = blocker.evaluateRequest(
            requestUrl = "https://streaming.example/watch",
            pageHost = "streaming.example",
            resourceType = com.example.engine.browser.RequestResourceType.DOCUMENT,
            tabId = "priv1",
            isIncognito = true
        )
        assertFalse(docDecision.blocked)
        val cspPolicies = blocker.getCspPoliciesForPage(
            pageUrl = "https://streaming.example/watch",
            pageHost = "streaming.example",
            tabId = "priv1",
            isIncognito = true
        )
        assertEquals(listOf("script-src 'self' 'unsafe-inline'"), cspPolicies)

        // Pausing domain in incognito tab priv1 must NOT leak to normal tabs or incognito tab priv2
        assertTrue(blocker.toggleDomainPause("streaming.example", tabId = "priv1", isIncognito = true))
        assertTrue(blocker.isDomainPaused("streaming.example", tabId = "priv1", isIncognito = true))
        assertFalse(blocker.isDomainPaused("streaming.example", tabId = "priv2", isIncognito = true))
        assertFalse(blocker.isDomainPaused("streaming.example", tabId = "norm1", isIncognito = false))
        assertFalse(blocker.pausedDomains.value.contains("streaming.example"))
        assertTrue(blocker.getCspPoliciesForPage("https://streaming.example/watch", "streaming.example", "priv1", true).isEmpty())

        // Clearing incognito tab wipes its paused domain state
        blocker.clearTab("priv1")
        assertFalse(blocker.isDomainPaused("streaming.example", tabId = "priv1", isIncognito = true))
        assertTrue(blocker.incognitoPausedByTab.value["priv1"].isNullOrEmpty())
    }

    @Test
    fun `adBlocker blocks adult popunder networks and affiliate redirects while preserving cdn video paths`() {
        val blocker = AdBlocker()
        assertTrue(blocker.shouldBlock("https://cdn.trafficstars.com/sdk.js", "tube.example.com"))
        assertTrue(blocker.shouldBlock("https://ads.ero-advertising.com/banner.js", "tube.example.com"))
        assertTrue(blocker.shouldBlock("https://go.strpst.com/cam", "tube.example.com"))
        assertTrue(blocker.isLikelyPopunderRedirect("https://promo.partner.xyz/go/offer?clickid=abc123&zoneid=99", "tube.example.com"))
        assertFalse(blocker.isLikelyPopunderRedirect("https://tube.example.com/go/next-video", "tube.example.com"))
        assertFalse(blocker.shouldBlock("https://cdn.tube.example.com/track_01/video.mp4", "tube.example.com"))
    }

    @Test
    fun `mediaSniffer detects extensionless video requests, drops ad clips, and ranks HLS and long videos above previews`() {
        val sniffer = com.example.engine.browser.MediaSniffer(AdBlocker())

        // Hover mediabook preview MP4 -> pushed to secondary isShortOrGif bucket
        sniffer.registerJsDetectedMedia(
            tabId = "t2",
            url = "https://cdn.tube.example.com/thumbs/mediabook_480p.mp4",
            mimeType = "video/mp4",
            pageUrl = "https://tube.example.com/watch",
            pageTitle = "Watch Video",
            durationSec = 10.0,
            width = 480,
            height = 270,
            isPlaying = false,
            isLoopMuted = false
        )

        // VAST/preroll ad clip -> completely rejected
        sniffer.inspectRequestUrl(
            tabId = "t2",
            url = "https://cdn.other.com/ads/preroll_promo.mp4",
            pageUrl = "https://tube.example.com/watch",
            pageTitle = "Watch Video",
            mimeHint = "video/mp4"
        )

        // Extensionless CDN stream identified via Sec-Fetch-Dest: video -> detected!
        sniffer.inspectRequestUrl(
            tabId = "t2",
            url = "https://cdn.tube.example.com/get_file/1/abcdef123456/?br=720",
            pageUrl = "https://tube.example.com/watch",
            pageTitle = "Watch Video",
            mimeHint = "video/mp4"
        )

        // Adaptive HLS master playlist -> ranked #1 above direct streams & previews
        sniffer.inspectRequestUrl(
            tabId = "t2",
            url = "https://edge.tube.example.com/hls/9988/master.m3u8?token=xyz",
            pageUrl = "https://tube.example.com/watch",
            pageTitle = "Watch Video",
            mimeHint = "application/vnd.apple.mpegurl"
        )

        val candidates = sniffer.candidatesByTab.value["t2"].orEmpty()
        assertEquals(3, candidates.size)
        assertEquals(com.example.domain.model.StreamFormat.HLS, candidates[0].format)
        assertFalse(candidates[0].isShortOrGif)
        assertFalse(candidates[1].isShortOrGif)
        assertTrue(candidates[2].isShortOrGif)
    }

    @Test
    fun `abpFilterEngine compiles cosmetic selectors, exceptions, and uBO scriptlets cleanly`() {
        val blocker = AdBlocker()
        blocker.reloadFilterPacks(
            packRules = listOf(
                "||tracker.test^${'$'}third-party",
                "example.com##.sponsor-banner",
                "example.com#@#.sponsor-banner",
                "example.com##.promo-slot",
                "example.com##.bad:has-text(Sponsored)",
                "example.com##+js(set-constant, ytInitialPlayerResponse.adPlacements, emptyArr)",
                "example.com##+js(abort-on-property-read, adBlockDetected)",
                "example.com##+js(json-prune, adSlots)"
            )
        )

        val stats = blocker.engineRuleStats.value
        assertTrue(stats.networkRules > 0)
        assertTrue(stats.cosmeticRules >= 1)
        assertTrue(stats.scriptletRules >= 3)

        val css = blocker.getCosmeticCssForHost("sub.example.com")
        assertTrue(css.contains(".promo-slot"))
        assertFalse(css.contains(".sponsor-banner"))
        assertFalse(css.contains(":has-text"))

        val scriptlets = blocker.getScriptletJsForHost("example.com")
        assertTrue(scriptlets.contains("ytInitialPlayerResponse"))
        assertTrue(scriptlets.contains("adBlockDetected"))
        assertTrue(scriptlets.contains("adSlots"))
        assertTrue(AdBlocker.buildCosmeticCssInjectionJs(css).contains("__d1dm_abp_css"))
    }

    @Test
    fun `filterListManager fetches lists, caches on disk, supports toggle off-on, and hot reloads adBlocker`() =
        kotlinx.coroutines.runBlocking {
            val tempDir = java.nio.file.Files.createTempDirectory("d1dm_filter_test").toFile()
            val server = okhttp3.mockwebserver.MockWebServer()
            server.start()
            try {
                server.enqueue(
                    okhttp3.mockwebserver.MockResponse()
                        .setResponseCode(200)
                        .addHeader("ETag", "\"v1\"")
                        .setBody(
                            """
                            ! Title: Mock EasyList
                            ||blocked-pack.example^
                            portal.example##.pack-ad-box
                            portal.example##+js(set-constant, hasAds, false)
                            """.trimIndent()
                        )
                )
                val blocker = AdBlocker()
                val manager = com.example.engine.browser.FilterListManager(
                    baseDir = tempDir,
                    okHttpClient = okhttp3.OkHttpClient(),
                    adBlocker = blocker,
                    urlOverrides = mapOf(
                        com.example.engine.browser.FilterListId.EASYLIST to server.url("/easylist.txt").toString()
                    )
                )

                // Disable other default lists so only EASYLIST downloads from MockWebServer
                manager.toggleList(com.example.engine.browser.FilterListId.EASYPRIVACY, false)
                manager.toggleList(com.example.engine.browser.FilterListId.UBLOCK_FILTERS, false)
                manager.toggleList(com.example.engine.browser.FilterListId.BRAVE_SHIELDS, false)

                assertTrue(manager.updateList(com.example.engine.browser.FilterListId.EASYLIST))
                assertTrue(blocker.shouldBlock("https://cdn.blocked-pack.example/ad.js", "portal.example"))
                assertTrue(blocker.getCosmeticCssForHost("portal.example").contains(".pack-ad-box"))
                assertTrue(blocker.getScriptletJsForHost("portal.example").contains("hasAds"))

                // Toggle off -> hot reloads immediately without network call
                manager.toggleList(com.example.engine.browser.FilterListId.EASYLIST, false)
                assertFalse(blocker.shouldBlock("https://cdn.blocked-pack.example/ad.js", "portal.example"))
                assertFalse(blocker.getCosmeticCssForHost("portal.example").contains(".pack-ad-box"))

                // Toggle back on -> reloads cached disk file without hitting MockWebServer again
                manager.toggleList(com.example.engine.browser.FilterListId.EASYLIST, true)
                assertTrue(blocker.shouldBlock("https://cdn.blocked-pack.example/ad.js", "portal.example"))
                assertEquals(1, server.requestCount)
            } finally {
                server.shutdown()
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `abpEngine supports 1DM hosts format, token-indexed rules, procedural cosmetics, and MIME-aware responses`() {
        val blocker = AdBlocker()
        blocker.reloadFilterPacks(
            packRules = listOf(
                "0.0.0.0 metrics-host.example",
                "127.0.0.1 popup-host.example",
                "||cdn.example.org/banner_*.js\$script,third-party",
                "/promo/interstitial_*^",
                "news.example##.feed-card:has-text(Sponsored)",
                "news.example##.ad-badge:upward(2)"
            )
        )

        assertTrue(blocker.shouldBlock("https://sub.metrics-host.example/pixel.gif", "news.example"))
        assertTrue(blocker.shouldBlock("https://popup-host.example/offer", "news.example"))
        assertTrue(
            blocker.evaluateRequest(
                requestUrl = "https://cdn.example.org/banner_top.js",
                pageHost = "news.example",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT
            ).blocked
        )
        assertTrue(blocker.shouldBlock("https://other.example/promo/interstitial_mobile.html", "news.example"))

        val procJs = blocker.getProceduralCosmeticJsForHost("news.example")
        assertTrue(procJs.contains("HAS_TEXT"))
        assertTrue(procJs.contains("UPWARD"))

        assertEquals("image/gif", blocker.resolveBlockedResponseSpec(com.example.engine.browser.RequestResourceType.IMAGE).first)
        assertEquals("application/javascript", blocker.resolveBlockedResponseSpec(com.example.engine.browser.RequestResourceType.SCRIPT).first)
        assertEquals("text/html", blocker.resolveBlockedResponseSpec(com.example.engine.browser.RequestResourceType.SUBDOCUMENT).first)
        assertEquals("application/json", blocker.resolveBlockedResponseSpec(com.example.engine.browser.RequestResourceType.XHR, "application/json").first)
    }

    @Test
    fun `abpFilterEngine ignores unsupported narrowing modifiers instead of breaking site css and js`() {
        val blocker = AdBlocker()
        blocker.reloadFilterPacks(
            packRules = listOf(
                "# Hash comment that must not become a rule",
                "*${'$'}script,3p,from=bad.example",
                "*${'$'}stylesheet,from=bad.example",
                "*${'$'}3p,to=tracker.example",
                "*${'$'}script,denyallow=good.example,from=news.example",
                "*${'$'}badfilter",
                "||cdn.jsdelivr.net^${'$'}badfilter",
                "*${'$'}~script,domain=news.example",
                "*${'$'}header=x-frame-options",
                "|https://*${'$'}script,3p",
                "*.css${'$'}3p",
                "||example.com^${'$'}removeparam=ref",
                "news.example#$#body { overflow: auto !important; }",
                "@@||news.example^${'$'}generichide",
                "##body",
                "##*",
                "##div",
                "###app",
                "##.container",
                "/^https:\\/\\/adserv\\.[a-z]+\\.com\\/ad\\.js$/"
            )
        )

        // Normal third-party & first-party CSS/JS/images on regular sites MUST NOT be blocked
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://cdn.wikipedia.org/styles/main.css",
                pageHost = "es.wikipedia.org",
                resourceType = com.example.engine.browser.RequestResourceType.STYLESHEET
            ).blocked
        )
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://stat.wikipedia.org/theme/main.css",
                pageHost = "es.wikipedia.org",
                resourceType = com.example.engine.browser.RequestResourceType.STYLESHEET
            ).blocked
        )
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://unpkg.com/react/umd/react.production.min.js",
                pageHost = "github.com",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT
            ).blocked
        )
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://cdn.jsdelivr.net/npm/app.js",
                pageHost = "github.com",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT
            ).blocked
        )

        // Domain-scoped $from= rules STILL block on their target domain, and bare regexes with $ still work
        assertTrue(
            blocker.evaluateRequest(
                requestUrl = "https://cdn.other.com/ad.js",
                pageHost = "bad.example",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT
            ).blocked
        )
        assertTrue(
            blocker.evaluateRequest(
                requestUrl = "https://adserv.tracker.com/ad.js",
                pageHost = "github.com",
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT
            ).blocked
        )

        // Dangerous bare cosmetic selectors must be rejected
        val css = blocker.getCosmeticCssForHost("github.com")
        assertFalse(css.contains("body{"))
        assertFalse(css.contains("*{"))
        assertFalse(css.contains("#app"))
        assertFalse(css.contains(".container"))

        // Domain-scoped $removeparam must not strip safe query params like ref= globally
        val cleaned = blocker.stripTrackingParams("https://github.com/org/repo?ref=main&utm_source=share", "github.com")
        assertEquals("https://github.com/org/repo?ref=main", cleaned)
    }

    @Test
    fun `browserViewModel inserts background and child tabs downward below active tab in FIFO order`() {
        val t0 = com.example.domain.model.BrowserTab(id = "t0", title = "T0", url = "https://t0.example")
        val t1 = com.example.domain.model.BrowserTab(id = "t1", title = "T1", url = "https://t1.example")
        val t2 = com.example.domain.model.BrowserTab(id = "t2", title = "T2", url = "https://t2.example")

        var tabs = listOf(t0, t1, t2)

        val bgA = com.example.domain.model.BrowserTab(id = "a", title = "A", url = "https://a.example", parentTabId = "t0")
        tabs = com.example.ui.browser.BrowserViewModel.insertTabDownward(tabs, bgA, "t0")
        assertEquals(listOf("t0", "a", "t1", "t2"), tabs.map { it.id })

        // Second background tab from T0 must go BELOW A (downward FIFO), never above A
        val bgB = com.example.domain.model.BrowserTab(id = "b", title = "B", url = "https://b.example", parentTabId = "t0")
        tabs = com.example.ui.browser.BrowserViewModel.insertTabDownward(tabs, bgB, "t0")
        assertEquals(listOf("t0", "a", "b", "t1", "t2"), tabs.map { it.id })

        // Grandchild tab opened from A goes below A and above B
        val childA1 = com.example.domain.model.BrowserTab(id = "a1", title = "A1", url = "https://a1.example", parentTabId = "a")
        tabs = com.example.ui.browser.BrowserViewModel.insertTabDownward(tabs, childA1, "a")
        assertEquals(listOf("t0", "a", "a1", "b", "t1", "t2"), tabs.map { it.id })

        // Third tab from T0 still goes below all existing descendants of T0 and above T1
        val bgC = com.example.domain.model.BrowserTab(id = "c", title = "C", url = "https://c.example", parentTabId = "t0")
        tabs = com.example.ui.browser.BrowserViewModel.insertTabDownward(tabs, bgC, "t0")
        assertEquals(listOf("t0", "a", "a1", "b", "c", "t1", "t2"), tabs.map { it.id })

        // Closing active tab selects the next downward tab, or wraps FIFO to oldest when closing the last tab
        val remainingAfterCloseA = tabs.filterNot { it.id == "a" }
        assertEquals("a1", com.example.ui.browser.BrowserViewModel.selectNextTabAfterClose(remainingAfterCloseA, 1).id)
        val remainingAfterCloseT2 = tabs.filterNot { it.id == "t2" }
        assertEquals("t0", com.example.ui.browser.BrowserViewModel.selectNextTabAfterClose(remainingAfterCloseT2, tabs.lastIndex).id)
    }

    @Test
    fun `browser url resolver handles local hosts ipv6 ports youtube rewrite and search encoding`() {
        val template = "https://duckduckgo.com/?q=%s"
        fun resolve(input: String) =
            com.example.ui.browser.BrowserViewModel.resolveUserInputToUrl(input, template)

        assertEquals("https://m.youtube.com/watch?v=abc", resolve("www.youtube.com/watch?v=abc"))
        assertEquals("https://m.youtube.com/watch?v=abc", resolve("youtube.com/watch?v=abc"))
        assertEquals("http://m.youtube.com/watch?v=abc", resolve("http://www.youtube.com/watch?v=abc"))
        assertEquals("https://music.youtube.com/watch?v=abc", resolve("https://music.youtube.com/watch?v=abc"))
        assertEquals("https://m.youtube.com", resolve("youtu.be"))

        assertEquals("http://localhost:8080/test", resolve("localhost:8080/test"))
        assertEquals("http://127.0.0.1:3000/api?x=1", resolve("127.0.0.1:3000/api?x=1"))
        assertEquals("http://[::1]:8080/x", resolve("[::1]:8080/x"))
        assertEquals("https://example.com/path?x=1#frag", resolve("example.com/path?x=1#frag"))
        assertEquals("https://example.com:8443/x", resolve("example.com:8443/x"))
        assertEquals("about:blank", resolve("about:blank"))

        assertEquals("https://duckduckgo.com/?q=hola%20mundo", resolve("hola mundo"))
        assertEquals("https://duckduckgo.com/?q=user%40example.com", resolve("user@example.com"))
        assertEquals("https://duckduckgo.com/?q=3.14", resolve("3.14"))
        assertEquals("https://duckduckgo.com/?q=999.999.999.999", resolve("999.999.999.999"))
        assertEquals("https://duckduckgo.com/?q=example.com%3A99999", resolve("example.com:99999"))
    }

    @Test
    fun `filterListManager treats HTTP 304 as success and skips no-op toggles`() =
        kotlinx.coroutines.runBlocking {
            val tempDir = java.nio.file.Files.createTempDirectory("d1dm_filter_304_test").toFile()
            val server = okhttp3.mockwebserver.MockWebServer()
            server.start()
            try {
                server.enqueue(
                    okhttp3.mockwebserver.MockResponse()
                        .setResponseCode(200)
                        .addHeader("ETag", "\"v1\"")
                        .setBody("||cached-block.example^\n")
                )
                server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(304))

                val blocker = AdBlocker()
                val manager = com.example.engine.browser.FilterListManager(
                    baseDir = tempDir,
                    okHttpClient = okhttp3.OkHttpClient(),
                    adBlocker = blocker,
                    urlOverrides = mapOf(
                        com.example.engine.browser.FilterListId.EASYLIST to server.url("/easylist.txt").toString()
                    )
                )
                manager.toggleList(com.example.engine.browser.FilterListId.EASYPRIVACY, false)
                manager.toggleList(com.example.engine.browser.FilterListId.UBLOCK_FILTERS, false)
                manager.toggleList(com.example.engine.browser.FilterListId.BRAVE_SHIELDS, false)

                assertTrue(manager.updateList(com.example.engine.browser.FilterListId.EASYLIST))
                assertTrue(blocker.shouldBlock("https://cached-block.example/ad.js", "portal.example"))
                assertEquals(null, server.takeRequest().getHeader("If-None-Match"))

                // Conditional request gets 304 -> reported as success, cached rules stay active
                assertTrue(manager.updateList(com.example.engine.browser.FilterListId.EASYLIST))
                assertEquals("\"v1\"", server.takeRequest().getHeader("If-None-Match"))
                assertTrue(blocker.shouldBlock("https://cached-block.example/ad.js", "portal.example"))
                assertEquals(2, server.requestCount)

                // Toggling already-enabled list is a no-op and must not trigger another request
                manager.toggleList(com.example.engine.browser.FilterListId.EASYLIST, true)
                assertEquals(2, server.requestCount)
            } finally {
                server.shutdown()
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `abpEngine enforces hostname boundaries for googlevideo youtube ad parameters`() {
        val blocker = AdBlocker()
        assertTrue(
            blocker.evaluateRequest(
                requestUrl = "https://rr1---sn-4g5e6ns7.googlevideo.com/videoplayback?itag=18&oad=1&ctier=L",
                pageHost = "m.youtube.com",
                resourceType = com.example.engine.browser.RequestResourceType.MEDIA
            ).blocked
        )
        assertFalse(
            blocker.evaluateRequest(
                requestUrl = "https://evilgooglevideo.com/videoplayback?itag=18&oad=1&ctier=L",
                pageHost = "m.youtube.com",
                resourceType = com.example.engine.browser.RequestResourceType.MEDIA
            ).blocked
        )
    }

    @Test
    fun `adBlocker scripts are idempotent and keep safe layout without destructive guards`() {
        val both = AdBlocker.buildCosmeticScript(adBlockEnabled = true, blockPopups = true)
        assertTrue(both.contains("__d1dmPopupBootstrap"))
        assertTrue(both.contains("__d1dmYtAdStripInit"))
        assertTrue(both.contains("__d1dm_ad_css"))
        assertTrue(both.contains("ytd-ad-slot-renderer"))

        val popupOnly = AdBlocker.buildCosmeticScript(adBlockEnabled = false, blockPopups = true)
        assertTrue(popupOnly.contains("__d1dmPopupBootstrap"))
        assertFalse(popupOnly.contains("__d1dm_ad_css"))

        val bootstrap = AdBlocker.buildDocumentStartBootstrapJs()
        assertTrue(bootstrap.contains("__d1dmDocStartRan"))
        assertTrue(bootstrap.contains("__d1dmStealthApplied"))
        assertTrue(bootstrap.contains("__d1dmHooked"))
        assertTrue(bootstrap.contains("__d1dm_ad_css"))

        val layoutGuard = com.example.engine.browser.JsBridgeScripts.MOBILE_LAYOUT_GUARD_JS
        assertTrue(layoutGuard.contains("__d1dmClampMobileLayout"))
        assertFalse(layoutGuard.contains("__d1dm_mobile_fit"))
        assertFalse(layoutGuard.contains("document.querySelectorAll('body > *"))
        assertTrue(com.example.engine.browser.JsBridgeScripts.STEALTH_JS.contains("__d1dmStealthApplied"))
        assertTrue(com.example.engine.browser.JsBridgeScripts.MEDIA_DETECTOR_JS.contains("__d1dmHooked"))
    }

    @Test
    fun `adBlocker blocks faphouse adult house-ad network domains and subdomains`() {
        val blocker = AdBlocker()
        assertTrue(blocker.shouldBlock("https://faphouse.com/banner.js", "xhamster.com"))
        assertTrue(
            blocker.evaluateRequest(
                "https://cdn.faphouse.com/ads/holiday-banner.png",
                "xhamster.com",
                com.example.engine.browser.RequestResourceType.IMAGE
            ).blocked
        )
        assertTrue(blocker.shouldBlock("https://faphouse.net/pic.jpg", "pornsite.example"))
        // A clean, unrelated host must not be affected.
        assertFalse(blocker.shouldBlock("https://xhamster.com/thumbs/abc123.jpg", "xhamster.com"))
    }

    @Test
    fun `blockingStrengthMode maps ids and falls back to easy`() {
        assertEquals(BlockingStrengthMode.EASY, BlockingStrengthMode.fromId(null))
        assertEquals(BlockingStrengthMode.EASY, BlockingStrengthMode.fromId("nope"))
        assertEquals(BlockingStrengthMode.EASY, BlockingStrengthMode.fromId("easy"))
        assertEquals(BlockingStrengthMode.MEDIUM, BlockingStrengthMode.fromId("medium"))
        assertEquals(BlockingStrengthMode.HARD, BlockingStrengthMode.fromId("hard"))
        assertEquals("easy", BlockingStrengthMode.EASY.id)
        assertEquals("medium", BlockingStrengthMode.MEDIUM.id)
        assertEquals("hard", BlockingStrengthMode.HARD.id)
    }

    @Test
    fun `filter catalog ships anti-circumvention and badware lists enabled by default`() {
        val antiCv = com.example.engine.browser.FilterListId.fromId("anti_circumvention")
        val badware = com.example.engine.browser.FilterListId.fromId("ublock_badware")
        assertTrue(antiCv != null)
        assertTrue(badware != null)
        assertTrue(antiCv!!.defaultEnabled)
        assertTrue(badware!!.defaultEnabled)
        assertTrue(antiCv.downloadUrl.startsWith("https://"))
        assertTrue(badware.downloadUrl.startsWith("https://"))
        assertTrue(antiCv.title.isNotBlank())
        assertTrue(badware.description.isNotBlank())
    }

    @Test
    fun `blocking strength easy leaves third-party alone while medium and hard block it`() {
        val blocker = AdBlocker()
        val engine = blocker.abpEngine
        val scriptUrl = "https://cdn.other.example/app.js"
        val imageUrl = "https://cdn.other.example/pic.png"
        val frameUrl = "https://cdn.other.example/frame.html"

        // EASY (default): only filter-list rules apply, so neutral third-party stays.
        engine.blockingStrength = BlockingStrengthMode.EASY
        assertFalse(
            blocker.evaluateRequest(scriptUrl, "mypage.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )

        // MEDIUM: third-party scripts, iframes and XHR are blocked; images/styles are not.
        engine.blockingStrength = BlockingStrengthMode.MEDIUM
        assertTrue(
            blocker.evaluateRequest(scriptUrl, "mypage.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )
        assertTrue(
            blocker.evaluateRequest(frameUrl, "mypage.example", com.example.engine.browser.RequestResourceType.SUBDOCUMENT).blocked
        )
        assertFalse(
            blocker.evaluateRequest(imageUrl, "mypage.example", com.example.engine.browser.RequestResourceType.IMAGE).blocked
        )

        // HARD: every third-party resource is blocked, including images.
        engine.blockingStrength = BlockingStrengthMode.HARD
        assertTrue(
            blocker.evaluateRequest(imageUrl, "mypage.example", com.example.engine.browser.RequestResourceType.IMAGE).blocked
        )
        assertTrue(
            blocker.evaluateRequest(scriptUrl, "mypage.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )

        // First-party requests are never affected by the blocking strength.
        engine.blockingStrength = BlockingStrengthMode.HARD
        assertFalse(
            blocker.evaluateRequest("https://cdn.other.example/app.js", "cdn.other.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )
    }

    @Test
    fun `changing blocking strength invalidates cached decisions`() {
        val blocker = AdBlocker()
        val engine = blocker.abpEngine
        val url = "https://cdn.cachebust.example/x.js"

        // Warm the cache with a clean EASY decision for this exact request.
        engine.blockingStrength = BlockingStrengthMode.EASY
        assertFalse(
            blocker.evaluateRequest(url, "home.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )
        // Same request again hits the cache and stays clean.
        assertFalse(
            blocker.evaluateRequest(url, "home.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )

        // Switching strength must drop the stale "not blocked" cache entry.
        engine.blockingStrength = BlockingStrengthMode.MEDIUM
        assertTrue(
            blocker.evaluateRequest(url, "home.example", com.example.engine.browser.RequestResourceType.SCRIPT).blocked
        )
    }

    @Test
    fun `webViewPool LRU discards oldest background tabs but never the active one`() {
        val pool = com.example.ui.browser.WebViewPool
        val now = System.currentTimeMillis()
        val lastActive = mapOf(
            "a" to now - 5000,
            "b" to now - 4000,
            "c" to now - 3000,
            "d" to now - 2000,
            "e" to now - 1000
        )

        // Active + 5 background = 6 warm, budget 6 -> nothing discarded.
        assertTrue(
            pool.computeTabsToDiscard(listOf("a", "b", "c", "d", "e", "x"), "x", lastActive, 6).isEmpty()
        )

        // Active + 6 background = 7 warm, budget 6 -> discard the single oldest ("a").
        assertEquals(
            setOf("a"),
            pool.computeTabsToDiscard(listOf("a", "b", "c", "d", "e", "f", "x"), "x", lastActive + ("f" to now), 6)
        )

        // Active + 5 background = 6 warm, budget 3 -> discard the 3 oldest.
        assertEquals(
            setOf("a", "b", "c"),
            pool.computeTabsToDiscard(listOf("a", "b", "c", "d", "e", "x"), "x", lastActive, 3)
        )

        // The active tab is never discarded, even when it is the oldest-seen.
        assertFalse(
            pool.computeTabsToDiscard(listOf("x", "a", "b"), "x", mapOf("x" to 0L, "a" to 1L, "b" to 2L), 1)
                .contains("x")
        )

        // Non-positive budget is a safety no-op.
        assertTrue(pool.computeTabsToDiscard(listOf("a", "b", "x"), "x", lastActive, 0).isEmpty())
    }

    @Test
    fun `pageMediaExtractor parses mediaDefinitions, escaped URLs, skips ads, and separates previews`() {
        val payload = """
            {
              "video_title": "Sample Stream",
              "video_duration": 640,
              "mediaDefinitions": [
                {"format": "hls", "quality": "1080", "videoUrl": "https:\/\/cdn.example.com\/videos\/123\/master.m3u8?token=a\u0026exp=9"},
                {"format": "mp4", "quality": "720", "videoUrl": "https:\/\/cdn.example.com\/videos\/123\/720p.mp4?token=b"},
                {"format": "mp4", "quality": "480", "videoUrl": "https:\/\/cdn.example.com\/thumbs\/mediabook_480p.mp4"},
                {"format": "mp4", "quality": "720", "videoUrl": "https:\/\/ads.doubleclick.net\/preroll.mp4"}
              ]
            }
        """.trimIndent()

        val extracted = com.example.engine.browser.PageMediaExtractor.extractFromPayload(
            tabId = "tabX",
            pageUrl = "https://video.example.com/watch/123",
            pageTitle = "Fallback Title",
            rawPayload = payload
        )

        assertEquals(1, extracted.size)
        val main = extracted[0]
        assertEquals(com.example.domain.model.StreamFormat.HLS, main.format)
        assertEquals(com.example.domain.model.MediaDetectionSource.JSON_EXTRACTOR, main.source)
        assertFalse(main.isShortOrGif)
        assertEquals(2, main.variants.size)
        assertTrue(main.url.contains("token=a&exp=9"))
        assertEquals(640.0, main.durationSec, 0.01)
    }

    @Test
    fun `pageMediaExtractor falls back to preview clip when no main stream exists and drops blob urls`() {
        val previewOnly = """{"sources":[{"src":"blob:https://example.com/123"},{"src":"https://cdn.example.com/preview/hover_t.mp4"}]}"""
        val extracted = com.example.engine.browser.PageMediaExtractor.extractFromPayload(
            tabId = "tabP",
            pageUrl = "https://example.com/view/9",
            pageTitle = "Preview Page",
            rawPayload = previewOnly
        )
        assertEquals(1, extracted.size)
        assertTrue(extracted[0].isShortOrGif)
        assertTrue(extracted[0].url.endsWith("hover_t.mp4"))
    }

    @Test
    fun `abpFilterEngine computes eTLD+1 registrable domain and flushes throttled telemetry`() {
        val engine = com.example.engine.browser.AbpFilterEngine()
        assertEquals("example.co.uk", com.example.engine.browser.AbpFilterEngine.getRegistrableDomain("media.cdn.example.co.uk"))
        assertEquals("site.com", com.example.engine.browser.AbpFilterEngine.getRegistrableDomain("www.site.com"))
        assertEquals("example.com.mx", com.example.engine.browser.AbpFilterEngine.getRegistrableDomain("video.example.com.mx"))

        for (i in 1..20) {
            engine.recordCustomEvent(
                tabId = "t_flush",
                pageHost = "example.com",
                category = com.example.engine.browser.BlockCategory.AD,
                resourceType = com.example.engine.browser.RequestResourceType.SCRIPT,
                requestUrl = "https://ads.test/$i.js",
                matchedRule = "||ads.test^",
                immediateEmit = false
            )
        }
        engine.flushTabTelemetry("t_flush")
        val stats = engine.statsByTab.value["t_flush"]
        assertEquals(20, stats?.blockedAds)
        assertEquals(20, engine.logsByTab.value["t_flush"]?.size)
    }

    @Test
    fun `nativeAdBlockEngine degrades gracefully to Kotlin fallback when native lib is absent`() {
        val engine = com.example.engine.browser.NativeAdBlockEngine()
        assertFalse(engine.isAvailable)
        assertFalse(engine.compileAndCache(listOf("||ads.test^"), null))
        val blocker = AdBlocker(nativeBackend = engine)
        assertEquals(com.example.domain.model.AdBlockBackendKind.KOTLIN_FALLBACK, blocker.activeBackend.value)
        // First-party media on ambiguous subdomain ("stats") should not be broken
        val decision = blocker.evaluateRequest(
            requestUrl = "https://stats.videohost.example/thumb.mp4",
            pageHost = "www.videohost.example",
            resourceType = com.example.engine.browser.RequestResourceType.MEDIA,
            tabId = "t_fp"
        )
        assertFalse(decision.blocked)
    }
}




