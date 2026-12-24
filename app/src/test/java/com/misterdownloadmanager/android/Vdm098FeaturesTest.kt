package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.engine.VdmMemoryBudget
import com.misterdownloadmanager.android.ui.VdmProgressPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Vdm098FeaturesTest {

    private fun resolveRepoFile(relativePath: String): File =
        File(relativePath).takeIf { it.exists() }
            ?: File("../$relativePath").takeIf { it.exists() }
            ?: File("app/$relativePath")

    @Test
    fun sixtyFourBitProgressMathHandlesFilesLargerThanEightGb() {
        val tenGb = 10L * 1024L * 1024L * 1024L
        val fiveGb = 5L * 1024L * 1024L * 1024L
        val frac50 = VdmProgressPalette.computeProgressFraction(fiveGb, tenGb)
        assertNotNull(frac50)
        assertEquals(0.5, frac50!!, 1e-9)
        assertEquals(500, VdmProgressPalette.computeProgressPermille(fiveGb, tenGb))

        val fortyTwoGb = 42L * 1024L * 1024L * 1024L
        val thirtyOnePointFiveGb = (42.0 * 0.75 * 1024.0 * 1024.0 * 1024.0).toLong()
        assertEquals(0.75, VdmProgressPalette.computeProgressFraction(thirtyOnePointFiveGb, fortyTwoGb)!!, 1e-6)
        assertEquals(750, VdmProgressPalette.computeProgressPermille(thirtyOnePointFiveGb, fortyTwoGb))
        assertEquals(1000, VdmProgressPalette.computeProgressPermille(fortyTwoGb + 100L, fortyTwoGb))
        assertEquals(-1, VdmProgressPalette.computeProgressPermille(500L, 0L))
    }

    @Test
    fun paletteAndGeometryMatchVdm1HtmlExactly() {
        assertEquals(900f, VdmProgressPalette.VIEW_WIDTH, 0.001f)
        assertEquals(78f, VdmProgressPalette.VIEW_HEIGHT, 0.001f)
        assertEquals(14f, VdmProgressPalette.BAR_H, 0.001f)
        assertEquals(22f, VdmProgressPalette.THUMB_R, 0.001f)
        assertEquals(37f, VdmProgressPalette.BAR_TOP, 0.001f)
        assertEquals(44f, VdmProgressPalette.BAR_Y, 0.001f)
        assertEquals(13f, VdmProgressPalette.GAP_RIGHT, 0.001f)
        assertEquals(20, VdmProgressPalette.HEX_PALETTE.size)
        assertEquals("#0C2EB6", VdmProgressPalette.blendedHex(0f))
        assertEquals("#B60C42", VdmProgressPalette.blendedHex(100f))
        val hsl = VdmProgressPalette.rgbToHsl(12f, 46f, 182f)
        assertTrue("Expected hue near 228 deg, got ${hsl.h}", hsl.h in 225f..231f)
        val packed = VdmProgressPalette.hslaToArgb(hsl.h, hsl.s, hsl.l, 1f)
        assertEquals(0xFF, (packed ushr 24) and 0xFF)
    }

    @Test
    fun lowRamMemoryBudgetScalesSafely() {
        assertEquals(
            VdmMemoryBudget.LOW_RAM_BYTES,
            VdmMemoryBudget.resolveBudgetBytes(isLowRamDevice = true, totalMemBytes = 8L * 1024L * 1024L * 1024L),
        )
        assertEquals(
            VdmMemoryBudget.LOW_RAM_BYTES,
            VdmMemoryBudget.resolveBudgetBytes(isLowRamDevice = false, totalMemBytes = 2L * 1024L * 1024L * 1024L),
        )
        assertEquals(
            VdmMemoryBudget.STANDARD_BYTES,
            VdmMemoryBudget.resolveBudgetBytes(isLowRamDevice = false, totalMemBytes = 6L * 1024L * 1024L * 1024L),
        )
    }

    @Test
    fun notificationThrottlingReducesBinderChurn() {
        assertTrue(Transfers.shouldPublishProgress(nowMs = 100L, lastUpdateMs = 0L, newPermille = 10, lastPermille = -1))
        assertFalse(Transfers.shouldPublishProgress(nowMs = 300L, lastUpdateMs = 100L, newPermille = 15, lastPermille = 10))
        assertTrue(Transfers.shouldPublishProgress(nowMs = 860L, lastUpdateMs = 100L, newPermille = 15, lastPermille = 10))
        assertTrue(Transfers.shouldPublishProgress(nowMs = 300L, lastUpdateMs = 100L, newPermille = 20, lastPermille = 10))
        assertTrue(Transfers.shouldPublishProgress(nowMs = 200L, lastUpdateMs = 100L, newPermille = 1000, lastPermille = 995))
    }

    @Test
    fun crashLogFormatterRedactsCookiesTokensAndAuthHeaders() {
        val formatted = VdmLogger.formatRedactedCrash(
            timestamp = "2026-12-19 15:00:00.000",
            threadName = "main",
            message = "IOException: Authorization: Bearer abcdefghijklmnop12345 cookie=SESSION_SECRET_XYZ",
            stackTrace = "at https://cdn.example.com/private?token=SECRET999\nCookie: sid=mysecret",
        )
        assertFalse("Bearer token must be redacted", formatted.contains("abcdefghijklmnop12345"))
        assertFalse("Cookie secret must be redacted", formatted.contains("SESSION_SECRET_XYZ"))
        assertFalse("Query token must be redacted", formatted.contains("SECRET999"))
        assertFalse("Cookie header must be redacted", formatted.contains("mysecret"))
        assertTrue(formatted.contains("Thread: main"))
    }

    @Test
    fun vdm1HtmlIsByteForByteUnmodifiedAndTransparent() {
        val bundled = resolveRepoFile("app/src/main/assets/vdm_progress_bar/vdm1.html")
            .takeIf { it.exists() }
            ?: resolveRepoFile("src/main/assets/vdm_progress_bar/vdm1.html")
        assertTrue("vdm1.html asset must exist", bundled.exists())
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(bundled.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(
            "f20fafd21e2680724a5f5b223f6e048d16fcebc7a04df7ef2085b973efd0c24a",
            sha256,
        )
        val html = bundled.readText(Charsets.UTF_8)
        assertTrue(html.contains("background: transparent"))
        assertFalse(html.contains("test-bar"))
    }

    @Test
    fun uiProgressTargetsContainZeroWebViewsAndZeroOpaqueSeekBacking() {
        val progressFiles = listOf(
            "src/main/java/com/misterdownloadmanager/android/ui/VdmProgressBar.kt",
            "src/main/java/com/misterdownloadmanager/android/ui/DownloadsScreen.kt",
            "src/main/java/com/misterdownloadmanager/android/ui/DownloadDetailsSheet.kt",
            "src/main/java/com/misterdownloadmanager/android/ui/PlaylistGroupCard.kt",
            "src/main/java/com/misterdownloadmanager/android/ui/player/VdmPlayerUi.kt",
        )
        for (path in progressFiles) {
            val file = resolveRepoFile(path)
            assertTrue("Expected $path to exist", file.exists())
            val src = file.readText(Charsets.UTF_8)
            assertFalse("WebView must be removed from $path", src.contains("android.webkit.WebView"))
            assertFalse("No #040303 black rectangle in $path", src.contains("040303"))
        }

        val playerCss = resolveRepoFile("src/main/assets/web/player.css").readText(Charsets.UTF_8)
        assertTrue("Web seek row must be 90% viewport width", playerCss.contains("width: 90%;"))
        assertTrue("Web seek bar must preserve 900 / 78 aspect ratio", playerCss.contains("aspect-ratio: 900 / 78;"))
        assertTrue("Web seek row must be transparent", playerCss.contains("background: transparent !important;"))
        assertFalse("Old #040303 seek backing must be removed", playerCss.contains("#040303"))

        val playerHtml = resolveRepoFile("src/main/assets/web/player.html").readText(Charsets.UTF_8)
        assertFalse("Skip Intro button must never exist", playerHtml.contains("skipIntro", ignoreCase = true))
        assertFalse("seek-row must not carry opaque glass pill class", playerHtml.contains("""class="seek-row glass"""))
    }
}
