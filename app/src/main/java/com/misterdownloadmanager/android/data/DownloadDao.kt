package com.misterdownloadmanager.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE queueId = :queueId ORDER BY createdAtMs ASC")
    fun observeByQueue(queueId: String): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status IN ('RUNNING', 'MUXING', 'QUEUED') ORDER BY createdAtMs ASC")
    suspend fun getActiveOrQueued(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE status IN ('RUNNING', 'MUXING')")
    suspend fun getCurrentlyRunning(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<DownloadEntity?>

    @Query("UPDATE downloads SET lastPlaybackPositionMs = :positionMs WHERE id = :id")
    suspend fun updatePlaybackPosition(id: String, positionMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DownloadEntity)

    @Query(
        "UPDATE downloads SET status = :status, errorMessage = :errorMessage, " +
            "speedBytesPerSec = CASE WHEN :status IN ('PAUSED', 'COMPLETED', 'FAILED', 'QUEUED') THEN 0 ELSE speedBytesPerSec END, " +
            "activeThreads = CASE WHEN :status IN ('PAUSED', 'COMPLETED', 'FAILED', 'QUEUED', 'MUXING') THEN 0 ELSE activeThreads END, " +
            "updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateStatus(
        id: String,
        status: DownloadStatus,
        errorMessage: String? = null,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET bytesDownloaded = :bytes, totalBytes = :total, " +
            "speedBytesPerSec = :speed, etaSeconds = :eta, " +
            "segmentsDone = :segDone, segmentsTotal = :segTotal, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateProgress(
        id: String,
        bytes: Long,
        total: Long,
        speed: Long,
        eta: Long,
        segDone: Int,
        segTotal: Int,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET partialFilePath = :partialPath, lastAppendedSegmentIndex = :lastIndex, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateProgressiveState(
        id: String,
        partialPath: String?,
        lastIndex: Int,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET totalDurationMs = :totalDurationMs, downloadedDurationMs = :downloadedDurationMs, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateDurationMetadata(
        id: String,
        totalDurationMs: Long,
        downloadedDurationMs: Long,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET downloadedDurationMs = :downloadedDurationMs, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateDownloadedDuration(
        id: String,
        downloadedDurationMs: Long,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET activeThreads = :activeThreads, retryCount = :retryCount, updatedAtMs = :now WHERE id = :id")
    suspend fun updateRuntimeMetrics(
        id: String,
        activeThreads: Int,
        retryCount: Int,
        now: Long = System.currentTimeMillis(),
    )

    @Query("SELECT * FROM downloads WHERE status != 'COMPLETED' ORDER BY updatedAtMs DESC")
    suspend fun getIncompleteDownloads(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE waitingForRefresh = 1 AND status != 'COMPLETED' ORDER BY refreshRequestedAtMs DESC")
    suspend fun getWaitingForRefreshDownloads(): List<DownloadEntity>

    @Query(
        "UPDATE downloads SET waitingForRefresh = :waiting, refreshRequestedAtMs = :requestedAtMs, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun setWaitingForRefresh(
        id: String,
        waiting: Boolean,
        requestedAtMs: Long = if (waiting) System.currentTimeMillis() else 0L,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET conversionStage = :stage, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateConversionStage(
        id: String,
        stage: String?,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET torrentSequential = :sequential, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateTorrentSequential(
        id: String,
        sequential: Boolean,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET torrentSelectedFilesJson = :selectedJson, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateTorrentSelectedFiles(
        id: String,
        selectedJson: String,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET seedCount = :seeds, peerCount = :peers, uploadSpeedBytesPerSec = :uploadSpeed, " +
            "partialFilePath = COALESCE(:playablePath, partialFilePath), updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateTorrentStats(
        id: String,
        seeds: Int,
        peers: Int,
        uploadSpeed: Long,
        playablePath: String? = null,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET url = :url, headersJson = :headersJson, waitingForRefresh = 0, " +
            "refreshRequestedAtMs = 0, errorMessage = NULL, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateSourceUrlAndHeaders(
        id: String,
        url: String,
        headersJson: String,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET acceptRanges = :acceptRanges, etag = :etag, " +
            "lastModified = :lastModified, totalBytes = :totalBytes, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateRangeMetadata(
        id: String,
        acceptRanges: Boolean,
        etag: String?,
        lastModified: String?,
        totalBytes: Long,
        now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET status = 'COMPLETED', outputUri = :outputUri, partialFilePath = NULL, " +
            "bytesDownloaded = :finalBytes, totalBytes = :finalBytes, " +
            "speedBytesPerSec = 0, uploadSpeedBytesPerSec = 0, etaSeconds = 0, activeThreads = 0, " +
            "waitingForRefresh = 0, errorMessage = NULL, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun markCompleted(
        id: String,
        outputUri: String,
        finalBytes: Long,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET fileName = :fileName, containerFormat = :container, updatedAtMs = :now WHERE id = :id")
    suspend fun renameAndSetContainer(
        id: String,
        fileName: String,
        container: ContainerFormat,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET status = 'PAUSED', speedBytesPerSec = 0, activeThreads = 0, updatedAtMs = :now WHERE status IN ('RUNNING', 'MUXING', 'QUEUED')")
    suspend fun pauseAllActive(now: Long = System.currentTimeMillis())

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM downloads WHERE status = 'COMPLETED'")
    suspend fun clearCompleted()

    // HLS Segments
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSegments(segments: List<HlsSegmentEntity>)

    @Query("SELECT * FROM hls_segments WHERE downloadId = :downloadId ORDER BY segmentIndex ASC")
    suspend fun getSegments(downloadId: String): List<HlsSegmentEntity>

    @Query("UPDATE hls_segments SET completed = 1, bytesDownloaded = :bytes WHERE downloadId = :downloadId AND segmentIndex = :index")
    suspend fun markSegmentCompleted(downloadId: String, index: Int, bytes: Long)

    @Query("UPDATE hls_segments SET completed = 0, bytesDownloaded = 0 WHERE downloadId = :downloadId AND segmentIndex <= :maxIndex")
    suspend fun resetSegmentsUpTo(downloadId: String, maxIndex: Int)

    @Query("DELETE FROM hls_segments WHERE downloadId = :downloadId")
    suspend fun deleteSegmentsForDownload(downloadId: String)

    // Queues
    @Query("SELECT * FROM queues ORDER BY id ASC")
    fun observeQueues(): Flow<List<QueueEntity>>

    @Query("SELECT * FROM queues WHERE id = :id LIMIT 1")
    suspend fun getQueue(id: String): QueueEntity?

    @Query("SELECT * FROM queues")
    suspend fun getAllQueues(): List<QueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQueue(queue: QueueEntity)

    @Query("DELETE FROM queues WHERE id = :id")
    suspend fun deleteQueue(id: String)

    @Query("UPDATE downloads SET diagnosticLogPath = :logPath, updatedAtMs = :now WHERE id = :id")
    suspend fun updateDiagnosticLogPath(
        id: String,
        logPath: String?,
        now: Long = System.currentTimeMillis(),
    )

    @Query("SELECT * FROM downloads WHERE playlistId = :playlistId ORDER BY playlistIndex ASC, createdAtMs ASC")
    suspend fun getByPlaylist(playlistId: String): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE playlistId = :playlistId ORDER BY playlistIndex ASC, createdAtMs ASC")
    fun observeByPlaylist(playlistId: String): Flow<List<DownloadEntity>>

    // Playlists
    @Query("SELECT * FROM playlists ORDER BY createdAtMs DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id LIMIT 1")
    suspend fun getPlaylist(id: String): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Query(
        "UPDATE playlists SET completedItems = :completed, failedItems = :failed, updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updatePlaylistCounts(
        id: String,
        completed: Int,
        failed: Int,
        now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE playlists SET isPaused = :paused, updatedAtMs = :now WHERE id = :id")
    suspend fun setPlaylistPaused(
        id: String,
        paused: Boolean,
        now: Long = System.currentTimeMillis(),
    )
}
