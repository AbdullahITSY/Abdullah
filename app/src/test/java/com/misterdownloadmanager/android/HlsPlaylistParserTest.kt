package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.engine.HlsPlaylistParser
import com.misterdownloadmanager.android.engine.ParsedHlsPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsPlaylistParserTest {

    @Test
    fun `master playlist selects highest bandwidth variant and resolves relative url`() {
        val master = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720
            720p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080
            1080p/index.m3u8?token=abc
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse("https://cdn.example.com/hls/master.m3u8", master)
        assertTrue(parsed is ParsedHlsPlaylist.Master)
        val variants = (parsed as ParsedHlsPlaylist.Master).variants
        assertEquals(2, variants.size)
        assertEquals("https://cdn.example.com/hls/1080p/index.m3u8?token=abc", variants[0].url)
        assertEquals(3_500_000L, variants[0].bandwidth)
        assertEquals("1920x1080", variants[0].resolution)
    }

    @Test
    fun `media playlist resolves aes128 keys, init map, byte ranges, and segments`() {
        val media = """
            #EXTM3U
            #EXT-X-VERSION:4
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:10
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="../keys/key.bin"
            #EXTINF:5.5,
            #EXT-X-BYTERANGE:1024@0
            seg10.m4s
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:2048
            seg11.m4s
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse("https://cdn.example.com/hls/1080p/index.m3u8", media)
        assertTrue(parsed is ParsedHlsPlaylist.Media)
        val segments = (parsed as ParsedHlsPlaylist.Media).segments
        assertEquals(2, segments.size)

        assertEquals("https://cdn.example.com/hls/1080p/init.mp4", segments[0].initSegmentUrl)
        assertEquals("AES-128", segments[0].keyMethod)
        assertEquals("https://cdn.example.com/hls/keys/key.bin", segments[0].keyUrl)
        assertEquals("0x0000000000000000000000000000000a", segments[0].keyIvHex)
        assertEquals(0L, segments[0].byteRangeOffset)
        assertEquals(1024L, segments[0].byteRangeLength)

        assertEquals(1024L, segments[1].byteRangeOffset)
        assertEquals(2048L, segments[1].byteRangeLength)
        assertEquals("0x0000000000000000000000000000000b", segments[1].keyIvHex)
    }
}
