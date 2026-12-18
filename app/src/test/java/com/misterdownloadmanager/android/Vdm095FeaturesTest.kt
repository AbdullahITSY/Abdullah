package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.engine.RemoteStreamProxy
import com.misterdownloadmanager.android.engine.WifiStreamServer
import com.misterdownloadmanager.android.engine.YtDlpManager
import com.misterdownloadmanager.android.ui.player.AtmosProfile
import com.misterdownloadmanager.android.ui.player.AudioDspState
import com.misterdownloadmanager.android.ui.player.EqPreset
import com.misterdownloadmanager.android.ui.player.VdmAudioDspProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class Vdm095FeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun magicBytesSniffApkAndCommonFormats() {
        val apkHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "AndroidManifest.xml".toByteArray(Charsets.ISO_8859_1)
        assertEquals(
            "apk",
            HttpHeaderClient.sniffExtensionFromMagicBytes(apkHeader, "https://example.com/file?id=1", "application/octet-stream"),
        )
        assertEquals(
            "apk",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04), "https://example.com/app.apk", "text/plain"),
        )
        assertEquals(
            "zip",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00), "https://example.com/archive", "application/octet-stream"),
        )
        assertEquals(
            "pdf",
            HttpHeaderClient.sniffExtensionFromMagicBytes("%PDF-1.7".toByteArray(Charsets.ISO_8859_1)),
        )
        assertEquals(
            "rar",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)),
        )
        assertEquals(
            "7z",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)),
        )
        assertEquals(
            "mp4",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18) + "ftypisom".toByteArray(Charsets.ISO_8859_1)),
        )
        assertEquals(
            "mkv",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00)),
        )
        assertEquals(
            "ts",
            HttpHeaderClient.sniffExtensionFromMagicBytes(byteArrayOf(0x47, 0x40, 0x00, 0x10)),
        )
        assertEquals(
            "mp3",
            HttpHeaderClient.sniffExtensionFromMagicBytes("ID3\u0003\u0000\u0000".toByteArray(Charsets.ISO_8859_1)),
        )
    }

    @Test
    fun apkMagicBytesNeverBecomeMp4OrTxt() {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "classes.dex".toByteArray(Charsets.ISO_8859_1)
        val resolved = IntentCaptureParser.resolveSmartFileName(
            url = "https://cdn.example.com/get?item=app.apk",
            mimeType = "text/plain",
            candidateTitle = "installer.txt",
            streamKind = StreamKind.DIRECT,
            container = ContainerFormat.MP4,
            magicBytes = apkBytes,
        )
        assertTrue("Expected .apk extension but got $resolved", resolved.endsWith(".apk"))
    }

    @Test
    fun normalVideoDownloadsPreserveNativeExtension() {
        val mkv = IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = "movie.mkv",
            url = "https://cdn.example.com/movie.mkv",
            streamKind = StreamKind.DIRECT,
            container = ContainerFormat.MP4,
            mimeType = "video/x-matroska",
        )
        assertEquals("movie.mkv", mkv)

        val webm = IntentCaptureParser.resolveSmartFileName(
            url = "https://cdn.example.com/clip.webm",
            mimeType = "video/webm",
            candidateTitle = "clip.webm",
            streamKind = StreamKind.DIRECT,
            container = ContainerFormat.MP4,
        )
        assertEquals("clip.webm", webm)
    }

    @Test
    fun youtubeUsesNoLoginClientFallbackChain() {
        val arg0 = YtDlpManager.buildYoutubeExtractorArg(hasCookies = true, attempt = 0)
        assertEquals("youtube:player_client=ios,android,tv_embedded,mweb", arg0)

        val arg1 = YtDlpManager.buildYoutubeExtractorArg(hasCookies = false, attempt = 1)
        assertEquals("youtube:player_client=android,tv_embedded,mweb", arg1)

        val arg2 = YtDlpManager.buildYoutubeExtractorArg(hasCookies = false, attempt = 2)
        assertEquals("youtube:player_client=tv_embedded,mweb", arg2)

        val arg3 = YtDlpManager.buildYoutubeExtractorArg(hasCookies = false, attempt = 3)
        assertEquals("youtube:player_client=mweb", arg3)
    }

    @Test
    fun audioDspDefaultsToMoviesAtmosAndSoftLimits200PercentBoost() {
        val defaults = AudioDspState()
        assertTrue(defaults.atmosEnabled)
        assertEquals(AtmosProfile.MOVIES, defaults.atmosProfile)

        val dsp = VdmAudioDspProcessor()
        dsp.updateState(
            AudioDspState(
                eqPreset = EqPreset.BASS_BOOST,
                eqBandsDb = listOf(12f, 12f, 6f, 6f, 12f),
                atmosEnabled = true,
                atmosProfile = AtmosProfile.DYNAMIC,
                volumeBoostPercent = 200,
            ),
        )

        var maxAbs = 0f
        repeat(1024) { i ->
            val inp = if (i % 2 == 0) 1.0f else -1.0f
            val (l, r) = dsp.processStereoSample(inp, -inp * 0.8f)
            assertTrue(l.isFinite() && r.isFinite())
            maxAbs = maxOf(maxAbs, abs(l), abs(r))
        }
        assertTrue("Expected tanh soft-limiter <= 0.99 but got $maxAbs", maxAbs <= 0.9901f)
    }

    @Test
    fun remoteStreamProxyRewritesM3u8SegmentsAndAesKeys() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-KEY:METHOD=AES-128,URI="keys/enc.key"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg_001.ts
            #EXTINF:4.0,
            https://cdn.example.com/live/seg_002.ts
        """.trimIndent()

        val rewritten = RemoteStreamProxy.rewriteM3u8Playlist(
            playlistText = playlist,
            baseUrl = "https://cdn.example.com/live/master.m3u8",
            proxyRoutePrefix = "/api/proxy?url=",
            sessionToken = "tok123",
        )
        assertTrue(rewritten.contains("/api/proxy?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fkeys%2Fenc.key&token=tok123"))
        assertTrue(rewritten.contains("/api/proxy?url=https%3A%2F%2Fcdn.example.com%2Flive%2Finit.mp4&token=tok123"))
        assertTrue(rewritten.contains("/api/proxy?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fseg_001.ts&token=tok123"))
        assertTrue(rewritten.contains("/api/proxy?url=https%3A%2F%2Fcdn.example.com%2Flive%2Fseg_002.ts&token=tok123"))
    }

    @Test
    fun wifiStreamServerSandboxBlocksTraversalAndSiblingPrefixEscape() {
        val root = tempFolder.newFolder("VDM")
        val sibling = tempFolder.newFolder("VDM_secret")
        val valid = File(root, "movie.mp4").apply { writeText("ok") }
        val secretFile = File(sibling, "private.txt").apply { writeText("nope") }

        val resolvedValid = WifiStreamServer.resolveSandboxedFile(root, "movie.mp4")
        assertNotNull(resolvedValid)
        assertEquals(valid.canonicalPath, resolvedValid?.canonicalPath)

        assertNull(WifiStreamServer.resolveSandboxedFile(root, "../VDM_secret/private.txt"))
        assertNull(WifiStreamServer.resolveSandboxedFile(root, "movie.mp4\u0000.txt"))
        assertTrue(!WifiStreamServer.isInsideSandbox(root.canonicalFile, secretFile.canonicalFile))
    }
}
