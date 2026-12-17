package com.misterdownloadmanager.android

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.misterdownloadmanager.android.data.HlsSegmentEntity
import com.misterdownloadmanager.android.engine.AdaptiveSegmentScheduler
import com.misterdownloadmanager.android.engine.HttpByteRange
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.engine.SubtitleFormat
import com.misterdownloadmanager.android.engine.SubtitleHelper
import com.misterdownloadmanager.android.engine.WatchPriorityCoordinator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class Vdm091FeaturesTest {

    private val testDownloadId = "test-dl-091"

    @After
    fun cleanupCoordinator() {
        WatchPriorityCoordinator.clearWatching(testDownloadId)
    }

    @Test
    fun `formatBytes renders 3 decimal places cleanly for MB and GB`() {
        val mbValue = (310.601 * 1024.0 * 1024.0).toLong()
        assertEquals("310.601 MB", HttpHeaderClient.formatBytes(mbValue))

        val gbValue = (1.245 * 1024.0 * 1024.0 * 1024.0).toLong()
        assertEquals("1.245 GB", HttpHeaderClient.formatBytes(gbValue))
    }

    @Test
    fun `WatchPriorityCoordinator sums EXTINF durations and resolves segment index`() {
        val segments = listOf(
            HlsSegmentEntity(testDownloadId, 0, "https://cdn/0.ts", durationSec = 4.5, localPartPath = "/tmp/0.ts"),
            HlsSegmentEntity(testDownloadId, 1, "https://cdn/1.ts", durationSec = 5.5, localPartPath = "/tmp/1.ts"),
            HlsSegmentEntity(testDownloadId, 2, "https://cdn/2.ts", durationSec = 6.0, localPartPath = "/tmp/2.ts"),
        )
        assertEquals(16_000L, WatchPriorityCoordinator.sumTotalDurationMs(segments))
        assertEquals(0, WatchPriorityCoordinator.resolveSegmentForPosition(segments, 2_000L))
        assertEquals(1, WatchPriorityCoordinator.resolveSegmentForPosition(segments, 6_000L))
        assertEquals(2, WatchPriorityCoordinator.resolveSegmentForPosition(segments, 12_000L))
    }

    @Test
    fun `AdaptiveSegmentScheduler shifts between parallel and watch-priority modes dynamically`() {
        val segments = List(8) { idx ->
            HlsSegmentEntity(
                downloadId = testDownloadId,
                segmentIndex = idx,
                segmentUrl = "https://cdn/$idx.ts",
                durationSec = 5.0,
                localPartPath = "/tmp/$idx.ts",
            )
        }
        val scheduler = AdaptiveSegmentScheduler(
            allSegments = segments,
            pendingSegments = segments,
            downloadId = testDownloadId,
            priorityBurstConcurrency = 3,
        )

        // When not watching: all worker slots pull in order 0, 1, 2, 3, 4...
        assertFalse(scheduler.shouldYieldForWatchPriority(workerSlot = 5))
        assertEquals(0, scheduler.acquireNext(workerSlot = 0)?.segmentIndex)
        assertEquals(1, scheduler.acquireNext(workerSlot = 4)?.segmentIndex)

        // User starts watching at 22s -> segment 4 (0..5, 5..10, 10..15, 15..20, 20..25)
        WatchPriorityCoordinator.setWatching(testDownloadId, 22_000L)
        assertTrue(scheduler.shouldYieldForWatchPriority(workerSlot = 3))
        assertNull(scheduler.acquireNext(workerSlot = 3))

        // Low slots (0..2) immediately prioritize segment 4 and 5 ahead of playback frontier!
        assertEquals(4, scheduler.acquireNext(workerSlot = 0)?.segmentIndex)
        assertEquals(5, scheduler.acquireNext(workerSlot = 1)?.segmentIndex)

        // User exits player -> high worker slots resume full parallel draining cleanly
        WatchPriorityCoordinator.clearWatching(testDownloadId)
        assertFalse(scheduler.shouldYieldForWatchPriority(workerSlot = 5))
        assertEquals(2, scheduler.acquireNext(workerSlot = 5)?.segmentIndex)
    }

    @Test
    fun `SubtitleHelper decodes Windows-1256 Arabic, shifts timing, and converts SRT to WebVTT`() {
        val arabicLine = "مرحبا بكم في VDM"
        val srt = "1\r\n00:00:05,000 --> 00:00:08,500\r\n$arabicLine\r\n"
        val rawWin1256 = srt.toByteArray(Charset.forName("windows-1256"))

        val decoded = SubtitleHelper.decodeBytesSmart(rawWin1256)
        assertTrue(decoded.contains(arabicLine))

        val shifted = SubtitleHelper.shiftSubtitleText(decoded, SubtitleFormat.SRT, 500L)
        assertTrue(shifted.contains("00:00:05,500 --> 00:00:09,000"))

        val clampedBack = SubtitleHelper.shiftSubtitleText(decoded, SubtitleFormat.SRT, -10_000L)
        assertTrue(clampedBack.contains("00:00:00,000 --> 00:00:00,100"))

        val vtt = SubtitleHelper.convertToWebVtt(shifted, SubtitleFormat.SRT)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:05.500 --> 00:00:09.000"))
        assertTrue(vtt.contains(arabicLine))
    }

    @Test
    fun `HttpByteRange parses valid 206 partial ranges and rejects 416 invalid ranges`() {
        val full = HttpByteRange.parse(null, 1000L).getOrThrow()
        assertNull(full)

        val partial = HttpByteRange.parse("bytes=100-499", 1000L).getOrThrow()
        assertNotNull(partial)
        assertEquals(100L, partial!!.start)
        assertEquals(499L, partial.end)
        assertEquals(400L, partial.contentLength)

        val openEnded = HttpByteRange.parse("bytes=900-", 1000L).getOrThrow()
        assertEquals(900L, openEnded!!.start)
        assertEquals(999L, openEnded.end)

        val suffix = HttpByteRange.parse("bytes=-250", 1000L).getOrThrow()
        assertEquals(750L, suffix!!.start)
        assertEquals(999L, suffix.end)

        assertTrue(HttpByteRange.parse("bytes=1200-1500", 1000L).isFailure)
        assertTrue(HttpByteRange.parse("bytes=500-100", 1000L).isFailure)
        assertTrue(HttpByteRange.parse("items=0-10", 1000L).isFailure)
    }

    @Test
    fun `ZXing QR encoder generates valid matrix for local stream URL`() {
        val url = "http://192.168.1.42:8080/s/a1b2c3d4e5/"
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 256, 256)
        assertEquals(256, matrix.width)
        assertEquals(256, matrix.height)
    }
}
