package com.misterdownloadmanager.android.engine

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Pure JVM file reader core that polls an actively growing local file until [isStillAppending]
 * becomes false or [stallTimeoutMs] elapses.
 */
internal class GrowingStreamReader(
    private val isStillAppending: () -> Boolean,
    private val isFinalized: () -> Boolean,
    private val pollIntervalMs: Long = 100L,
    private val stallTimeoutMs: Long = 45_000L,
    private val downloadId: String? = null,
) {
    private var raf: RandomAccessFile? = null
    private var readPosition: Long = 0L
    private var boundedBytesRemaining: Long = C.LENGTH_UNSET.toLong()

    @Volatile
    private var closed = false

    fun openFile(file: File, position: Long, length: Long): Long {
        closed = false

        if (!file.exists()) {
            val waitStart = System.currentTimeMillis()
            while (!closed && !file.exists() && isStillAppending() &&
                (System.currentTimeMillis() - waitStart) < stallTimeoutMs
            ) {
                if (!waitForMoreData(lastSeenBytes = 0L)) break
            }
            if (!file.exists()) {
                throw IOException("Media file does not exist: ${file.absolutePath}")
            }
        }

        val handle = RandomAccessFile(file, "r")
        raf = handle
        readPosition = position.coerceAtLeast(0L)

        // If seeking near/past current written edge while actively downloading, wait briefly for bytes.
        if (readPosition > handle.length() && isStillAppending()) {
            val waitStart = System.currentTimeMillis()
            while (!closed && readPosition > handle.length() && isStillAppending() &&
                (System.currentTimeMillis() - waitStart) < 10_000L
            ) {
                if (!waitForMoreData(lastSeenBytes = handle.length())) break
            }
        }

        if (readPosition > handle.length()) {
            close()
            throw EOFException("Requested position $readPosition past EOF ${handle.length()}")
        }

        handle.seek(readPosition)

        val currentLen = handle.length()
        if (length != C.LENGTH_UNSET.toLong()) {
            boundedBytesRemaining = length
            return length
        }

        if (!isStillAppending() && isFinalized()) {
            val exactRemaining = (currentLen - readPosition).coerceAtLeast(0L)
            boundedBytesRemaining = exactRemaining
            return exactRemaining
        }

        // Return current known remaining bytes so ExoPlayer's extractors (e.g., TsDurationReader)
        // can calculate a seekable SeekMap without blocking, while keeping `boundedBytesRemaining`
        // unset so `read()` continuously streams newly appended segments.
        boundedBytesRemaining = C.LENGTH_UNSET.toLong()
        return (currentLen - readPosition).coerceAtLeast(0L)
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (closed) return C.RESULT_END_OF_INPUT
        if (boundedBytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val handle = raf ?: return C.RESULT_END_OF_INPUT
        var waitStartMs = -1L

        while (!closed && !Thread.currentThread().isInterrupted) {
            val maxRead = if (boundedBytesRemaining != C.LENGTH_UNSET.toLong()) {
                minOf(length.toLong(), boundedBytesRemaining).toInt()
            } else {
                length
            }
            if (maxRead <= 0) return C.RESULT_END_OF_INPUT

            handle.seek(readPosition)
            val bytesRead = handle.read(buffer, offset, maxRead)
            if (bytesRead > 0) {
                readPosition += bytesRead
                waitStartMs = -1L
                if (boundedBytesRemaining != C.LENGTH_UNSET.toLong()) {
                    boundedBytesRemaining -= bytesRead
                }
                return bytesRead
            }

            // Reached current disk EOF. Check if more segments are still actively arriving.
            if (!isStillAppending()) {
                // One quick check in case final bytes flushed simultaneously.
                if (isFinalized() && handle.length() > readPosition) {
                    continue
                }
                return C.RESULT_END_OF_INPUT
            }

            val now = System.currentTimeMillis()
            if (waitStartMs < 0L) {
                waitStartMs = now
            } else if ((now - waitStartMs) >= stallTimeoutMs) {
                return C.RESULT_END_OF_INPUT
            }
            if (!waitForMoreData(lastSeenBytes = readPosition)) {
                return C.RESULT_END_OF_INPUT
            }
        }
        return C.RESULT_END_OF_INPUT
    }

    fun close() {
        closed = true
        downloadId?.let { GrowSignalRegistry.wakeAll(it) }
        try {
            raf?.close()
        } finally {
            raf = null
        }
    }

    private fun waitForMoreData(lastSeenBytes: Long): Boolean {
        val id = downloadId
        return if (id != null) {
            GrowSignalRegistry.awaitChange(
                downloadId = id,
                lastSeenBytes = lastSeenBytes,
                maxWaitMs = maxOf(pollIntervalMs, 500L),
            )
        } else {
            sleepSilently(pollIntervalMs)
        }
    }

    private fun sleepSilently(ms: Long): Boolean {
        return try {
            Thread.sleep(ms)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}

/**
 * A Media3 [DataSource] that reads from an actively growing local download file (such as an HLS
 * progressive `.ts` stream or direct `.part` file) and wakes efficiently as new bytes append on
 * disk, returning [C.RESULT_END_OF_INPUT] only once the download has stopped growing or finalized.
 */
@UnstableApi
class GrowingFileDataSource(
    isStillAppending: () -> Boolean,
    isFinalized: () -> Boolean,
    pollIntervalMs: Long = 100L,
    stallTimeoutMs: Long = 45_000L,
    downloadId: String? = null,
) : BaseDataSource(/* isNetwork = */ false) {

    private val reader = GrowingStreamReader(
        isStillAppending = isStillAppending,
        isFinalized = isFinalized,
        pollIntervalMs = pollIntervalMs,
        stallTimeoutMs = stallTimeoutMs,
        downloadId = downloadId,
    )
    private var uri: Uri? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val path = dataSpec.uri.path
            ?: throw IOException("GrowingFileDataSource requires a file URI path: ${dataSpec.uri}")
        transferInitializing(dataSpec)
        val available = try {
            reader.openFile(File(path), dataSpec.position, dataSpec.length)
        } catch (t: Throwable) {
            reader.close()
            throw t
        }
        opened = true
        transferStarted(dataSpec)
        return available
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val bytesRead = reader.read(buffer, offset, length)
        if (bytesRead > 0) {
            bytesTransferred(bytesRead)
        }
        return bytesRead
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            reader.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(
        private val isStillAppending: () -> Boolean,
        private val isFinalized: () -> Boolean,
        private val downloadIdProvider: () -> String? = { null },
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = GrowingFileDataSource(
            isStillAppending = isStillAppending,
            isFinalized = isFinalized,
            downloadId = downloadIdProvider(),
        )
    }
}
