package com.misterdownloadmanager.android.engine

import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SocketChannel
import java.nio.channels.WritableByteChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Callback invoked by the C++ native streaming core every ~300 ms with batched transfer metrics.
 */
interface NativeStreamTelemetryCallback {
    fun onNativeProgress(bytesDelta: Long, rateBytesPerSec: Long, activeStreams: Int)
}

/**
 * Kotlin bridge to `libvdm_native_stream.so` (C++ NDK, arm64-v8a, -O3).
 *
 * Uses zero-copy `sendfile64()` with 64-bit offsets (`off64_t`) for >4 GB / 40+ GB 4K files,
 * tuned 4–8 MB socket buffers, `TCP_NODELAY`, `SO_KEEPALIVE`, and a default 32 MB ring buffer.
 * Automatically falls back to zero-copy JVM `FileChannel.transferTo(...)` if the native library
 * is unavailable (e.g., local JVM unit tests or environments without NDK).
 */
object NativeStreamEngine {
    const val DEFAULT_RING_BUFFER_BYTES: Long = 32L * 1024L * 1024L
    const val PREFERRED_SOCKET_BUFFER_BYTES: Int = 8 * 1024 * 1024
    const val FALLBACK_SOCKET_BUFFER_BYTES: Int = 4 * 1024 * 1024
    const val TELEMETRY_BATCH_INTERVAL_MS: Long = 300L
    private const val TRANSFER_SLICE_BYTES: Long = 1024L * 1024L

    private val fallbackActiveStreams = AtomicInteger(0)
    private val fallbackTotalBytesSent = AtomicLong(0L)

    val isNativeLoaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("vdm_native_stream")
            nativeIsAvailable()
        }.getOrDefault(false)
    }

    val activeStreams: Int
        get() = if (isNativeLoaded) {
            runCatching { nativeGetActiveStreams() }.getOrDefault(fallbackActiveStreams.get())
        } else {
            fallbackActiveStreams.get()
        }

    val totalBytesSent: Long
        get() = if (isNativeLoaded) {
            runCatching { nativeGetTotalBytesSent() }.getOrDefault(fallbackTotalBytesSent.get())
        } else {
            fallbackTotalBytesSent.get()
        }

    fun configureRingBuffer(bytes: Long = DEFAULT_RING_BUFFER_BYTES) {
        if (isNativeLoaded) {
            runCatching { nativeSetRingBufferBytes(bytes) }
        }
    }

    fun tuneSocketFd(sockFd: Int, bufferBytes: Int = PREFERRED_SOCKET_BUFFER_BYTES) {
        if (isNativeLoaded && sockFd >= 0) {
            runCatching { nativeTuneSocket(sockFd, bufferBytes) }
        }
    }

    /**
     * Streams [length] bytes starting at 64-bit [offset] from a detached [ParcelFileDescriptor]
     * to the client socket descriptor using C++ `sendfile64()` when available, otherwise using
     * JVM `FileChannel.transferTo`.
     *
     * Note: Ownership of [filePfd] is transferred here and closed cleanly before returning.
     */
    fun streamParcelFdRange(
        clientChannel: SocketChannel,
        filePfd: ParcelFileDescriptor,
        offset: Long,
        length: Long,
        callback: NativeStreamTelemetryCallback? = null,
    ): Long {
        if (length <= 0L || offset < 0L) {
            runCatching { filePfd.close() }
            return 0L
        }

        if (isNativeLoaded) {
            val sockFd = tryExtractSocketFd(clientChannel)
            if (sockFd >= 0) {
                val detachedFileFd = try {
                    filePfd.detachFd()
                } catch (_: Throwable) {
                    -1
                }
                if (detachedFileFd >= 0) {
                    return try {
                        nativeSendFile64(sockFd, detachedFileFd, offset, length, callback)
                    } catch (_: Throwable) {
                        -1L
                    } finally {
                        runCatching {
                            ParcelFileDescriptor.adoptFd(detachedFileFd).close()
                        }
                    }
                }
            }
        }

        // Safe zero-copy JVM FileChannel fallback
        return filePfd.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { fis ->
                streamFileChannelRange(fis.channel, clientChannel, offset, length, callback)
            }
        }
    }

    /**
     * Zero-copy `FileChannel.transferTo` fallback supporting 64-bit offsets and 300 ms batched
     * telemetry updates.
     */
    fun streamFileChannelRange(
        fileChannel: FileChannel,
        outChannel: WritableByteChannel,
        start: Long,
        length: Long,
        callback: NativeStreamTelemetryCallback? = null,
    ): Long {
        if (length <= 0L || start < 0L) return 0L
        fallbackActiveStreams.incrementAndGet()
        var pos = start
        var remaining = length
        var sentTotal = 0L
        var batchBytes = 0L
        var lastTickMs = System.currentTimeMillis()
        var zeroMoveStalls = 0
        var copyBuf: ByteBuffer? = null

        try {
            while (remaining > 0L) {
                val slice = minOf(remaining, TRANSFER_SLICE_BYTES)
                val moved = try {
                    fileChannel.transferTo(pos, slice, outChannel)
                } catch (_: Throwable) {
                    -1L
                }
                if (moved > 0L) {
                    zeroMoveStalls = 0
                    pos += moved
                    remaining -= moved
                    sentTotal += moved
                    batchBytes += moved
                    fallbackTotalBytesSent.addAndGet(moved)
                } else if (moved < 0L) {
                    zeroMoveStalls = 0
                    // Fallback to direct buffer read/write if transferTo unsupported on virtual channel
                    val buf = copyBuf ?: ByteBuffer.allocateDirect(512 * 1024).also { copyBuf = it }
                    buf.clear()
                    buf.limit(minOf(buf.capacity().toLong(), remaining).toInt())
                    val read = fileChannel.read(buf, pos)
                    if (read <= 0) break
                    buf.flip()
                    while (buf.hasRemaining()) {
                        val w = outChannel.write(buf)
                        if (w <= 0) break
                        pos += w
                        remaining -= w
                        sentTotal += w
                        batchBytes += w
                        fallbackTotalBytesSent.addAndGet(w.toLong())
                    }
                } else {
                    if (pos >= fileChannel.size()) break
                    zeroMoveStalls++
                    if (zeroMoveStalls >= 100) break
                    val backoffMs = minOf(5L + (zeroMoveStalls / 2L) * 2L, 25L)
                    Thread.sleep(backoffMs)
                }

                val now = System.currentTimeMillis()
                val elapsed = now - lastTickMs
                if (elapsed >= TELEMETRY_BATCH_INTERVAL_MS && batchBytes > 0L) {
                    val rate = (batchBytes * 1000L) / elapsed.coerceAtLeast(1L)
                    callback?.onNativeProgress(batchBytes, rate, activeStreams)
                    batchBytes = 0L
                    lastTickMs = now
                }
            }
        } finally {
            val activeLeft = (fallbackActiveStreams.decrementAndGet()).coerceAtLeast(0)
            if (batchBytes > 0L) {
                val elapsed = (System.currentTimeMillis() - lastTickMs).coerceAtLeast(1L)
                val rate = (batchBytes * 1000L) / elapsed
                callback?.onNativeProgress(batchBytes, rate, activeLeft)
            }
        }
        return sentTotal
    }

    private fun tryExtractSocketFd(channel: SocketChannel): Int = tryReflectFd(channel)

    private fun tryReflectFd(channel: SocketChannel): Int {
        return runCatching {
            val fdField = channel.javaClass.getDeclaredField("fd").apply { isAccessible = true }
            val fileDescriptor = fdField.get(channel) ?: return -1
            val descriptorField = fileDescriptor.javaClass.getDeclaredField("descriptor").apply { isAccessible = true }
            (descriptorField.get(fileDescriptor) as? Int) ?: -1
        }.getOrDefault(-1)
    }

    private external fun nativeIsAvailable(): Boolean
    private external fun nativeGetActiveStreams(): Int
    private external fun nativeGetTotalBytesSent(): Long
    private external fun nativeSetRingBufferBytes(capacityBytes: Long)
    private external fun nativeTuneSocket(sockFd: Int, bufferBytes: Int)
    private external fun nativeSendFile64(
        sockFd: Int,
        fileFd: Int,
        offset64: Long,
        length64: Long,
        callback: NativeStreamTelemetryCallback?,
    ): Long
}
