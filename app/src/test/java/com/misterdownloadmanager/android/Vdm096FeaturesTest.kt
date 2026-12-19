package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.MediaConvertFormat
import com.misterdownloadmanager.android.data.VdmDatabase
import com.misterdownloadmanager.android.engine.MediaMuxerHelper
import com.misterdownloadmanager.android.engine.RemoteStreamProxy
import com.misterdownloadmanager.android.engine.SnaptubeMediaContract
import com.misterdownloadmanager.android.engine.WifiStreamServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Vdm096FeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun snaptubeContractParsesProgressiveAdaptiveAudioAndDefaultsExternalSubtitles() {
        val adaptiveJson = """
            {
              "schema_version": "1.0",
              "source_app": "snaptube-7.67.1",
              "title": "Sample Movie",
              "unknown_future_field": { "ignored": true },
              "headers": { "Referer": "https://origin.example.com/" },
              "video": {
                "url": "https://cdn.example.com/v1080.mp4",
                "mime_type": "video/mp4",
                "width": 1920,
                "height": 1080
              },
              "audio_tracks": [
                {
                  "url": "https://cdn.example.com/a_en.m4a",
                  "language": "en",
                  "label": "English",
                  "is_default": true
                },
                {
                  "url": "https://cdn.example.com/a_ar.m4a",
                  "language": "ar",
                  "label": "Arabic"
                }
              ],
              "subtitles": [
                {
                  "url": "https://cdn.example.com/sub_ar.srt",
                  "language": "ar",
                  "format": "srt"
                }
              ]
            }
        """.trimIndent()

        val result = SnaptubeMediaContract.parse(adaptiveJson)
        assertTrue(result is SnaptubeMediaContract.ParseResult.Success)
        val payload = (result as SnaptubeMediaContract.ParseResult.Success).payload
        assertEquals("1.0", payload.schemaVersion)
        assertEquals("snaptube-7.67.1", payload.sourceApp)
        assertFalse(payload.isPlaylist)
        assertEquals(1, payload.items.size)

        val item = payload.items.first()
        assertEquals(SnaptubeMediaContract.MediaJobKind.ADAPTIVE_VIDEO_AUDIO, item.kind)
        assertEquals("https://cdn.example.com/v1080.mp4", item.primaryUrl())
        assertEquals(2, item.audioTracks.size)
        assertEquals("en", item.audioTracks[0].language)
        assertEquals("ar", item.audioTracks[1].language)
        assertEquals(1, item.subtitles.size)
        // Confirmed user default: external files in subtitles/ folder when omitted
        assertEquals(SnaptubeMediaContract.SubtitleMode.EXTERNAL, item.processing.subtitleMode)
        assertTrue(item.processing.preserveTsOnMp4Failure)

        val audioOnlyJson = """
            {
              "schema_version": "1.0",
              "type": "audio",
              "title": "Podcast Episode",
              "url": "https://cdn.example.com/ep1.m4a",
              "processing": { "subtitle_mode": "embedded" }
            }
        """.trimIndent()
        val audioRes = SnaptubeMediaContract.parse(audioOnlyJson) as SnaptubeMediaContract.ParseResult.Success
        val audioItem = audioRes.payload.items.first()
        assertEquals(SnaptubeMediaContract.MediaJobKind.AUDIO_ONLY, audioItem.kind)
        assertEquals(SnaptubeMediaContract.SubtitleMode.EMBEDDED, audioItem.processing.subtitleMode)
    }

    @Test
    fun snaptubeContractOrdersPlaylistItemsAndFormatsPrefix() {
        val playlistJson = """
            {
              "schema_version": "1.0",
              "playlist": {
                "title": "Documentary Series",
                "items": [
                  {
                    "index": 2,
                    "title": "Second Episode",
                    "url": "https://cdn.example.com/ep2.mp4"
                  },
                  {
                    "index": 1,
                    "title": "First: Episode?",
                    "url": "https://cdn.example.com/ep1.mp4"
                  }
                ]
              }
            }
        """.trimIndent()

        val res = SnaptubeMediaContract.parse(playlistJson) as SnaptubeMediaContract.ParseResult.Success
        assertTrue(res.payload.isPlaylist)
        assertEquals("Documentary Series", res.payload.playlistTitle)
        assertEquals(2, res.payload.items.size)
        assertEquals(1, res.payload.items[0].index)
        assertEquals(2, res.payload.items[1].index)
        assertTrue(res.payload.items[0].formattedOrderedTitle(2).startsWith("001 - "))
        assertTrue(res.payload.items[1].formattedOrderedTitle(2).startsWith("002 - "))
    }

    @Test
    fun snaptubeContractRejectsMalformedMissingSchemaUnsupportedVersionAndNonHttpSchemes() {
        val malformed = """{ "schema_version": "1.0", "url": "https://cdn.example.com/v.mp4", """
        assertTrue(SnaptubeMediaContract.parse(malformed) is SnaptubeMediaContract.ParseResult.Invalid)
        val parsedIntent = IntentCaptureParser.parseStructuredJsonText(malformed, preferredContainer = ContainerFormat.MP4)
        assertNotNull(parsedIntent.payloadError)
        assertNull(parsedIntent.structuredPayload)

        val missingSchema = """{ "url": "https://cdn.example.com/v.mp4" }"""
        assertTrue(SnaptubeMediaContract.parse(missingSchema) is SnaptubeMediaContract.ParseResult.Invalid)

        val badVersion = """{ "schema_version": "9.9", "url": "https://cdn.example.com/v.mp4" }"""
        assertTrue(SnaptubeMediaContract.parse(badVersion) is SnaptubeMediaContract.ParseResult.Invalid)

        val fileScheme = """{ "schema_version": "1.0", "url": "file:///etc/passwd" }"""
        assertTrue(SnaptubeMediaContract.parse(fileScheme) is SnaptubeMediaContract.ParseResult.Invalid)

        val jsScheme = """{ "schema_version": "1.0", "video": { "url": "https://cdn.example.com/v.mp4" }, "subtitles": [{ "url": "javascript:alert(1)", "language": "en" }] }"""
        assertTrue(SnaptubeMediaContract.parse(jsScheme) is SnaptubeMediaContract.ParseResult.Invalid)

        // Plain URL still treated as NotJson
        assertTrue(SnaptubeMediaContract.parse("https://cdn.example.com/movie.mp4") is SnaptubeMediaContract.ParseResult.NotJson)
    }

    @Test
    fun ffmpegArgsEnforceTsDeepProbeExplicitMapsNoShortestAndAvSyncAlignment() {
        val tsArgs = MediaMuxerHelper.buildFfmpegArgs(
            ffmpegPath = "/bin/ffmpeg",
            inputPath = "/tmp/stream.ts",
            outputPath = "/tmp/out.tmp.mp4",
            container = ContainerFormat.MP4,
            useAacAdtsFilter = true,
            useHevcTag = false,
            isTsInput = true,
            hasAudio = true,
        )
        assertTrue(tsArgs.contains("-analyzeduration"))
        assertTrue(tsArgs.contains("-probesize"))
        assertTrue(tsArgs.contains("-map"))
        assertTrue(tsArgs.contains("0:v:0?"))
        assertTrue(tsArgs.contains("0:a:0?"))
        assertTrue(tsArgs.contains("aac_adtstoasc"))
        assertFalse("Must not use blind -shortest", tsArgs.contains("-shortest"))

        val adaptiveArgs = MediaMuxerHelper.buildAdaptiveMuxArgs(
            ffmpegPath = "/bin/ffmpeg",
            videoPath = "/tmp/video.mp4",
            audioPaths = listOf("/tmp/a_en.m4a", "/tmp/a_ar.m4a"),
            outputPath = "/tmp/out.tmp.mp4",
            container = ContainerFormat.MP4,
            reencodeAudio = true,
            audioOffsetSec = 0.25,
            useHevcTag = true,
            audioLanguages = listOf("en", "ar"),
        )
        assertTrue(adaptiveArgs.contains("-itsoffset"))
        assertTrue(adaptiveArgs.contains("0.2500"))
        assertTrue(adaptiveArgs.contains("0:v:0"))
        assertTrue(adaptiveArgs.contains("1:a:0"))
        assertTrue(adaptiveArgs.contains("2:a:0"))
        assertTrue(adaptiveArgs.contains("aresample=async=1:first_pts=0"))
        assertTrue(adaptiveArgs.contains("language=en"))
        assertTrue(adaptiveArgs.contains("language=ar"))
        assertTrue(adaptiveArgs.contains("hvc1"))
        assertFalse(adaptiveArgs.contains("-shortest"))

        val reencodeArgs = MediaMuxerHelper.buildAudioReencodeArgs(
            ffmpegPath = "/bin/ffmpeg",
            inputPath = "/tmp/stream.ts",
            outputPath = "/tmp/out.tmp.mp4",
            targetFormat = MediaConvertFormat.MP4,
            useHevcTag = false,
            isTsInput = true,
            audioOffsetSec = -0.15,
        )
        assertTrue(reencodeArgs.contains("-analyzeduration"))
        assertTrue(reencodeArgs.contains("-itsoffset"))
        assertTrue(reencodeArgs.contains("-0.1500"))
        assertTrue(reencodeArgs.contains("aresample=async=1:first_pts=0"))
    }

    @Test
    fun remoteStreamProxyStreamsOver16MbHandlesHeadAndPreserves206ContentRange() {
        val eighteenMb = 18 * 1024 * 1024
        val smallSeg = ByteArray(1024) { (it % 127).toByte() }
        val headReceived = AtomicBoolean(false)

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (req.method == "HEAD") {
                    headReceived.set(true)
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "video/mp4")
                        .header("Content-Length", eighteenMb.toString())
                        .header("Accept-Ranges", "bytes")
                        .body(ByteArray(0).toResponseBody(null))
                        .build()
                }
                if (url.contains("large.mp4")) {
                    val payload = ByteArray(eighteenMb) { 0x42 }
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "video/mp4")
                        .header("Content-Length", eighteenMb.toString())
                        .header("Accept-Ranges", "bytes")
                        .body(payload.toResponseBody("video/mp4".toMediaType()))
                        .build()
                }
                // Partial 206 segment
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Type", "video/mp2t")
                    .header("Content-Length", smallSeg.size.toString())
                    .header("Content-Range", "bytes 0-1023/4096")
                    .header("Accept-Ranges", "bytes")
                    .body(smallSeg.toResponseBody("video/mp2t".toMediaType()))
                    .build()
            }
            .build()

        val proxy = RemoteStreamProxy(client = mockClient)

        // HEAD must return empty body
        proxy.openStream("https://cdn.example.com/large.mp4", headOnly = true).use { head ->
            assertEquals(200, head.statusCode)
            assertTrue(headReceived.get())
            assertEquals(eighteenMb.toLong(), head.contentLength)
            assertNull(head.stream)
        }

        // Large >16 MB progressive video streams completely without truncation
        proxy.openStream("https://cdn.example.com/large.mp4").use { streamHandle ->
            assertEquals(200, streamHandle.statusCode)
            val totalRead = streamHandle.stream!!.use { input ->
                val buf = ByteArray(64 * 1024)
                var count = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r == -1) break
                    count += r
                }
                count
            }
            assertEquals(eighteenMb.toLong(), totalRead)
        }

        // Cached 206 response must preserve statusCode=206 and Content-Range on cache hit
        proxy.openStream("https://cdn.example.com/seg.ts", rangeHeader = "bytes=0-1023").use { first ->
            assertEquals(206, first.statusCode)
            assertEquals("bytes 0-1023/4096", first.contentRange)
            assertFalse(first.fromCache)
        }
        proxy.openStream("https://cdn.example.com/seg.ts", rangeHeader = "bytes=0-1023").use { second ->
            assertEquals(206, second.statusCode)
            assertEquals("bytes 0-1023/4096", second.contentRange)
            assertTrue(second.fromCache)
        }

        // Non-HTTP scheme must be rejected
        var threw = false
        try {
            proxy.openStream("file:///etc/passwd")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun logRedactionMasksCookiesBearerTokensPasswordsAndSignedQueries() {
        val raw = "GET https://cdn.example.com/v.mp4?token=abc123&sig=deadbeef&expires=999\n" +
            "Authorization: Bearer super_secret_jwt_value\n" +
            "Cookie: sessionid=xyz987\n" +
            "password=myPass123"
        val redacted = LogRedaction.redact(raw)
        assertFalse(redacted.contains("super_secret_jwt_value"))
        assertFalse(redacted.contains("xyz987"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("deadbeef"))
    }

    @Test
    fun databaseMigration6To7IsRegisteredAndValid() {
        val m = VdmDatabase.MIGRATION_6_7
        assertEquals(6, m.startVersion)
        assertEquals(7, m.endVersion)
    }

    @Test
    fun wifiStreamServerBlocksTraversalOutsideRoot() {
        val root = tempFolder.newFolder("VDM")
        val inside = File(root, "subtitles").apply { mkdirs() }
        val srt = File(inside, "ep1.ar.srt").apply { writeText("1\n00:00:00,000 --> 00:00:01,000\nمرحبا") }
        val resolved = WifiStreamServer.resolveSandboxedFile(root, "subtitles/ep1.ar.srt")
        assertNotNull(resolved)
        assertEquals(srt.canonicalPath, resolved?.canonicalPath)
        assertNull(WifiStreamServer.resolveSandboxedFile(root, "../../etc/hosts"))
    }
}
