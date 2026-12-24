package com.misterdownloadmanager.android

import androidx.media3.common.C
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.engine.FocusedDownloadProgress
import com.misterdownloadmanager.android.engine.GrowSignalRegistry
import com.misterdownloadmanager.android.engine.GrowingStreamReader
import com.misterdownloadmanager.android.engine.OperatingMode
import com.misterdownloadmanager.android.engine.OperatingModeController
import com.misterdownloadmanager.android.ui.player.buildCompactDownloadStatus
import com.misterdownloadmanager.android.ui.player.nextFocusSpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class MovieFocusModeTest {

    @Test
    fun controller_normalFocusExitTransitionsAndAutoResume() {
        var nowMs = 1_000L
        val controller = OperatingModeController(clockMs = { nowMs })

        assertEquals(OperatingMode.NORMAL_MODE, controller.mode.value)
        assertTrue(controller.isDownloadAllowed("dl-movie"))
        assertTrue(controller.isDownloadAllowed("dl-other"))
        assertTrue(controller.isCastAllowed())
        assertTrue(controller.isBackgroundWorkAllowed())

        var suspendedCount = 0
        nowMs = 2_500L
        val token = controller.enterFocus(
            downloadId = "dl-movie",
            pauseOtherDownloads = { focusedId ->
                assertEquals("dl-movie", focusedId)
                setOf("dl-other-1", "dl-other-2")
            },
            suspendSubsystems = { suspendedCount++ },
        )

        assertEquals(OperatingMode.MOVIE_FOCUS_MODE, controller.mode.value)
        assertEquals(1, suspendedCount)
        assertEquals(2_500L, controller.snapshot.value.enteredAtMs)
        assertTrue(controller.isDownloadAllowed("dl-movie"))
        assertFalse(controller.isDownloadAllowed("dl-other-1"))
        assertFalse(controller.isCastAllowed())
        assertFalse(controller.isBackgroundWorkAllowed())

        val seenModesDuringRestore = mutableListOf<OperatingMode>()
        var resumedIds: Set<String> = emptySet()
        val exited = controller.exitFocus(
            token = token,
            resumeDownloads = { ids -> resumedIds = ids },
            restoreSubsystems = { seenModesDuringRestore.add(controller.mode.value) },
        )

        assertTrue(exited)
        assertEquals(listOf(OperatingMode.MOVIE_FOCUS_EXITING), seenModesDuringRestore)
        assertEquals(OperatingMode.NORMAL_MODE, controller.mode.value)
        assertEquals(setOf("dl-other-1", "dl-other-2"), resumedIds)
        assertTrue(controller.isCastAllowed())
        assertTrue(controller.isBackgroundWorkAllowed())
        assertTrue(controller.isDownloadAllowed("dl-other-1"))
    }

    @Test
    fun controller_staleTokenCannotExitAndOverlappingFocusPreservesPausedIds() {
        val controller = OperatingModeController()
        var suspendCalls = 0

        val token1 = controller.enterFocus(
            downloadId = "movie-a",
            pauseOtherDownloads = { setOf("movie-b", "archive-c") },
            suspendSubsystems = { suspendCalls++ },
        )
        val token2 = controller.enterFocus(
            downloadId = "movie-b",
            pauseOtherDownloads = { error("Should not re-pause when already in focus mode") },
            suspendSubsystems = { suspendCalls++ },
        )

        assertEquals(1, suspendCalls)
        assertEquals("movie-b", controller.snapshot.value.focusedDownloadId)
        assertEquals(setOf("archive-c"), controller.snapshot.value.pausedByFocusIds)
        assertTrue(controller.isDownloadAllowed("movie-b"))
        assertFalse(controller.isDownloadAllowed("movie-a"))
        assertFalse(controller.isDownloadAllowed("archive-c"))

        // Old activity destroy must NOT exit focus mode owned by token2
        var resumedByStale = false
        assertFalse(controller.exitFocus(token1, resumeDownloads = { resumedByStale = true }))
        assertFalse(resumedByStale)
        assertEquals(OperatingMode.MOVIE_FOCUS_MODE, controller.mode.value)

        // Current activity destroy exits cleanly and resumes remaining paused ID
        var resumedIds: Set<String> = emptySet()
        assertTrue(controller.exitFocus(token2, resumeDownloads = { resumedIds = it }))
        assertEquals(setOf("archive-c"), resumedIds)
        assertEquals(OperatingMode.NORMAL_MODE, controller.mode.value)
    }

    @Test
    fun controller_localVideoWithoutDownloadIdBlocksAllDownloadsAndCast() {
        val controller = OperatingModeController()
        val token = controller.enterFocus(
            downloadId = null,
            pauseOtherDownloads = { setOf("dl-1") },
        )
        assertFalse(controller.isDownloadAllowed("dl-1"))
        assertFalse(controller.isCastAllowed())
        assertTrue(controller.exitFocus(token))
        assertTrue(controller.isDownloadAllowed("dl-1"))
    }

    @Test
    fun growSignalRegistry_wakesPromptlyOnAppendAndFinalized() {
        val id = "sig-test-${System.nanoTime()}"
        try {
            GrowSignalRegistry.markActive(id, initialWrittenBytes = 100L)
            val started = CountDownLatch(1)
            val finished = CountDownLatch(1)
            var elapsedMs = Long.MAX_VALUE
            var waitResult = false

            val waiter = thread(isDaemon = true) {
                started.countDown()
                val t0 = System.nanoTime()
                waitResult = GrowSignalRegistry.awaitChange(id, lastSeenBytes = 100L, maxWaitMs = 2_000L)
                elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
                finished.countDown()
            }

            assertTrue(started.await(1, TimeUnit.SECONDS))
            Thread.sleep(40L)
            GrowSignalRegistry.notifyBytesAppended(id, totalWrittenBytes = 256L)

            assertTrue(finished.await(1, TimeUnit.SECONDS))
            waiter.join(500L)
            assertTrue(waitResult)
            assertTrue("Expected prompt wake (< 500ms), got ${elapsedMs}ms", elapsedMs < 500L)

            // Finalized should return immediately without waiting
            GrowSignalRegistry.notifyFinalized(id, totalWrittenBytes = 512L)
            val t1 = System.nanoTime()
            assertTrue(GrowSignalRegistry.awaitChange(id, lastSeenBytes = 999L, maxWaitMs = 2_000L))
            val finalizedElapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1)
            assertTrue("Expected immediate return after finalize, got ${finalizedElapsed}ms", finalizedElapsed < 200L)
        } finally {
            GrowSignalRegistry.clear(id)
        }
    }

    @Test
    fun growingStreamReader_streamsAcrossTemporaryEofUsingGrowSignal() {
        val id = "reader-test-${System.nanoTime()}"
        val tempFile = File.createTempFile("vdm_focus_grow_", ".ts")
        val appending = AtomicBoolean(true)
        val finalized = AtomicBoolean(false)
        try {
            val part1 = "FIRST_CHUNK_".toByteArray()
            val part2 = "SECOND_CHUNK_END".toByteArray()
            tempFile.writeBytes(part1)
            GrowSignalRegistry.markActive(id, initialWrittenBytes = part1.size.toLong())

            val reader = GrowingStreamReader(
                isStillAppending = { appending.get() },
                isFinalized = { finalized.get() },
                pollIntervalMs = 250L,
                stallTimeoutMs = 5_000L,
                downloadId = id,
            )

            val available = reader.openFile(tempFile, position = 0L, length = C.LENGTH_UNSET.toLong())
            assertEquals(part1.size.toLong(), available)

            val writer = thread(isDaemon = true) {
                Thread.sleep(60L)
                FileOutputStream(tempFile, true).use { out ->
                    out.write(part2)
                    out.flush()
                }
                GrowSignalRegistry.notifyBytesAppended(id, (part1.size + part2.size).toLong())
                Thread.sleep(30L)
                appending.set(false)
                finalized.set(true)
                GrowSignalRegistry.notifyFinalized(id, (part1.size + part2.size).toLong())
            }

            val output = ByteArrayOutputStream()
            val buf = ByteArray(16)
            while (true) {
                val read = reader.read(buf, 0, buf.size)
                if (read == C.RESULT_END_OF_INPUT) break
                output.write(buf, 0, read)
            }
            reader.close()
            writer.join(1_000L)

            assertEquals("FIRST_CHUNK_SECOND_CHUNK_END", output.toString(Charsets.UTF_8.name()))
        } finally {
            GrowSignalRegistry.clear(id)
            tempFile.delete()
        }
    }

    @Test
    fun focusHudHelpers_cycleSpeedAndFormatCompactStatus() {
        assertEquals(1.25f, nextFocusSpeed(1.0f), 0.001f)
        assertEquals(1.5f, nextFocusSpeed(1.25f), 0.001f)
        assertEquals(2.0f, nextFocusSpeed(1.5f), 0.001f)
        assertEquals(1.0f, nextFocusSpeed(2.0f), 0.001f)
        assertEquals(1.0f, nextFocusSpeed(0.75f), 0.001f)

        val baseDownload = DownloadEntity(
            id = "dl-1",
            url = "https://example.com/movie.ts",
            fileName = "movie.ts",
            displayTitle = "Movie",
            localTempPath = "/tmp/movie",
            status = DownloadStatus.COMPLETED,
        )
        assertNull(buildCompactDownloadStatus(progress = null, download = baseDownload))

        val running = FocusedDownloadProgress(
            downloadId = "dl-1",
            status = DownloadStatus.RUNNING,
            bytesDownloaded = 50L * 1024L * 1024L,
            totalBytes = 100L * 1024L * 1024L,
            speedBytesPerSec = 5L * 1024L * 1024L,
            segmentsDone = 10,
            segmentsTotal = 20,
            downloadedDurationMs = 60_000L,
            totalDurationMs = 120_000L,
            progressiveReady = true,
        )
        assertEquals(
            "Downloading 50% • 5.0 MB/s",
            buildCompactDownloadStatus(running, baseDownload.copy(status = DownloadStatus.RUNNING)),
        )
        assertEquals(
            "Finalizing…",
            buildCompactDownloadStatus(running.copy(status = DownloadStatus.MUXING), null),
        )
        assertEquals(
            "Download paused",
            buildCompactDownloadStatus(running.copy(status = DownloadStatus.PAUSED), null),
        )
    }
}
