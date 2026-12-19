package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.isApkFile
import com.misterdownloadmanager.android.data.isAudioFile
import com.misterdownloadmanager.android.data.isPlayableVideo
import com.misterdownloadmanager.android.engine.WifiStreamServer
import com.misterdownloadmanager.android.ui.DownloadFilter
import com.misterdownloadmanager.android.ui.DownloadListEntry
import com.misterdownloadmanager.android.ui.VdmProgressPalette
import com.misterdownloadmanager.android.ui.buildDownloadListEntries
import com.misterdownloadmanager.android.ui.matchesDownloadFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Vdm097FeaturesTest {

    @Test
    fun paletteMatchesExactTwentyShadeVdmHtmlRamp() {
        assertEquals(20, VdmProgressPalette.HEX_PALETTE.size)
        assertEquals("#0C2EB6", VdmProgressPalette.HEX_PALETTE.first())
        assertEquals("#B60C42", VdmProgressPalette.HEX_PALETTE.last())
        assertEquals("#0C2EB6", VdmProgressPalette.blendedHex(0f))
        assertEquals("#B60C42", VdmProgressPalette.blendedHex(100f))
        assertEquals(1, VdmProgressPalette.stepForPercent(0f))
        assertEquals(2, VdmProgressPalette.stepForPercent(5f))
        assertEquals(11, VdmProgressPalette.stepForPercent(50f))
        assertEquals(20, VdmProgressPalette.stepForPercent(95f))
        assertEquals(20, VdmProgressPalette.stepForPercent(100f))
    }

    @Test
    fun verbatimVdmHtmlAssetMatchesRequiredMarkers() {
        val assetFile = File("src/main/assets/vdm_progress_bar/vdm1.html")
            .takeIf { it.exists() }
            ?: File("app/src/main/assets/vdm_progress_bar/vdm1.html")
        assertTrue("Expected vdm1.html asset to exist", assetFile.exists())
        val content = assetFile.readText(Charsets.UTF_8)
        assertTrue(content.contains("const PALETTE = ["))
        assertTrue(content.contains("const DOMES = ["))
        assertTrue(content.contains("window.setDownloadProgress = function"))
        assertTrue(content.contains("#0C2EB6"))
        assertTrue(content.contains("#B60C42"))
    }

    @Test
    fun bundleSelfContainedPlayerHtmlInlinesAllAssetsSafelyWithDollarSigns() {
        val rawHtml = """
            <html>
            <head><link rel="stylesheet" href="player.css" /></head>
            <body>
              <video id="videoEl"></video>
              <script src="hls.min.js"></script>
              <script src="audio-dsp.js"></script>
              <script src="player.js"></script>
            </body>
            </html>
        """.trimIndent()
        val css = ":root { --bg: #060913; }"
        val hlsJs = "var hls = '$&'; // dollar token"
        val dspJs = "window.VdmAudioDspEngine = function() {};"
        val playerJs = "var label = `$100 ${'$'}{x}`;"

        val bundled = WifiStreamServer.bundleSelfContainedPlayerHtml(rawHtml, css, hlsJs, dspJs, playerJs)

        assertFalse("Relative CSS link must be inlined", bundled.contains("""href="player.css""""))
        assertFalse("Relative hls.min.js must be inlined", bundled.contains("""src="hls.min.js""""))
        assertFalse("Relative audio-dsp.js must be inlined", bundled.contains("""src="audio-dsp.js""""))
        assertFalse("Relative player.js must be inlined", bundled.contains("""src="player.js""""))
        assertTrue(bundled.contains("<style>\n$css\n</style>"))
        assertTrue("Dollar signs must not be corrupted by regex replacement", bundled.contains(hlsJs))
        assertTrue(bundled.contains(dspJs))
        assertTrue(bundled.contains(playerJs))
    }

    @Test
    fun extensionPreservationKeepsApkAndNativeVideoFormats() {
        val apkFromUrl = IntentCaptureParser.resolveSmartFileName(
            url = "https://example.com/releases/VDM_v1.20.apk",
            mimeType = "application/octet-stream",
        )
        assertEquals("VDM_v1.20.apk", apkFromUrl)

        val apkFromMagic = IntentCaptureParser.resolveSmartFileName(
            url = "https://example.com/download?id=9",
            mimeType = "text/plain",
            candidateTitle = "App_v2.10",
            magicBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "AndroidManifest.xml".toByteArray(Charsets.ISO_8859_1),
        )
        assertEquals("App_v2.10.apk", apkFromMagic)

        val apkFromRename = IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = "MyTool_v1.20",
            url = "https://example.com/files/tool.apk",
            streamKind = StreamKind.DIRECT,
            container = ContainerFormat.MP4,
            mimeType = "application/vnd.android.package-archive",
        )
        assertEquals("MyTool_v1.20.apk", apkFromRename)

        val mkvPreserved = IntentCaptureParser.resolveSmartFileName(
            url = "https://example.com/movie.mkv",
            mimeType = "video/x-matroska",
        )
        assertEquals("movie.mkv", mkvPreserved)

        val webmPreserved = IntentCaptureParser.resolveSmartFileName(
            url = "https://example.com/clip.webm",
            mimeType = "video/webm",
        )
        assertEquals("clip.webm", webmPreserved)

        val tsPreserved = IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = "broadcast",
            url = "https://example.com/feed/stream.bin",
            streamKind = StreamKind.DIRECT,
            container = ContainerFormat.MP4,
            mimeType = "video/mp2t",
        )
        assertEquals("broadcast.ts", tsPreserved)

        val unknownNotForcedToMp4 = IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = "mystery_payload",
            url = "https://example.com/api/blob",
            streamKind = StreamKind.DIRECT,
            container = ContainerFormat.MP4,
            mimeType = null,
        )
        assertFalse(unknownNotForcedToMp4.endsWith(".mp4"))
        assertFalse(unknownNotForcedToMp4.endsWith(".txt"))
    }

    @Test
    fun filterClassificationAndPlaylistGroupingWorkCorrectly() {
        val video = dummyEntity("1", "movie.mkv", mime = "video/x-matroska")
        val apk = dummyEntity("2", "app.apk", mime = "application/vnd.android.package-archive")
        val audio = dummyEntity("3", "song.mp3", mime = "audio/mpeg")
        val pl2 = dummyEntity("4", "002_ep2.mp4", mime = "video/mp4", playlistId = "pl_1", playlistIndex = 2)
        val pl1 = dummyEntity("5", "001_ep1.mp4", mime = "video/mp4", playlistId = "pl_1", playlistIndex = 1, status = DownloadStatus.FAILED)

        assertTrue(video.isPlayableVideo())
        assertTrue(apk.isApkFile())
        assertFalse(apk.isPlayableVideo())
        assertTrue(audio.isAudioFile())

        assertTrue(matchesDownloadFilter(video, DownloadFilter.VIDEO))
        assertTrue(matchesDownloadFilter(apk, DownloadFilter.APK))
        assertTrue(matchesDownloadFilter(audio, DownloadFilter.AUDIO))
        assertTrue(matchesDownloadFilter(pl1, DownloadFilter.PLAYLISTS))
        assertTrue(matchesDownloadFilter(pl1, DownloadFilter.FAILED))
        assertFalse(matchesDownloadFilter(video, DownloadFilter.APK))

        val entries = buildDownloadListEntries(listOf(video, pl2, apk, pl1))
        assertEquals(3, entries.size)
        val plEntry = entries[1] as DownloadListEntry.PlaylistGroup
        assertEquals("pl_1", plEntry.playlistId)
        assertEquals(listOf("5", "4"), plEntry.items.map { it.id })
    }

    private fun dummyEntity(
        id: String,
        fileName: String,
        mime: String?,
        playlistId: String? = null,
        playlistIndex: Int = 0,
        status: DownloadStatus = DownloadStatus.COMPLETED,
    ) = DownloadEntity(
        id = id,
        url = "https://example.com/$fileName",
        fileName = fileName,
        displayTitle = fileName,
        localTempPath = "/tmp/$id",
        mimeType = mime,
        playlistId = playlistId,
        playlistIndex = playlistIndex,
        status = status,
    )
}
