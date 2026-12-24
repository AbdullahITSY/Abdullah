package com.misterdownloadmanager.android.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight per-download byte-availability monitor linking a single sequential file writer
 * to [GrowingFileDataSource] readers without busy-sleep polling.
 *
 * Keeps zero media bytes in RAM — tracks only the latest flushed offset and EOF state.
 */
object GrowSignalRegistry {
    internal class Signal {
        val lock = Object()

        @Volatile
        var writtenBytes: Long = 0L

        @Volatile
        var finalized: Boolean = false

        @Volatile
        var stopped: Boolean = false
    }

    private val signals = ConcurrentHashMap<String, Signal>()

    private fun signalFor(downloadId: String): Signal =
        signals.getOrPut(downloadId) { Signal() }

    fun markActive(downloadId: String, initialWrittenBytes: Long = 0L) {
        val sig = signalFor(downloadId)
        synchronized(sig.lock) {
            sig.finalized = false
            sig.stopped = false
            if (initialWrittenBytes > sig.writtenBytes) {
                sig.writtenBytes = initialWrittenBytes
            }
            sig.lock.notifyAll()
        }
    }

    fun notifyBytesAppended(downloadId: String, totalWrittenBytes: Long) {
        val sig = signals[downloadId] ?: return
        synchronized(sig.lock) {
            if (totalWrittenBytes > sig.writtenBytes) {
                sig.writtenBytes = totalWrittenBytes
            }
            sig.lock.notifyAll()
        }
    }

    fun notifyFinalized(downloadId: String, totalWrittenBytes: Long = -1L) {
        val sig = signalFor(downloadId)
        synchronized(sig.lock) {
            if (totalWrittenBytes > sig.writtenBytes) {
                sig.writtenBytes = totalWrittenBytes
            }
            sig.finalized = true
            sig.stopped = false
            sig.lock.notifyAll()
        }
    }

    fun notifyStopped(downloadId: String) {
        val sig = signals[downloadId] ?: return
        synchronized(sig.lock) {
            sig.stopped = true
            sig.lock.notifyAll()
        }
    }

    /**
     * Efficiently blocks the reader thread until new bytes arrive, the download finalizes/stops,
     * or [maxWaitMs] elapses. Returns `false` if interrupted.
     */
    fun awaitChange(downloadId: String, lastSeenBytes: Long, maxWaitMs: Long): Boolean {
        val sig = signalFor(downloadId)
        synchronized(sig.lock) {
            if (sig.writtenBytes > lastSeenBytes || sig.finalized || sig.stopped) {
                return true
            }
            return try {
                sig.lock.wait(maxWaitMs.coerceAtLeast(1L))
                true
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
    }

    fun wakeAll(downloadId: String) {
        val sig = signals[downloadId] ?: return
        synchronized(sig.lock) {
            sig.lock.notifyAll()
        }
    }

    fun clear(downloadId: String) {
        val sig = signals.remove(downloadId) ?: return
        synchronized(sig.lock) {
            sig.stopped = true
            sig.lock.notifyAll()
        }
    }
}
