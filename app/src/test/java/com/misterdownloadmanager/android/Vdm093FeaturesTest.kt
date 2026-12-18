package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.auth.AccountProvider
import com.misterdownloadmanager.android.auth.ConnectedAccountsManager
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.MediaConvertFormat
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.VdmStorage
import com.misterdownloadmanager.android.engine.DuplicateMatchHelper
import com.misterdownloadmanager.android.engine.MdnsResponder
import com.misterdownloadmanager.android.engine.MediaAnalysisResult
import com.misterdownloadmanager.android.engine.MediaMuxerHelper
import com.misterdownloadmanager.android.engine.WifiStreamServer
import com.misterdownloadmanager.android.engine.YtDlpManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Vdm093FeaturesTest {

    @Test
    fun `MediaMuxerHelper builds safe temp paths with container extension and exact multi-stage FFmpeg args`() {
        val outputMp4 = File("/tmp/Downloads/VDM/FaselHD/The Cabin in the Woods.mp4")
        val tmpMp4 = MediaMuxerHelper.tempOutputForFormat(outputMp4, MediaConvertFormat.MP4)
        assertEquals("The Cabin in the Woods.tmp.mp4", tmpMp4.name)
        assertFalse(tmpMp4.name.endsWith(".tmp"))

        val tmpMkv = MediaMuxerHelper.tempOutputForFormat(outputMp4, MediaConvertFormat.MKV)
        assertEquals("The Cabin in the Woods.tmp.mkv", tmpMkv.name)

        val stage1Args = MediaMuxerHelper.buildFfmpegArgs(
            ffmpegPath = "/data/app/libffmpeg.so",
            inputPath = "/storage/emulated/0/Download/The Cabin in the Woods.ts",
            outputPath = tmpMp4.absolutePath,
            container = ContainerFormat.MP4,
            useAacAdtsFilter = true,
            useHevcTag = false,
            muxerOverride = "mp4",
        )
        assertEquals("/storage/emulated/0/Download/The Cabin in the Woods.ts", stage1Args[stage1Args.indexOf("-i") + 1])
        assertTrue(stage1Args.contains("-nostdin"))
        assertTrue(stage1Args.contains("aac_adtstoasc"))
        assertTrue(stage1Args.contains("+faststart"))
        assertEquals("mp4", stage1Args[stage1Args.indexOf("-f") + 1])

        val stage2Args = MediaMuxerHelper.buildAudioReencodeArgs(
            ffmpegPath = "/data/app/libffmpeg.so",
            inputPath = "/storage/emulated/0/Download/The Cabin in the Woods.ts",
            outputPath = tmpMp4.absolutePath,
            targetFormat = MediaConvertFormat.MP4,
            useHevcTag = true,
        )
        assertEquals("copy", stage2Args[stage2Args.indexOf("-c:v") + 1])
        assertEquals("aac", stage2Args[stage2Args.indexOf("-c:a") + 1])
        assertEquals("hvc1", stage2Args[stage2Args.indexOf("-tag:v") + 1])

        val mp3Args = MediaMuxerHelper.buildMp3ConvertArgs(
            ffmpegPath = "/data/app/libffmpeg.so",
            inputPath = "/tmp/music_video.mp4",
            outputPath = "/tmp/music_video.tmp.mp3",
        )
        assertTrue(mp3Args.contains("-vn"))
        assertEquals("libmp3lame", mp3Args[mp3Args.indexOf("-c:a") + 1])

        val stderrMany = (1..20).joinToString("\n") { "line-$it" }
        val tailed = MediaMuxerHelper.tailMeaningfulLines(stderrMany, maxLines = 10).lines()
        assertEquals(10, tailed.size)
        assertEquals("line-11", tailed.first())
        assertEquals("line-20", tailed.last())
    }

    @Test
    fun `DuplicateMatchHelper prioritizes waitingForRefresh and ignores completed downloads`() {
        val now = 1_750_000_000_000L
        val completed = DownloadEntity(
            id = "done-1",
            url = "https://cdn1.example.com/old/movie.mp4",
            fileName = "The Cabin in the Woods.mp4",
            displayTitle = "The Cabin in the Woods",
            localTempPath = "/tmp/done-1.mp4",
            mimeType = "video/mp4",
            streamKind = StreamKind.HLS_M3U8,
            status = DownloadStatus.COMPLETED,
            segmentsDone = 100,
            segmentsTotal = 100,
        )
        val waitingRefresh = DownloadEntity(
            id = "wait-1",
            url = "https://expired-cdn.example.com/token1/master.m3u8",
            fileName = "The Cabin in the Woods.mp4",
            displayTitle = "The Cabin in the Woods",
            localTempPath = "/tmp/wait-1.ts",
            mimeType = "application/x-mpegURL",
            streamKind = StreamKind.HLS_M3U8,
            status = DownloadStatus.PAUSED,
            segmentsDone = 550,
            segmentsTotal = 1000,
            bytesDownloaded = 250_000_000L,
            waitingForRefresh = true,
            refreshRequestedAtMs = now - 60_000L,
        )

        val capture = IntentCaptureParser.parseFields(
            url = "https://fresh-cdn.example.net/token999/master.m3u8",
            mimeType = "application/x-mpegURL",
            extraTitle = "The Cabin in the Woods",
            hasExplicitDownloadExtras = true,
        )

        val matched = DuplicateMatchHelper.findBestIncompleteMatch(
            capture = capture,
            incompleteItems = listOf(completed, waitingRefresh),
            nowMs = now,
        )
        assertNotNull(matched)
        assertEquals("wait-1", matched!!.id)
        assertEquals(55, DuplicateMatchHelper.computeProgressPercent(matched))
    }

    @Test
    fun `IntentCaptureParser preserves FaselHD flow untouched and handles MagellanTV bare URL probes`() {
        // 1. FaselHD explicit MIME + extras untouched
        val faselCapture = IntentCaptureParser.parseFields(
            url = "https://edge01.scdns.io/hls/ep12_playlist.m3u8",
            mimeType = "application/x-mpegURL",
            extraAndroidFilename = "الحلقة_12",
            headers = mapOf("Referer" to "https://faselhd.link/"),
            hasExplicitDownloadExtras = true,
        ).copy(sourceApp = "com.flech.mathquiz")
        assertEquals(StreamKind.HLS_M3U8, faselCapture.streamKind)
        assertTrue(faselCapture.shouldShowCaptureDialog)
        assertTrue(faselCapture.hasExplicitDownloadExtras)
        assertEquals(
            "Downloads/VDM/FaselHD",
            VdmStorage.defaultDisplayPathFor(
                VdmStorage.categorize(
                    fileName = faselCapture.resolvedFileName,
                    mimeType = faselCapture.mimeType,
                    streamKind = faselCapture.streamKind,
                    url = faselCapture.url,
                    headers = faselCapture.headers,
                    sourceApp = faselCapture.sourceApp,
                ),
            ),
        )

        // 2. MagellanTV domain is NOT routed to yt-dlp
        assertFalse(IntentCaptureParser.isSocialOrStreamingPage("https://www.magellantv.com/watch/ancient-oceans"))
        val bareMagellan = IntentCaptureParser.parseFields(
            url = "https://cdn.magellantv.com/download/track?id=42",
            mimeType = null,
            hasExplicitDownloadExtras = false,
        )
        assertEquals(StreamKind.DIRECT, bareMagellan.streamKind)
        assertFalse(bareMagellan.hasExplicitDownloadExtras)
        assertTrue(bareMagellan.isBrowserPageOnly)

        // 3. Probe resolves downloadable video response vs webpage HTML
        assertTrue(
            IntentCaptureParser.isDownloadableProbeResponse(
                contentType = "video/mp4; charset=binary",
                contentDisposition = "attachment; filename=\"Ancient_Oceans_4K.mp4\"",
                finalUrl = "https://cdn.magellantv.com/download/track?id=42",
            ),
        )
        assertFalse(
            IntentCaptureParser.isDownloadableProbeResponse(
                contentType = "text/html; charset=utf-8",
                contentDisposition = null,
                finalUrl = "https://www.magellantv.com/browse",
            ),
        )
        assertEquals(
            "Documentary Episode 1.mp4",
            IntentCaptureParser.extractFileNameFromContentDisposition(
                "attachment; filename*=UTF-8''Documentary%20Episode%201.mp4",
            ),
        )
        val probedCapture = IntentCaptureParser.buildCaptureFromProbe(
            originalCapture = bareMagellan,
            probe = IntentCaptureParser.UrlProbeOutcome(
                finalUrl = "https://media.magellantv.com/files/stream_1080.mp4",
                contentType = "video/mp4",
                contentDisposition = "attachment; filename=\"Magellan_Space.mp4\"",
                contentLength = 123_456_789L,
            ),
            preferredContainer = ContainerFormat.MP4,
        )
        assertTrue(probedCapture.shouldShowCaptureDialog)
        assertFalse(probedCapture.isBrowserPageOnly)
        assertEquals("Magellan_Space.mp4", probedCapture.resolvedFileName)
    }

    @Test
    fun `MdnsResponder encodes and parses vdm local queries accurately and WifiStreamServer normalizes cast paths`() {
        // Build a synthetic mDNS query packet for "vdm.local." TYPE_A IN
        val qOut = ByteArrayOutputStream().apply {
            write(0x12); write(0x34) // Tx ID
            write(0x00); write(0x00) // Standard query flags
            write(0x00); write(0x01) // QDCOUNT = 1
            write(0x00); write(0x00) // ANCOUNT = 0
            write(0x00); write(0x00) // NSCOUNT = 0
            write(0x00); write(0x00) // ARCOUNT = 0
            MdnsResponder.encodeDnsName(this, "vdm.local")
            write(0x00); write(MdnsResponder.TYPE_A)
            write(0x80); write(MdnsResponder.CLASS_IN) // QU bit set
        }.toByteArray()

        val parsed = MdnsResponder.parseDnsQuery(qOut, qOut.size)
        assertNotNull(parsed)
        assertTrue(parsed!!.isQuery)
        assertTrue(parsed.unicastRequested)
        assertEquals(0x1234, parsed.transactionId)
        assertEquals(1, parsed.questions.size)
        assertEquals("vdm.local", parsed.questions[0].name)
        assertEquals(MdnsResponder.TYPE_A, parsed.questions[0].qType)

        // Response A record contains header + host + TYPE_A + 192.168.43.1
        val resp = MdnsResponder.buildMdnsARecordResponse(
            transactionId = 0,
            hostName = "vdm.local",
            ipv4 = "192.168.43.1",
            ttlSeconds = 60,
        )
        assertTrue(resp.size > 24)
        assertEquals(0x84, resp[2].toInt() and 0xFF) // QR=1, AA=1
        assertEquals(1, resp[7].toInt() and 0xFF) // ANCOUNT = 1
        val len = resp.size
        assertEquals(192, resp[len - 4].toInt() and 0xFF)
        assertEquals(168, resp[len - 3].toInt() and 0xFF)
        assertEquals(43, resp[len - 2].toInt() and 0xFF)
        assertEquals(1, resp[len - 1].toInt() and 0xFF)

        assertEquals("/", WifiStreamServer.normalizeCastRoute("/"))
        assertEquals("/", WifiStreamServer.normalizeCastRoute("/cast"))
        assertEquals("/", WifiStreamServer.normalizeCastRoute("/cast/"))
        assertEquals("/api/now-playing", WifiStreamServer.normalizeCastRoute("/cast/api/now-playing"))
    }

    @Test
    fun `ConnectedAccountsManager enforces PKCE S256 validity, never fakes unconfigured secrets, and isolates providers`() {
        val verifier = ConnectedAccountsManager.generateCodeVerifier()
        assertTrue(verifier.length >= 43)
        val challenge1 = ConnectedAccountsManager.computeS256CodeChallenge(verifier)
        val challenge2 = ConnectedAccountsManager.computeS256CodeChallenge(verifier)
        assertEquals(challenge1, challenge2)
        assertFalse(challenge1.contains('='))
        assertFalse(challenge1.contains('+'))
        assertFalse(challenge1.contains('/'))

        // Blank Client/App ID must never generate fake authorization URL
        assertNull(
            ConnectedAccountsManager.buildAuthorizationUrl(
                provider = AccountProvider.FACEBOOK,
                clientId = "   ",
                state = "st1",
                codeChallenge = challenge1,
            ),
        )
        val googleUrl = ConnectedAccountsManager.buildAuthorizationUrl(
            provider = AccountProvider.GOOGLE,
            clientId = "test-google-client-id",
            state = "state_abc",
            codeChallenge = challenge1,
        )
        assertNotNull(googleUrl)
        assertTrue(googleUrl!!.contains("code_challenge_method=S256"))
        assertTrue(googleUrl.contains("client_id=test-google-client-id"))

        // State mismatch must be rejected
        val mismatch = ConnectedAccountsManager.parseOAuthRedirect(
            uriString = "com.misterdownloadmanager.android://oauth2redirect?code=xyz&state=wrong",
            expectedState = "expected_state",
            expectedProvider = AccountProvider.GOOGLE,
        )
        assertFalse(mismatch.isSuccess)

        val valid = ConnectedAccountsManager.parseOAuthRedirect(
            uriString = "com.misterdownloadmanager.android://oauth2redirect?code=auth_987&state=expected_state",
            expectedState = "expected_state",
            expectedProvider = AccountProvider.INSTAGRAM,
        )
        assertTrue(valid.isSuccess)
        assertEquals("auth_987", valid.authorizationCode)
        assertEquals(AccountProvider.INSTAGRAM, valid.provider)

        // Strict provider cookie isolation (guest cookies ignored; FB never marks IG connected and vice versa)
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.FACEBOOK, "datr=guest; wd=1200x800"))
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.INSTAGRAM, "csrftoken=guest; mid=123"))
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.GOOGLE, "NID=guest; PREF=tz"))

        val fbSessionHeader = "c_user=1000999; xs=secretToken"
        assertTrue(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.FACEBOOK, fbSessionHeader))
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.INSTAGRAM, fbSessionHeader))
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.GOOGLE, fbSessionHeader))
        assertEquals("ID 1000999", ConnectedAccountsManager.extractSessionHint(AccountProvider.FACEBOOK, fbSessionHeader))

        val igSessionHeader = "ds_user_id=55443322; sessionid=igTok"
        assertTrue(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.INSTAGRAM, igSessionHeader))
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.FACEBOOK, igSessionHeader))
        assertFalse(ConnectedAccountsManager.hasAuthenticatedCookie(AccountProvider.GOOGLE, igSessionHeader))
        assertEquals("ID 55443322", ConnectedAccountsManager.extractSessionHint(AccountProvider.INSTAGRAM, igSessionHeader))
    }

    @Test
    fun `YtDlpManager AnalysisCache hits within TTL and invalidates on expiry or cookie change`() {
        var fakeClock = 10_000L
        val cache = YtDlpManager.AnalysisCache(
            ttlMs = 300_000L,
            clock = { fakeClock },
        )
        val sampleResult = MediaAnalysisResult(
            url = "https://www.youtube.com/watch?v=abc123",
            title = "Cached Sample",
            uploader = "Creator",
            durationSec = 120L,
            thumbnailUrl = null,
            videoFormats = emptyList(),
            audioFormats = emptyList(),
            subtitles = emptyList(),
        )

        val keyNoCookie = YtDlpManager.AnalysisCache.buildKey("https://www.youtube.com/watch?v=abc123/", hasCookies = false)
        val keyWithCookie = YtDlpManager.AnalysisCache.buildKey("https://www.youtube.com/watch?v=abc123", hasCookies = true)

        cache.put(keyNoCookie, sampleResult)
        assertEquals(sampleResult, cache.get(keyNoCookie))
        assertNull(cache.get(keyWithCookie))

        // Still valid before TTL
        fakeClock += 200_000L
        assertEquals(sampleResult, cache.get(keyNoCookie))

        // Expires cleanly after TTL
        fakeClock += 150_000L
        assertNull(cache.get(keyNoCookie))
    }
}
