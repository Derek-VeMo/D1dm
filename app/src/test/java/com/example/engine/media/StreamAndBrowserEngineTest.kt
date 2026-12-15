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
}



