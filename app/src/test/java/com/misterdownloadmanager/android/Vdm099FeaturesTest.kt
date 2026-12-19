package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.engine.WifiStreamServer
import com.misterdownloadmanager.android.ui.DownloadListEntry
import com.misterdownloadmanager.android.ui.VdmJewelPalette
import com.misterdownloadmanager.android.ui.player.MediaLaunchGuard
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.EOFException
import java.io.File
import java.net.SocketException
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
class Vdm099FeaturesTest {

    @Test
    fun jewelPaletteAndCardBarGeometryMatchV099Assets() {
        assertEquals(20, VdmJewelPalette.HEX_PALETTE.size)
        assertEquals("#029751", VdmJewelPalette.HEX_PALETTE.first())
        assertEquals("#020C97", VdmJewelPalette.HEX_PALETTE.last())
        assertEquals("#029751", VdmJewelPalette.blendedHex(0f))
        assertEquals("#020C97", VdmJewelPalette.blendedHex(100f))
        assertEquals(900f, VdmJewelPalette.CARD_BAR_VIEW_WIDTH, 0.001f)
        assertEquals(88f, VdmJewelPalette.CARD_BAR_VIEW_HEIGHT, 0.001f)
        assertEquals("#7B7B7E", VdmJewelPalette.INACTIVE_TRACK_HEX)
    }

    @Test
    fun adaptiveRoundedRectMaps25PercentPerSideAcrossAspectRatios() {
        val shapes = listOf(
            Triple(460f, 276f, 24f), // wide reference
            Triple(200f, 400f, 18f), // tall card
            Triple(300f, 300f, 16f), // square card
        )
        for ((w, h, cr) in shapes) {
            val p0 = VdmJewelPalette.sampleRoundedRectAt(0f, 10f, 10f, w, h, cr)
            val p25 = VdmJewelPalette.sampleRoundedRectAt(0.25f, 10f, 10f, w, h, cr)
            val p50 = VdmJewelPalette.sampleRoundedRectAt(0.50f, 10f, 10f, w, h, cr)
            val p75 = VdmJewelPalette.sampleRoundedRectAt(0.75f, 10f, 10f, w, h, cr)
            val p100 = VdmJewelPalette.sampleRoundedRectAt(1.0f, 10f, 10f, w, h, cr)

            // Every sampled outward normal must be a unit vector
            for (pt in listOf(p0, p25, p50, p75, p100)) {
                assertEquals(1f, hypot(pt.nx, pt.ny), 0.02f)
            }
            // Start (0%) and end (100%) must meet cleanly at the top-left corner
            assertEquals(p0.x, p100.x, 0.5f)
            assertEquals(p0.y, p100.y, 0.5f)
            // Midpoints of each quarter must progress clockwise around top -> right -> bottom -> left
            assertTrue(p25.x > 10f + w / 2f && p25.y < 10f + h / 2f)
            assertTrue(p50.x > 10f + w / 2f && p50.y > 10f + h / 2f)
            assertTrue(p75.x < 10f + w / 2f && p75.y > 10f + h / 2f)
        }
    }

    @Test
    fun browserShortcutsValidationAndJsonRoundTrip() {
        assertEquals("https://example.com", BrowserShortcuts.normalizeAndValidateUrl("example.com"))
        assertEquals("https://example.com/videos?a=1", BrowserShortcuts.normalizeAndValidateUrl("https://example.com/videos?a=1"))
        assertEquals("http://localhost:8080/watch", BrowserShortcuts.normalizeAndValidateUrl("localhost:8080/watch"))
        assertEquals("http://192.168.1.5:8080", BrowserShortcuts.normalizeAndValidateUrl("192.168.1.5:8080"))

        assertNull(BrowserShortcuts.normalizeAndValidateUrl(""))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("   "))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("javascript:alert(1)"))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("data:text/html,hi"))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("file:///etc/passwd"))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("ftp://example.com"))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("not a url"))
        assertNull(BrowserShortcuts.normalizeAndValidateUrl("https://example."))

        val list = listOf(
            BrowserShortcut("1", "News", "https://example.com", 100L),
            BrowserShortcut("2", "موقع", "https://sub.example.org/ar", 200L),
        )
        val decoded = BrowserShortcuts.decodeJson(BrowserShortcuts.encodeJson(list))
        assertEquals(list, decoded)

        val html = BrowserShortcuts.buildStartPageHtml(
            shortcuts = listOf(BrowserShortcut("x", "<script>alert(1)</script>", "https://example.com", 1L)),
            dark = true,
            rtl = false,
            title = "Start Page",
            searchHint = "Search",
            shortcutsSection = "Shortcuts",
            addSiteLabel = "Add Site",
        )
        assertFalse(html.contains("<script>alert(1)</script>"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(html.contains("VdmStartPage.addShortcut()"))
    }

    @Test
    fun http103EarlyHintsTreatedAsInformationalAndAcceptable() {
        assertTrue(HttpHeaderClient.isInformationalStatus(103))
        assertTrue(HttpHeaderClient.isAcceptableHttpStatus(103))
        assertTrue(HttpHeaderClient.isAcceptableHttpStatus(200))
        assertTrue(HttpHeaderClient.isAcceptableHttpStatus(206))
        assertFalse(HttpHeaderClient.isAcceptableHttpStatus(404))
        assertFalse(HttpHeaderClient.isAcceptableHttpStatus(500))
    }

    @Test
    fun wifiStreamServerClassifiesNormalClientDisconnects() {
        assertTrue(WifiStreamServer.isNormalClientDisconnect(SocketException("Connection reset")))
        assertTrue(WifiStreamServer.isNormalClientDisconnect(EOFException("EOF")))
        assertTrue(WifiStreamServer.isNormalClientDisconnect(CancellationException("cancelled")))
        assertTrue(WifiStreamServer.isNormalClientDisconnect(java.io.IOException("Broken pipe")))
        assertFalse(WifiStreamServer.isNormalClientDisconnect(IllegalStateException("Unexpected bug")))
    }

    @Test
    fun mediaLaunchGuardRejectsNonMediaAndAllowsVideoAudio() {
        assertFalse(MediaLaunchGuard.isLikelyMediaFile("app-release.apk", "application/vnd.android.package-archive"))
        assertFalse(MediaLaunchGuard.isLikelyMediaFile("archive.zip", "application/zip"))
        assertFalse(MediaLaunchGuard.isLikelyMediaFile("doc.pdf", "application/pdf"))
        assertFalse(MediaLaunchGuard.isLikelyMediaFile("page.html", "text/html"))
        assertTrue(MediaLaunchGuard.isLikelyMediaFile("movie.mp4", "video/mp4"))
        assertTrue(MediaLaunchGuard.isLikelyMediaFile("episode.mkv", null))
        assertTrue(MediaLaunchGuard.isLikelyMediaFile("stream.m3u8", "application/vnd.apple.mpegurl"))
        assertTrue(MediaLaunchGuard.isLikelyMediaFile("clip.ts", null))
        assertTrue(MediaLaunchGuard.isLikelyMediaFile("song.mp3", "audio/mpeg"))
    }

    @Test
    fun atomicReplaceSegmentFileReplacesAndRejectsMissingSource() {
        val dir = java.nio.file.Files.createTempDirectory("vdm099_seg_").toFile()
        try {
            val src = File(dir, "seg_1.part.abc")
            val dst = File(dir, "seg_1.ts")
            src.writeBytes(byteArrayOf(1, 2, 3, 4))
            DownloadManagerCore.atomicReplaceSegmentFile(src, dst)
            assertTrue(dst.exists())
            assertEquals(4L, dst.length())
            assertFalse(src.exists())

            val missing = File(dir, "does_not_exist.part")
            var threw = false
            try {
                DownloadManagerCore.atomicReplaceSegmentFile(missing, dst)
            } catch (_: Exception) {
                threw = true
            }
            assertTrue(threw)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadListEntryUsesDistinctContentTypesAndUiStaysWebViewFree() {
        val running = DownloadEntity(
            id = "dl_1",
            url = "https://example.com/a.mp4",
            fileName = "a.mp4",
            displayTitle = "a",
            saveDisplayPath = "Downloads/VDM/Videos",
            localTempPath = "/tmp/a.part",
            status = DownloadStatus.RUNNING,
        )
        val completed = running.copy(id = "dl_2", status = DownloadStatus.COMPLETED)
        val group = DownloadListEntry.PlaylistGroup("pl1", "Show", listOf(running))

        assertEquals("single_running", DownloadListEntry.Single(running).contentType)
        assertEquals("single_completed", DownloadListEntry.Single(completed).contentType)
        assertEquals("playlist_group", group.contentType)

        val root = findProjectRoot()
        val declutteredFiles = listOf(
            "app/src/main/java/com/misterdownloadmanager/android/ui/DownloadsScreen.kt",
            "app/src/main/java/com/misterdownloadmanager/android/ui/PlaylistGroupCard.kt",
            "app/src/main/java/com/misterdownloadmanager/android/ui/DownloadDetailsSheet.kt",
            "app/src/main/java/com/misterdownloadmanager/android/ui/VdmCardBorder.kt",
            "app/src/main/java/com/misterdownloadmanager/android/ui/VdmCardProgressBar.kt",
        )
        for (rel in declutteredFiles) {
            val f = File(root, rel)
            assertTrue("Missing $rel", f.exists())
            val text = f.readText()
            assertFalse("Unexpected WebView in $rel", text.contains("android.webkit.WebView"))
            assertFalse("Unexpected WebView( in $rel", text.contains("WebView("))
        }

        val downloadsText = File(root, "app/src/main/java/com/misterdownloadmanager/android/ui/DownloadsScreen.kt").readText()
        assertFalse(downloadsText.contains("fab_add_download"))
        assertFalse(downloadsText.contains("ConnectedAccountsCompactStrip("))
        assertFalse(downloadsText.contains("FilterChip("))
        assertTrue(downloadsText.contains("VdmGlowingBorderCardContainer"))
        assertTrue(downloadsText.contains("VdmCardProgressBar"))
        assertTrue(downloadsText.contains("contentType = { it.contentType }"))

        val gradleText = File(root, "app/build.gradle.kts").readText()
        assertTrue(gradleText.contains("""versionName = "0.9.9""""))
        assertTrue(gradleText.contains("versionCode = 14"))
        assertTrue(gradleText.contains("""applicationId = "com.misterdownloadmanager.android""""))
        assertNotNull(gradleText)
    }

    private fun findProjectRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".")
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").exists()) return cur
            cur = cur.parentFile
        }
        return File(".")
    }
}
