package com.example.engine.media

import com.example.domain.model.StreamFormat
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeExtractorTest {

    @Test
    fun extractVideoId_supportsWatchShortsLiveAndShortLinks() {
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=12s"))
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://youtube.com/live/dQw4w9WgXcQ"))
        assertNull(YouTubeExtractor.extractVideoId("https://m.youtube.com/"))
        assertNull(YouTubeExtractor.extractVideoId("https://github.com/Derek-VeMo/D1dm"))
    }

    @Test
    fun parsePlayerResponse_buildsVideoHdDualAndAudioVariants() {
        val sampleJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": {
                "videoId": "dQw4w9WgXcQ",
                "title": "Demo Video HD",
                "author": "Canal Oficial",
                "lengthSeconds": "212"
              },
              "streamingData": {
                "formats": [
                  {
                    "itag": 18,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=18",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "bitrate": 500000,
                    "width": 640,
                    "height": 360,
                    "contentLength": "10485760",
                    "qualityLabel": "360p"
                  }
                ],
                "adaptiveFormats": [
                  {
                    "itag": 137,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=137",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "bitrate": 2400000,
                    "width": 1920,
                    "height": 1080,
                    "contentLength": "41943040",
                    "qualityLabel": "1080p"
                  },
                  {
                    "itag": 136,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=136",
                    "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
                    "bitrate": 1200000,
                    "width": 1280,
                    "height": 720,
                    "contentLength": "20971520",
                    "qualityLabel": "720p"
                  },
                  {
                    "itag": 140,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=140",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000,
                    "contentLength": "3145728"
                  }
                ]
              }
            }
        """.trimIndent()

        val extractor = YouTubeExtractor(OkHttpClient())
        val candidate = extractor.parsePlayerResponse(
            rawJson = sampleJson,
            videoId = "dQw4w9WgXcQ",
            pageUrl = "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            tabId = "tab1",
            clientUserAgent = "TestAgent/1.0"
        )

        assertNotNull(candidate)
        assertEquals("Demo Video HD.mp4", candidate!!.title)
        assertEquals("Canal Oficial", candidate.author)
        assertEquals(212.0, candidate.durationSec, 0.1)

        val hd1080 = candidate.variants.firstOrNull { it.height == 1080 }
        assertNotNull(hd1080)
        assertEquals(StreamFormat.DUAL_MP4, hd1080!!.formatOverride)
        assertEquals("https://rr1.googlevideo.com/videoplayback?itag=140", hd1080.audioUrl)
        assertFalse(hd1080.isAudioOnly)

        val muxed360 = candidate.variants.firstOrNull { it.height == 360 }
        assertNotNull(muxed360)
        assertEquals(StreamFormat.DIRECT, muxed360!!.formatOverride)

        val audioVariant = candidate.variants.firstOrNull { it.isAudioOnly }
        assertNotNull(audioVariant)
        assertTrue(audioVariant!!.label.contains("M4A"))
        assertEquals("audio/mp4", audioVariant.mimeType)
    }

    @Test
    fun parsePlayerResponse_excludesAv01WhenH264Exists() {
        val sampleJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": {
                "videoId": "abc12345678",
                "title": "Codec Test",
                "author": "Test",
                "lengthSeconds": "60"
              },
              "streamingData": {
                "formats": [
                  {
                    "itag": 18,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=18",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "bitrate": 500000,
                    "width": 640,
                    "height": 360,
                    "contentLength": "4000000",
                    "qualityLabel": "360p"
                  }
                ],
                "adaptiveFormats": [
                  {
                    "itag": 399,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=399",
                    "mimeType": "video/mp4; codecs=\"av01.0.08M.08\"",
                    "bitrate": 1800000,
                    "width": 1920,
                    "height": 1080,
                    "contentLength": "15000000",
                    "qualityLabel": "1080p"
                  },
                  {
                    "itag": 136,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=136",
                    "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
                    "bitrate": 1200000,
                    "width": 1280,
                    "height": 720,
                    "contentLength": "10000000",
                    "qualityLabel": "720p"
                  },
                  {
                    "itag": 140,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=140",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000,
                    "contentLength": "1000000"
                  }
                ]
              }
            }
        """.trimIndent()

        val extractor = YouTubeExtractor(OkHttpClient())
        val candidate = extractor.parsePlayerResponse(
            rawJson = sampleJson,
            videoId = "abc12345678",
            pageUrl = "https://m.youtube.com/watch?v=abc12345678",
            tabId = "tab1",
            clientUserAgent = "TestAgent/1.0"
        )

        assertNotNull(candidate)
        val videoVariants = candidate!!.variants.filter { !it.isAudioOnly }
        assertTrue(videoVariants.none { it.codecs.orEmpty().contains("av01", ignoreCase = true) })
        assertEquals(720, videoVariants.first().height)
        assertTrue(videoVariants.first().codecs.orEmpty().contains("avc1", ignoreCase = true))
    }

    @Test
    fun parsePlayerResponse_descramblesSignatureCipherUsingPlayerJs() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        try {
            val baseJs = """
                var ab={
                  r:function(a){a.reverse()},
                  s:function(a,b){a.splice(0,b)},
                  w:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}
                };
                deSig=function(a){a=a.split("");ab.s(a,1);ab.r(a);ab.w(a,2);return a.join("")};
            """.trimIndent()
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(baseJs))

            val cipher = "s=1abcd&sp=sig&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback%3Fitag%3D18"
            val sampleJson = """
                {
                  "playabilityStatus": { "status": "OK" },
                  "videoDetails": {
                    "videoId": "xyz12345678",
                    "title": "Cipher Video",
                    "author": "Test",
                    "lengthSeconds": "90"
                  },
                  "streamingData": {
                    "formats": [
                      {
                        "itag": 18,
                        "signatureCipher": "$cipher",
                        "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                        "bitrate": 500000,
                        "width": 640,
                        "height": 360,
                        "qualityLabel": "360p"
                      }
                    ]
                  }
                }
            """.trimIndent()

            val extractor = YouTubeExtractor(OkHttpClient())
            val candidate = extractor.parsePlayerResponse(
                rawJson = sampleJson,
                videoId = "xyz12345678",
                pageUrl = "https://m.youtube.com/watch?v=xyz12345678",
                tabId = "tab1",
                clientUserAgent = "TestAgent/1.0",
                requiresWebOrigin = true,
                baseJsUrl = server.url("/s/player/abc/base.js").toString()
            )

            assertNotNull(candidate)
            // "1abcd" -> splice(1) => "abcd" -> reverse => "dcba" -> swap(2) => "bcda"
            assertEquals(
                "https://rr1.googlevideo.com/videoplayback?itag=18&sig=bcda",
                candidate!!.variants.first().url
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parsePlayerResponse_extractsSubtitleTracks() {
        val sampleJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": {
                "videoId": "sub12345678",
                "title": "Subtitled Talk",
                "author": "Channel",
                "lengthSeconds": "120"
              },
              "captions": {
                "playerCaptionsTracklistRenderer": {
                  "captionTracks": [
                    {
                      "baseUrl": "https://www.youtube.com/api/timedtext?v=sub12345678&lang=es",
                      "languageCode": "es",
                      "name": { "simpleText": "Español" }
                    },
                    {
                      "baseUrl": "https://www.youtube.com/api/timedtext?v=sub12345678&lang=en&fmt=vtt",
                      "languageCode": "en",
                      "name": { "runs": [ { "text": "English" } ] }
                    }
                  ]
                }
              },
              "streamingData": {
                "formats": [
                  {
                    "itag": 18,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=18",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "bitrate": 500000,
                    "width": 640,
                    "height": 360,
                    "qualityLabel": "360p"
                  }
                ]
              }
            }
        """.trimIndent()

        val extractor = YouTubeExtractor(OkHttpClient())
        val candidate = extractor.parsePlayerResponse(
            rawJson = sampleJson,
            videoId = "sub12345678",
            pageUrl = "https://www.youtube.com/watch?v=sub12345678",
            tabId = "tab1",
            clientUserAgent = "TestAgent/1.0"
        )

        assertNotNull(candidate)
        assertEquals(2, candidate!!.subtitles.size)
        assertEquals("Español", candidate.subtitles[0].label)
        assertEquals("es", candidate.subtitles[0].languageCode)
        assertTrue(candidate.subtitles[0].url.contains("fmt=vtt"))
        assertEquals("English", candidate.subtitles[1].label)
        assertEquals("en", candidate.subtitles[1].languageCode)
    }
}
