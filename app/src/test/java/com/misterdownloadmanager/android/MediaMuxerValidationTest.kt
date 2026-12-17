package com.misterdownloadmanager.android

import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.engine.MediaMuxerHelper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaMuxerValidationTest {

    @Test
    fun `iso bmff ftyp header accepts valid mp4 and rejects mpeg ts`() {
        val validMp4 = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x02, 0x00,
        )
        assertTrue(MediaMuxerHelper.hasIsoBmffFtypHeader(validMp4))
        assertFalse(MediaMuxerHelper.isMpegTsPacketStream(validMp4))

        val rawMpegTs = byteArrayOf(
            0x47, 0x40, 0x00, 0x10,
            0x00, 0x00, 0xB0.toByte(), 0x0D,
            0x00, 0x01, 0xC1.toByte(), 0x00,
            0x00, 0x00, 0x01, 0xEF.toByte(),
        )
        assertTrue(MediaMuxerHelper.isMpegTsPacketStream(rawMpegTs))
        assertFalse(MediaMuxerHelper.hasIsoBmffFtypHeader(rawMpegTs))
    }

    @Test
    fun `ebml header validates mkv container`() {
        val validMkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00)
        assertTrue(MediaMuxerHelper.hasEbmlHeader(validMkv))
        assertFalse(MediaMuxerHelper.hasEbmlHeader(byteArrayOf(0x47, 0x40, 0x00, 0x10)))
    }

    @Test
    fun `ffmpeg args include genpts faststart aac filter and hevc hvc1 tag`() {
        val mp4HevcArgs = MediaMuxerHelper.buildFfmpegArgs(
            ffmpegPath = "/bin/ffmpeg",
            inputPath = "/tmp/stream.ts",
            outputPath = "/tmp/out.mp4",
            container = ContainerFormat.MP4,
            useAacAdtsFilter = true,
            useHevcTag = true,
        )
        assertTrue(mp4HevcArgs.contains("-fflags"))
        assertTrue(mp4HevcArgs.contains("+genpts"))
        assertTrue(mp4HevcArgs.contains("-avoid_negative_ts"))
        assertTrue(mp4HevcArgs.contains("make_zero"))
        assertTrue(mp4HevcArgs.contains("aac_adtstoasc"))
        assertTrue(mp4HevcArgs.contains("hvc1"))
        assertTrue(mp4HevcArgs.contains("+faststart"))

        val mkvArgs = MediaMuxerHelper.buildFfmpegArgs(
            ffmpegPath = "/bin/ffmpeg",
            inputPath = "/tmp/stream.ts",
            outputPath = "/tmp/out.mkv",
            container = ContainerFormat.MKV,
            useAacAdtsFilter = true,
            useHevcTag = true,
        )
        assertTrue(mkvArgs.contains("+genpts"))
        assertFalse(mkvArgs.contains("aac_adtstoasc"))
        assertFalse(mkvArgs.contains("+faststart"))
    }
}
