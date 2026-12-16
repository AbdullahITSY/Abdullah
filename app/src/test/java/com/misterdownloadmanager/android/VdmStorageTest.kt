package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.DownloadCategory
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.VdmStorage
import org.junit.Assert.assertEquals
import org.junit.Test

class VdmStorageTest {

    @Test
    fun `faselhd sourceApp routes transient CDN stream to FaselHD folder`() {
        val category = VdmStorage.categorize(
            fileName = "Dune_Prophecy_Ep1.mp4",
            streamKind = StreamKind.HLS_M3U8,
            url = "https://cdn-edge99.example.net/master.m3u8",
            sourceApp = "com.flech.mathquiz",
        )
        assertEquals(DownloadCategory.FASELHD, category)
        assertEquals("Downloads/VDM/FaselHD", VdmStorage.defaultDisplayPathFor(category))
    }

    @Test
    fun `social and video platforms route to dedicated folders`() {
        assertEquals(
            DownloadCategory.YOUTUBE,
            VdmStorage.categorize(
                fileName = "Tutorial.mp4",
                streamKind = StreamKind.YTDLP,
                url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            ),
        )
        assertEquals(
            DownloadCategory.YOUTUBE,
            VdmStorage.categorize(
                fileName = "AudioTrack.m4a",
                streamKind = StreamKind.YTDLP,
                url = "https://youtu.be/dQw4w9WgXcQ",
            ),
        )
        assertEquals(
            DownloadCategory.FACEBOOK,
            VdmStorage.categorize(
                fileName = "Clip.mp4",
                streamKind = StreamKind.YTDLP,
                url = "https://fb.watch/abc123/",
            ),
        )
        assertEquals(
            DownloadCategory.INSTAGRAM,
            VdmStorage.categorize(
                fileName = "Reel.mp4",
                streamKind = StreamKind.YTDLP,
                url = "https://www.instagram.com/reel/xyz/",
            ),
        )
        assertEquals(
            DownloadCategory.TIKTOK,
            VdmStorage.categorize(
                fileName = "Short.mp4",
                streamKind = StreamKind.YTDLP,
                url = "https://vm.tiktok.com/ZM12345/",
            ),
        )
    }

    @Test
    fun `standard file types route to IDM-style folders`() {
        assertEquals(
            DownloadCategory.VIDEOS,
            VdmStorage.categorize(fileName = "movie.mkv", url = "https://example.org/movie.mkv"),
        )
        assertEquals(
            DownloadCategory.MUSIC,
            VdmStorage.categorize(fileName = "song.mp3", url = "https://example.org/song.mp3"),
        )
        assertEquals(
            DownloadCategory.PROGRAMS,
            VdmStorage.categorize(fileName = "app.apk", url = "https://example.org/app.apk"),
        )
        assertEquals(
            DownloadCategory.COMPRESSED,
            VdmStorage.categorize(fileName = "archive.zip", url = "https://example.org/archive.zip"),
        )
        assertEquals(
            DownloadCategory.DOCUMENTS,
            VdmStorage.categorize(fileName = "manual.pdf", url = "https://example.org/manual.pdf"),
        )
    }
}
