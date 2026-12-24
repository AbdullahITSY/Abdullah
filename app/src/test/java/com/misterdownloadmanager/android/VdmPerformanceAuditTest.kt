package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.ui.CARD_BAR_FRAME_INTERVAL_NS
import com.misterdownloadmanager.android.ui.CARD_BORDER_FRAME_INTERVAL_NS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
class VdmPerformanceAuditTest {

    @After
    fun tearDown() {
        SkinToneImageFilter.clearCache()
        BrowserNative.setRulesSnapshotForTest()
    }

    @Test
    fun stalePastAlarmsAreClearedInsteadOfReschedulingForever() {
        val now = 1_800_000_000L
        assertNull(Alarms.rearmPlan(now - 3600, now - 3500, now))
        assertNull(Alarms.rearmPlan(now - 5, 0, now))
        assertNull(Alarms.rearmPlan(0, 0, now))
        assertEquals(Alarms.Plan(now + 120, now + 180), Alarms.rearmPlan(now + 120, now + 180, now))
        assertEquals(Alarms.Plan(now + 5, now + 60), Alarms.rearmPlan(now - 10, now + 60, now))
    }

    @Test
    fun downloadRetryBackoffScalesExponentiallyAndCapsAtSixtySeconds() {
        assertEquals(5, DownloadManagerCore.computeRetryBackoffSec(5, 1))
        assertEquals(10, DownloadManagerCore.computeRetryBackoffSec(5, 2))
        assertEquals(20, DownloadManagerCore.computeRetryBackoffSec(5, 3))
        assertEquals(40, DownloadManagerCore.computeRetryBackoffSec(5, 4))
        assertEquals(60, DownloadManagerCore.computeRetryBackoffSec(5, 5))
        assertEquals(60, DownloadManagerCore.computeRetryBackoffSec(5, 12))
        assertEquals(1, DownloadManagerCore.computeRetryBackoffSec(0, 1))
        assertEquals(60, DownloadManagerCore.computeRetryBackoffSec(120, 1))
    }

    @Test
    fun notificationProgressThrottleRespects750msAndPermilleStep() {
        assertTrue(Transfers.shouldPublishProgress(nowMs = 100L, lastUpdateMs = 0L, newPermille = 10, lastPermille = 0))
        assertFalse(Transfers.shouldPublishProgress(nowMs = 500L, lastUpdateMs = 100L, newPermille = 105, lastPermille = 100))
        assertTrue(Transfers.shouldPublishProgress(nowMs = 850L, lastUpdateMs = 100L, newPermille = 105, lastPermille = 100))
        assertTrue(Transfers.shouldPublishProgress(nowMs = 200L, lastUpdateMs = 100L, newPermille = 110, lastPermille = 100))
        assertTrue(Transfers.shouldPublishProgress(nowMs = 200L, lastUpdateMs = 100L, newPermille = 1000, lastPermille = 999))
    }

    @Test
    fun cardBorderAndProgressBarAnimationsAreCappedAt30Fps() {
        assertEquals(33_333_333L, CARD_BORDER_FRAME_INTERVAL_NS)
        assertEquals(33_333_333L, CARD_BAR_FRAME_INTERVAL_NS)
    }

    @Test
    fun browserNativeLockFreeSnapshotMatchesDomainsSubstringsAndCosmeticRules() {
        BrowserNative.setRulesSnapshotForTest(
            blockDomains = setOf("ads.example.net"),
            exceptionDomains = setOf("ok.ads.example.net"),
            blockSubstrings = listOf("/track/pixel", "banner_ad_js"),
            cosmeticGlobal = setOf(".ad-banner", "#sponsored-box"),
            cosmeticByDomain = mapOf("news.example.org" to listOf(".sticky-ad")),
        )

        // Blocked domain hierarchy & exception
        assertEquals(1, BrowserNative.nativeBlock("https://sub.ads.example.net/a.js", "https://news.example.org/", "", 0))
        assertEquals(0, BrowserNative.nativeBlock("https://ok.ads.example.net/a.js", "https://news.example.org/", "", 0))
        // First-party request exempt
        assertEquals(0, BrowserNative.nativeBlock("https://news.example.org/track/pixel.gif", "https://news.example.org/", "", 0))
        // Prefix-bucketed substring match on third-party request
        assertEquals(1, BrowserNative.nativeBlock("https://cdn.other.com/track/pixel.gif", "https://news.example.org/", "", 0))
        assertEquals(1, BrowserNative.nativeBlock("https://cdn.other.com/banner_ad_js/v2.js", "https://news.example.org/", "", 0))
        assertEquals(0, BrowserNative.nativeBlock("https://cdn.other.com/images/logo.png", "https://news.example.org/", "", 0))
        // Cosmetic domain & generic matching
        val cosmetic = BrowserNative.nativeCosmetic("https://www.news.example.org/article")
        assertTrue(cosmetic.contains(".sticky-ad"))
        assertTrue(cosmetic.contains("\"generic\":true"))
        val hidden = BrowserNative.nativeHidden("nav\nad-banner", "header\nsponsored-box", "")
        assertTrue(hidden.contains(".ad-banner"))
        assertTrue(hidden.contains("#sponsored-box"))
    }

    @Test
    fun skinToneFilterLruCacheAndBoundedStreamReadWorkCorrectly() {
        SkinToneImageFilter.clearCache()
        for (i in 0 until 305) {
            SkinToneImageFilter.putCachedVerdict("https://img.example.com/$i.jpg", i % 2 == 0)
        }
        // Oldest 5 entries should be evicted (LRU capacity 300)
        assertNull(SkinToneImageFilter.getCachedVerdict("https://img.example.com/0.jpg"))
        assertNull(SkinToneImageFilter.getCachedVerdict("https://img.example.com/4.jpg"))
        assertNotNull(SkinToneImageFilter.getCachedVerdict("https://img.example.com/304.jpg"))
        assertEquals(true, SkinToneImageFilter.getCachedVerdict("https://img.example.com/304.jpg"))

        val small = ByteArray(1024) { 7 }
        val readOk = SkinToneImageFilter.readBoundedBytes(ByteArrayInputStream(small), 2048)
        assertNotNull(readOk)
        assertEquals(1024, readOk!!.size)

        val oversized = ByteArray(3000) { 9 }
        assertNull(SkinToneImageFilter.readBoundedBytes(ByteArrayInputStream(oversized), 2048))
    }

    @Test
    fun browserTabsAndDomObserversAreThrottledAndBounded() {
        assertEquals(2, BrowserTabs.LIVE)
        assertTrue(BrowserTab.COSMETIC_JS.contains("maxScans = 12"))
        assertTrue(BrowserTab.COSMETIC_JS.contains("800"))
        assertFalse(BrowserTab.COSMETIC_JS.contains("attributes: true"))

        val safeDomJs = AdultContentBlocker.buildSearchDomFilterJs()
        assertTrue(safeDomJs.contains("maxSweeps = 15"))
        assertTrue(safeDomJs.contains("500"))
        assertTrue(safeDomJs.contains("data-vdm-checked"))
    }
}
