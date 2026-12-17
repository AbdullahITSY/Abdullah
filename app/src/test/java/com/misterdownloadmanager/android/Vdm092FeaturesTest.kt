package com.misterdownloadmanager.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.HtmlMediaLinkExtractor
import com.misterdownloadmanager.android.engine.WifiStreamServer
import com.misterdownloadmanager.android.engine.WifiStreamTarget
import com.misterdownloadmanager.android.engine.YtDlpCookieManager
import com.misterdownloadmanager.android.engine.YtDlpManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.File
import java.net.Socket
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class Vdm092FeaturesTest {

    @Test
    fun `WifiStreamServer reuses persistent HTTP Keep-Alive socket, serves permanent cast HTML, 206 byte ranges, and progress sync`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempVideo = File.createTempFile("vdm_cast_test_", ".mp4")
        val payloadBytes = ByteArray(4096) { i -> (i and 0xFF).toByte() }
        tempVideo.writeBytes(payloadBytes)

        val capturedProgress = AtomicLong(-1L)
        val server = WifiStreamServer(
            context = context,
            initialTarget = WifiStreamTarget(
                downloadId = "dl-cast-1",
                title = "Sample Cast Video.mp4",
                directOrCompletedPath = tempVideo.absolutePath,
                subtitleVtt = null,
                startOffsetMs = 15_000L,
            ),
            downloadLookup = { null },
            onProgressUpdate = { _, posMs -> capturedProgress.set(posMs) },
            onFirstVideoByteServed = {},
            onActivity = {},
        )

        try {
            val port = server.start(0)
            assertTrue(port > 0)
            assertEquals("http://192.168.1.50:$port/cast/", server.buildStreamUrl("192.168.1.50"))
            assertEquals("http://vdm.local:$port/cast/", server.buildMdnsUrl())

            // Use ONE raw TCP socket to send 4 sequential HTTP/1.1 Keep-Alive requests
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5000
                val out = socket.getOutputStream()
                val input = BufferedInputStream(socket.getInputStream())

                // 1) Permanent cast page (/cast/)
                out.write(
                    ("GET /cast/ HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: keep-alive\r\n\r\n")
                        .toByteArray(),
                )
                out.flush()
                val htmlResp = readHttpResponse(input)
                assertTrue(htmlResp.statusLine.contains("200 OK"))
                assertTrue(htmlResp.headers["connection"].orEmpty().contains("keep-alive", ignoreCase = true))
                val htmlText = htmlResp.body.toString(Charsets.UTF_8)
                assertTrue(htmlText.contains("VDM Cast Player"))
                assertTrue(htmlText.contains("Video Brightness"))

                // 2) Now Playing API
                out.write(
                    ("GET /api/now-playing HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: keep-alive\r\n\r\n")
                        .toByteArray(),
                )
                out.flush()
                val nowResp = readHttpResponse(input)
                assertTrue(nowResp.statusLine.contains("200 OK"))
                val nowJson = JSONObject(nowResp.body.toString(Charsets.UTF_8))
                assertTrue(nowJson.getBoolean("active"))
                assertEquals("Sample Cast Video.mp4", nowJson.getString("title"))
                assertEquals(15.0, nowJson.getDouble("startOffsetSec"), 0.01)

                // 3) 206 Partial Content Range slicing on media file
                out.write(
                    ("GET /video HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nRange: bytes=100-355\r\nConnection: keep-alive\r\n\r\n")
                        .toByteArray(),
                )
                out.flush()
                val rangeResp = readHttpResponse(input)
                assertTrue(rangeResp.statusLine.contains("206 Partial Content"))
                assertEquals("bytes 100-355/4096", rangeResp.headers["content-range"])
                assertEquals(256, rangeResp.body.size)
                assertEquals(payloadBytes.copyOfRange(100, 356).toList(), rangeResp.body.toList())

                // 4) Progress sync POST on same kept-alive socket
                val postBody = """{"downloadId":"dl-cast-1","positionMs":42500}"""
                out.write(
                    ("POST /api/progress HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nContent-Type: application/json\r\nContent-Length: ${postBody.length}\r\nConnection: close\r\n\r\n$postBody")
                        .toByteArray(),
                )
                out.flush()
                val progResp = readHttpResponse(input)
                assertTrue(progResp.statusLine.contains("200 OK"))
                assertEquals(42_500L, capturedProgress.get())
            }
        } finally {
            server.stop()
            tempVideo.delete()
        }
    }

    @Test
    fun `IntentCaptureParser cleans punctuation, unwraps redirect wrappers, and detects social hosts cleanly`() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            IntentCaptureParser.cleanSharedUrl("  https://www.youtube.com/watch?v=dQw4w9WgXcQ).!  "),
        )
        assertEquals(
            "https://www.tiktok.com/@creator/video/123456789",
            IntentCaptureParser.cleanSharedUrl(
                "https://l.facebook.com/l.php?u=https%3A%2F%2Fwww.tiktok.com%2F%40creator%2Fvideo%2F123456789&h=AT0",
            ),
        )
        assertEquals(
            "https://cdn.example.com/movie.mp4",
            IntentCaptureParser.cleanSharedUrl(
                "https://www.google.com/url?q=https%3A%2F%2Fcdn.example.com%2Fmovie.mp4&sa=U",
            ),
        )

        assertTrue(IntentCaptureParser.isSocialOrStreamingPage("https://vm.tiktok.com/ZM8abc123/"))
        assertTrue(IntentCaptureParser.isSocialOrStreamingPage("https://x.com/user/status/999"))
        assertTrue(IntentCaptureParser.isSocialOrStreamingPage("https://youtu.be/abc123"))
        assertFalse(IntentCaptureParser.isSocialOrStreamingPage("https://cdn.example.com/files/archive.mp4"))

        val directParsed = IntentCaptureParser.parseFields("https://cdn.example.com/download/video.mp4")
        assertEquals(StreamKind.DIRECT, directParsed.streamKind)
    }

    @Test
    fun `YtDlpManager checks staleness, detects bot auth errors, and handles unheighted or single-format JSON`() {
        assertTrue(YtDlpManager.isVersionStale("2024.01.01", LocalDate.of(2026, 12, 17)))
        assertFalse(YtDlpManager.isVersionStale("2026.12.10", LocalDate.of(2026, 12, 17)))
        assertTrue(YtDlpManager.isVersionStale(null))

        assertTrue(YtDlpManager.isBotOrAuthError("ERROR: Sign in to confirm you're not a bot"))
        assertTrue(YtDlpManager.isBotOrAuthError("Use --cookies for authentication (HTTP Error 403)"))
        assertFalse(YtDlpManager.isBotOrAuthError("Network timeout after 30s"))

        // Progressive TikTok-style format lacking `height`
        val tiktokJson = JSONObject().apply {
            put("title", "TikTok Clip")
            put("formats", JSONArray().apply {
                put(JSONObject().apply {
                    put("format_id", "download")
                    put("vcodec", "h264")
                    put("acodec", "aac")
                    put("ext", "mp4")
                    put("filesize", 1_500_000L)
                })
            })
        }
        val parsedTikTok = YtDlpManager.parseAnalysisJson("https://www.tiktok.com/@a/video/1", tiktokJson)
        assertEquals("TikTok Clip", parsedTikTok.title)
        assertTrue(parsedTikTok.videoFormats.any { it.formatSelector == "download" && it.resolutionLabel == "Original" })

        // Root url + format_id fallback without `formats` array
        val rootOnlyJson = JSONObject().apply {
            put("title", "Instagram Reel")
            put("url", "https://cdn.ig.example/reel.mp4")
            put("format_id", "mp4_hd")
            put("ext", "mp4")
            put("filesize", 2_000_000L)
        }
        val parsedIg = YtDlpManager.parseAnalysisJson("https://www.instagram.com/reel/xyz/", rootOnlyJson)
        assertTrue(parsedIg.videoFormats.any { it.formatSelector == "mp4_hd" })
    }

    @Test
    fun `YtDlpCookieManager builds valid Netscape cookie file from WebView cookie headers`() {
        val netscape = YtDlpCookieManager.buildNetscapeFromHeaderMap(
            mapOf(
                ".youtube.com" to "VISITOR_INFO1_LIVE=abc123; PREF=tz=UTC",
                "google.com" to "SID=xyz789; HSID=def456",
            ),
        )
        assertTrue(netscape.startsWith("# Netscape HTTP Cookie File"))
        assertEquals(4, YtDlpCookieManager.countCookieEntries(netscape))
        assertTrue(netscape.contains(".youtube.com\tTRUE\t/\tTRUE\t"))
        assertTrue(netscape.contains(".google.com\tTRUE\t/\tTRUE\t"))

        val reNormalized = YtDlpCookieManager.normalizeNetscapeCookies("# comment\r\n\r\n$netscape")
        assertEquals(4, YtDlpCookieManager.countCookieEntries(reNormalized))
    }

    @Test
    fun `HtmlMediaLinkExtractor distinguishes HTML pages from media and extracts embedded video tags`() {
        assertTrue(HtmlMediaLinkExtractor.isHtmlContentType("text/html; charset=UTF-8"))
        assertTrue(HtmlMediaLinkExtractor.isHtmlContentType("application/xhtml+xml"))
        assertFalse(HtmlMediaLinkExtractor.isHtmlContentType("video/mp4"))

        assertTrue(HtmlMediaLinkExtractor.shouldRejectHtmlPayload("movie.mp4"))
        assertFalse(HtmlMediaLinkExtractor.shouldRejectHtmlPayload("page.html"))

        val htmlWithOg = """
            <html><head>
            <meta property="og:video" content="https://cdn.site.com/stream/master.m3u8?token=abc&amp;v=1" />
            </head><body></body></html>
        """.trimIndent()
        val extractedOg = HtmlMediaLinkExtractor.extractDirectMedia(htmlWithOg, "https://site.com/watch/1")
        assertNotNull(extractedOg)
        assertTrue(extractedOg!!.isHls)
        assertEquals("https://cdn.site.com/stream/master.m3u8?token=abc&v=1", extractedOg.url)

        val htmlWithVideoTag = """
            <html><body><video><source src="/cdn/episode_1.mp4" type="video/mp4"></video></body></html>
        """.trimIndent()
        val extractedSrc = HtmlMediaLinkExtractor.extractDirectMedia(htmlWithVideoTag, "https://site.com/watch/2")
        assertNotNull(extractedSrc)
        assertFalse(extractedSrc!!.isHls)
        assertEquals("https://site.com/cdn/episode_1.mp4", extractedSrc.url)

        val plainArticleHtml = "<html><body><h1>News Article</h1><p>No media here.</p></body></html>"
        assertNull(HtmlMediaLinkExtractor.extractDirectMedia(plainArticleHtml, "https://news.example.com/1"))
    }

    @Test
    fun `AdultContentBlocker blocks adult domains, TLDs, redirect wrappers, avoids false positives, and enforces SafeSearch`() {
        assertTrue(AdultContentBlocker.isBlocked("https://www.pornhub.com/view_video.php?viewkey=123"))
        assertTrue(AdultContentBlocker.isBlocked("https://example.xxx/gallery"))
        assertTrue(AdultContentBlocker.isBlocked("https://sub.xvideos.com/video1"))
        assertTrue(
            AdultContentBlocker.isBlocked(
                "https://l.facebook.com/l.php?u=https%3A%2F%2Fxnxx.com%2Fvideo",
            ),
        )

        // Zero false positives on legitimate domains with innocent substrings ("sex")
        assertFalse(AdultContentBlocker.isBlocked("https://www.middlesex.gov/services"))
        assertFalse(AdultContentBlocker.isBlocked("https://en.wikipedia.org/wiki/Sussex"))
        assertFalse(AdultContentBlocker.isBlocked("https://github.com/torvalds/linux"))

        // Mandatory SafeSearch override (zero opt-out)
        val enforcedGoogle = AdultContentBlocker.enforceSafeSearch("https://www.google.com/search?q=android&safe=off")
        assertTrue(enforcedGoogle.contains("safe=active"))
        assertFalse(enforcedGoogle.contains("safe=off"))

        val enforcedDdg = AdultContentBlocker.enforceSafeSearch("https://duckduckgo.com/?q=kotlin&kp=-2")
        assertTrue(enforcedDdg.contains("kp=1"))
        assertFalse(enforcedDdg.contains("kp=-2"))

        val enforcedBing = AdultContentBlocker.enforceSafeSearch("https://www.bing.com/images/search?q=nature&adlt=off")
        assertTrue(enforcedBing.contains("adlt=strict"))
        assertFalse(enforcedBing.contains("adlt=off"))
    }

    @Test
    fun `SkinToneImageFilter permits small UI icons and landscapes while flagging high skin-chrominance thumbnails`() {
        val skinColor = (0xFF shl 24) or (215 shl 16) or (160 shl 8) or 125
        val skyBlue = (0xFF shl 24) or (45 shl 16) or (140 shl 8) or 225

        // Small UI badge (<64x64) is always ignored even if warm colored
        val smallIcon = IntArray(40 * 40) { skinColor }
        assertFalse(SkinToneImageFilter.shouldBlockArgbPixels(smallIcon, 40, 40))

        // Large landscape blue sky photo (96x96) is allowed
        val landscape = IntArray(96 * 96) { skyBlue }
        assertFalse(SkinToneImageFilter.shouldBlockArgbPixels(landscape, 96, 96))

        // Large 96x96 image dominated by skin chrominance is flagged
        val explicitThumb = IntArray(96 * 96) { skinColor }
        assertTrue(SkinToneImageFilter.shouldBlockArgbPixels(explicitThumb, 96, 96))
    }

    private data class SimpleHttpResponse(
        val statusLine: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private fun readHttpResponse(input: BufferedInputStream): SimpleHttpResponse {
        fun readLine(): String {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b == -1 || b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
            }
            return sb.toString()
        }
        val statusLine = readLine()
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var readTotal = 0
        while (readTotal < len) {
            val r = input.read(body, readTotal, len - readTotal)
            if (r <= 0) break
            readTotal += r
        }
        return SimpleHttpResponse(statusLine, headers, body.copyOf(readTotal))
    }
}
