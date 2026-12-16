package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.StreamKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentCaptureParserTest {

    @Test
    fun `faselhd cdn m3u8 preserves arabic title and ignores playlist filename`() {
        val url = "https://edge01.scdns.io/hls/160_hd1080b_playlist.m3u8?token=xyz"
        val headers = linkedMapOf(
            "User-Agent" to "FaselHD-Player/4.2",
            "Referer" to "https://faselhd.link/",
            "Origin" to "https://faselhd.link",
            "Cookie" to "cf_clearance=abc123",
        )

        val parsed = IntentCaptureParser.parseFields(
            url = url,
            mimeType = "application/x-mpegURL",
            extraAndroidFilename = "مسلسل_المؤسس_الحلقة_160",
            extraTitle = "Fallback Title",
            extraIntentTitleOrSubject = null,
            headers = headers,
            secureUri = true,
            hasExplicitDownloadExtras = true,
            preferredContainer = ContainerFormat.MP4,
        )

        assertEquals(StreamKind.HLS_M3U8, parsed.streamKind)
        assertEquals("مسلسل_المؤسس_الحلقة_160", parsed.sanitizedBaseTitle)
        assertEquals("مسلسل_المؤسس_الحلقة_160.mp4", parsed.resolvedFileName)
        assertFalse(parsed.resolvedFileName.contains("160_hd1080b_playlist"))
        assertTrue(parsed.shouldShowCaptureDialog)
        assertFalse(parsed.isBrowserPageOnly)
        assertTrue(parsed.secureUri)
        assertEquals("FaselHD-Player/4.2", parsed.headers["User-Agent"])
        assertEquals("https://faselhd.link/", parsed.headers["Referer"])
        assertEquals("https://faselhd.link", parsed.headers["Origin"])
        assertEquals("cf_clearance=abc123", parsed.headers["Cookie"])
    }

    @Test
    fun `title priority falls back strictly through android extra filename, title, extra title, subject, then url`() {
        val cdnUrl = "https://cdn.scdns.io/streams/160_hd1080b_playlist.m3u8"

        val fromTitle = IntentCaptureParser.parseFields(
            url = cdnUrl,
            extraAndroidFilename = null,
            extraTitle = "SeriesName_Episode05",
            extraIntentTitleOrSubject = "SubjectTitle",
            preferredContainer = ContainerFormat.MKV,
        )
        assertEquals("SeriesName_Episode05.mkv", fromTitle.resolvedFileName)

        val fromIntentTitle = IntentCaptureParser.parseFields(
            url = cdnUrl,
            extraAndroidFilename = "  ",
            extraTitle = "",
            extraIntentTitleOrSubject = "Movie: Part 1 / Director's Cut",
            preferredContainer = ContainerFormat.MP4,
        )
        assertEquals("Movie_ Part 1 _ Director's Cut.mp4", fromIntentTitle.resolvedFileName)

        val fromUrlFallback = IntentCaptureParser.parseFields(
            url = "https://cdn.example.com/media/sample_1080p.mp4",
            extraAndroidFilename = null,
            extraTitle = null,
            extraIntentTitleOrSubject = null,
            preferredContainer = ContainerFormat.MP4,
        )
        assertEquals("sample_1080p.mp4", fromUrlFallback.resolvedFileName)
    }

    @Test
    fun `cdn playlist container switch updates extension while keeping sanitized arabic title`() {
        val cdnUrl = "https://cdn.scdns.io/160_hd1080b_playlist.m3u8"
        val mkvName = IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = "مسلسل_الحلقة_160: 1080p",
            url = cdnUrl,
            streamKind = StreamKind.HLS_M3U8,
            container = ContainerFormat.MKV,
            hasExplicitTitle = true,
        )
        assertEquals("مسلسل_الحلقة_160_ 1080p.mkv", mkvName)

        val mp4Name = IntentCaptureParser.buildFinalFileName(
            baseOrRawTitle = "SeriesName_Episode12.m3u8",
            url = cdnUrl,
            streamKind = StreamKind.HLS_M3U8,
            container = ContainerFormat.MP4,
            hasExplicitTitle = true,
        )
        assertEquals("SeriesName_Episode12.mp4", mp4Name)
    }
}
