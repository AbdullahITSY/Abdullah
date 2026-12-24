package com.misterdownloadmanager.android.engine

import com.misterdownloadmanager.android.data.HlsSegmentEntity
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

data class LiveTransferMetrics(
    val downloadId: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val totalDurationMs: Long = 0L,
    val downloadedDurationMs: Long = 0L,
    val activeThreads: Int = 0,
)

/**
 * Coordinates adaptive HLS scheduling between maximum-speed parallel downloading and
 * sequential-first priority bursts whenever the built-in player is actively watching [downloadId].
 */
object WatchPriorityCoordinator {
    private val activeWatchPositionMs = ConcurrentHashMap<String, Long>()

    fun setWatching(downloadId: String, playbackPositionMs: Long) {
        activeWatchPositionMs[downloadId] = playbackPositionMs.coerceAtLeast(0L)
    }

    fun clearWatching(downloadId: String) {
        activeWatchPositionMs.remove(downloadId)
    }

    fun clearAll() {
        activeWatchPositionMs.clear()
    }

    fun isWatching(downloadId: String): Boolean = activeWatchPositionMs.containsKey(downloadId)

    fun playbackPositionMs(downloadId: String): Long = activeWatchPositionMs[downloadId] ?: 0L

    /**
     * Maps a playback timestamp in milliseconds to the corresponding HLS segment index
     * using cumulative `#EXTINF` durations.
     */
    fun resolveSegmentForPosition(segments: List<HlsSegmentEntity>, positionMs: Long): Int {
        if (segments.isEmpty()) return 0
        val targetSec = positionMs.coerceAtLeast(0L) / 1000.0
        var elapsed = 0.0
        for (seg in segments) {
            elapsed += seg.durationSec.coerceAtLeast(0.0)
            if (elapsed >= targetSec) {
                return seg.segmentIndex
            }
        }
        return segments.last().segmentIndex
    }

    fun sumTotalDurationMs(segments: List<HlsSegmentEntity>): Long =
        (segments.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1000.0).roundToLong().coerceAtLeast(0L)
}

/**
 * Thread-safe HLS segment picker that switches dynamically between full parallel queue draining
 * and a sequential-first priority window anchored at the user's playback position.
 */
internal class AdaptiveSegmentScheduler(
    private val allSegments: List<HlsSegmentEntity>,
    pendingSegments: List<HlsSegmentEntity>,
    private val downloadId: String,
    private val priorityBurstConcurrency: Int = 3,
) {
    private val lock = Any()
    private val segmentByIndex = allSegments.associateBy { it.segmentIndex }
    private val remainingIndices = pendingSegments.map { it.segmentIndex }.sorted().toMutableList()
    private val inProgressIndices = mutableSetOf<Int>()

    fun isWatchingActive(): Boolean = WatchPriorityCoordinator.isWatching(downloadId)

    fun shouldYieldForWatchPriority(workerSlot: Int): Boolean {
        return isWatchingActive() && workerSlot >= priorityBurstConcurrency
    }

    fun acquireNext(workerSlot: Int): HlsSegmentEntity? {
        synchronized(lock) {
            if (remainingIndices.isEmpty()) return null
            if (shouldYieldForWatchPriority(workerSlot)) return null

            val chosenIdx: Int = if (WatchPriorityCoordinator.isWatching(downloadId)) {
                val playMs = WatchPriorityCoordinator.playbackPositionMs(downloadId)
                val targetSegIdx = WatchPriorityCoordinator.resolveSegmentForPosition(allSegments, playMs)
                // Pick the lowest remaining segment at or immediately ahead of playback position first
                val aheadIdx = remainingIndices.firstOrNull { it >= targetSegIdx }
                val picked = aheadIdx ?: remainingIndices.first()
                remainingIndices.remove(picked)
                picked
            } else {
                remainingIndices.removeAt(0)
            }
            inProgressIndices.add(chosenIdx)
            return segmentByIndex[chosenIdx]
        }
    }

    fun markFinished(segmentIndex: Int) {
        synchronized(lock) {
            inProgressIndices.remove(segmentIndex)
        }
    }

    fun requeueOnFailure(segmentIndex: Int) {
        synchronized(lock) {
            if (inProgressIndices.remove(segmentIndex) && !remainingIndices.contains(segmentIndex)) {
                remainingIndices.add(segmentIndex)
                remainingIndices.sort()
            }
        }
    }

    fun hasPendingOrInFlight(): Boolean {
        synchronized(lock) {
            return remainingIndices.isNotEmpty() || inProgressIndices.isNotEmpty()
        }
    }
}
