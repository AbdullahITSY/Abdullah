package com.misterdownloadmanager.android

import androidx.media3.common.C
import com.misterdownloadmanager.android.engine.GrowingStreamReader
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class GrowingFileDataSourceTest {

    @Test
    fun `reads initial bytes then streams newly appended bytes until finalized`() {
        val tempFile = File.createTempFile("vdm_growing_", ".ts")
        try {
            val part1 = "FIRST_CHUNK_".toByteArray()
            val part2 = "SECOND_APPENDED_CHUNK".toByteArray()
            tempFile.writeBytes(part1)

            val appending = AtomicBoolean(true)
            val finalized = AtomicBoolean(false)

            val reader = GrowingStreamReader(
                isStillAppending = { appending.get() },
                isFinalized = { finalized.get() },
                pollIntervalMs = 30L,
                stallTimeoutMs = 3_000L,
            )

            val openedLen = reader.openFile(tempFile, position = 0L, length = C.LENGTH_UNSET.toLong())
            assertEquals(part1.size.toLong(), openedLen)

            val writer = thread(start = true) {
                Thread.sleep(150L)
                FileOutputStream(tempFile, true).use {
                    it.write(part2)
                    it.flush()
                }
                Thread.sleep(80L)
                appending.set(false)
                finalized.set(true)
            }

            val collected = mutableListOf<Byte>()
            val buf = ByteArray(64)
            while (true) {
                val read = reader.read(buf, 0, buf.size)
                if (read == C.RESULT_END_OF_INPUT) break
                for (i in 0 until read) {
                    collected.add(buf[i])
                }
            }
            reader.close()
            writer.join(2_000L)

            val resultText = String(collected.toByteArray())
            assertEquals("FIRST_CHUNK_SECOND_APPENDED_CHUNK", resultText)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `stops cleanly at EOF when appending stops without finalize`() {
        val tempFile = File.createTempFile("vdm_paused_", ".ts")
        try {
            tempFile.writeBytes("PARTIAL_STREAM".toByteArray())
            val reader = GrowingStreamReader(
                isStillAppending = { false },
                isFinalized = { false },
                pollIntervalMs = 20L,
                stallTimeoutMs = 1_000L,
            )
            val openedLen = reader.openFile(tempFile, position = 0L, length = C.LENGTH_UNSET.toLong())
            assertEquals(14L, openedLen)

            val buf = ByteArray(64)
            val firstRead = reader.read(buf, 0, buf.size)
            assertEquals(14, firstRead)
            assertEquals(C.RESULT_END_OF_INPUT, reader.read(buf, 0, buf.size))
            reader.close()
        } finally {
            tempFile.delete()
        }
    }
}
