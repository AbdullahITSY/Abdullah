package com.misterdownloadmanager.android.engine

import android.content.Context
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.IntentCaptureParser
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.Transfers
import com.misterdownloadmanager.android.VdmEventBus
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadCategory
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadRepository
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.HeaderJsonCodec
import com.misterdownloadmanager.android.data.HlsSegmentEntity
import com.misterdownloadmanager.android.data.MediaConvertFormat
import com.misterdownloadmanager.android.data.PlaylistEntity
import com.misterdownloadmanager.android.data.SettingsStore
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.VdmSettings
import com.misterdownloadmanager.android.data.VdmStorage
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private data class DownloadChunk(
    val index: Int,
    val start: Long,
    val end: Long,
    @Volatile var current: Long,
) {
    fun isComplete(): Boolean = current > end
}

private class SpeedLimiter(private val kbps: Int) {
    private val bytesPerSec = kbps * 1024L
    private var windowStartMs = System.currentTimeMillis()
    private var bytesInWindow = 0L
    private val lock = Any()

    suspend fun consume(bytes: Int) {
        if (bytesPerSec <= 0L || bytes <= 0) return
        var sleepMs = 0L
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (now - windowStartMs >= 1000L) {
                windowStartMs = now
                bytesInWindow = 0L
            }
            bytesInWindow += bytes
            if (bytesInWindow > bytesPerSec) {
                sleepMs = (windowStartMs + 1000L - now).coerceIn(10L, 1000L)
            }
        }
        if (sleepMs > 0L) delay(sleepMs)
    }
}

private class HttpStatusException(val code: Int, message: String) : IOException("HTTP $code: $message")

private class ResolvedHtmlMediaException(val media: ExtractedHtmlMedia) : IOException("Resolved HTML page to media URL")

class DownloadManagerCore private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settingsStore = SettingsStore(context)
    val repository = DownloadRepository(context)
    val ytDlpManager = YtDlpManager(context, settingsStore)

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val keyCache = ConcurrentHashMap<String, ByteArray>()
    private val hlsRefreshPendingIds = ConcurrentHashMap.newKeySet<String>()
    private val hlsDbWriteInFlight = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicBoolean>()
    private val _liveMetricsFlow = MutableStateFlow<Map<String, LiveTransferMetrics>>(emptyMap())
    val liveMetricsFlow: StateFlow<Map<String, LiveTransferMetrics>> = _liveMetricsFlow.asStateFlow()

    val downloadsFlow: Flow<List<DownloadEntity>> = repository.downloadsFlow

    private fun publishLiveMetrics(metrics: LiveTransferMetrics) {
        _liveMetricsFlow.update { current ->
            if (current[metrics.downloadId] == metrics) current else current + (metrics.downloadId to metrics)
        }
    }

    private fun clearLiveMetrics(downloadId: String) {
        hlsDbWriteInFlight.remove(downloadId)
        _liveMetricsFlow.update { current ->
            if (!current.containsKey(downloadId)) current else current - downloadId
        }
    }

    init {
        scope.launch {
            repository.ensureDefaultQueues()
            repository.reconcileInterruptedDownloads()
            settingsStore.settingsFlow.collect { s ->
                VdmLogger.redactTokens = s.redactLogs
            }
        }
    }

    fun startOrResume(downloadId: String) {
        if (!AppOperatingModeManager.isDownloadAllowed(downloadId)) {
            VdmLogger.info(context, "FOCUS", "Deferred start/resume of $downloadId during MOVIE_FOCUS_MODE")
            return
        }
        if (activeJobs[downloadId]?.isActive == true) return
        GrowSignalRegistry.markActive(downloadId)
        val job = scope.launch {
            runDownloadTask(downloadId)
        }
        activeJobs[downloadId] = job
        job.invokeOnCompletion {
            activeJobs.remove(downloadId)
            scope.launch { dispatchNextQueued() }
        }
    }

    @Volatile
    private var focusPauseDbJob: Job? = null

    /**
     * Pauses every currently running download EXCEPT [focusedDownloadId] for mandatory
     * MOVIE_FOCUS_MODE and returns the exact set of download IDs that were paused so they can
     * be automatically resumed when exiting Focus Mode.
     */
    fun enterMovieFocusIsolation(focusedDownloadId: String?): Set<String> {
        val toPause = activeJobs.keys.filter { id ->
            id != focusedDownloadId && activeJobs[id]?.isActive == true
        }.toSet()
        if (toPause.isEmpty()) return emptySet()
        toPause.forEach { id ->
            ytDlpManager.cancelProcess(id)
            activeJobs.remove(id)?.cancel()
            clearLiveMetrics(id)
            GrowSignalRegistry.notifyStopped(id)
        }
        val prevJob = focusPauseDbJob
        focusPauseDbJob = scope.launch {
            prevJob?.join()
            toPause.forEach { id ->
                val item = repository.dao.getById(id)
                if (item != null && item.status != DownloadStatus.COMPLETED) {
                    repository.dao.updateStatus(id, DownloadStatus.PAUSED, null)
                }
            }
            syncTransferNotificationState()
            VdmLogger.info(context, "FOCUS", "Paused ${toPause.size} non-focused download(s) for MOVIE_FOCUS_MODE")
        }
        return toPause
    }

    fun exitMovieFocusIsolation(resumeIds: Set<String>) {
        if (resumeIds.isEmpty()) return
        val pendingPauseJob = focusPauseDbJob
        scope.launch {
            pendingPauseJob?.join()
            resumeIds.forEach { id ->
                val item = repository.dao.getById(id)
                if (item != null && item.status != DownloadStatus.COMPLETED && item.status != DownloadStatus.FAILED) {
                    startOrResume(id)
                }
            }
            VdmLogger.info(context, "FOCUS", "Auto-resumed ${resumeIds.size} download(s) after MOVIE_FOCUS_MODE")
        }
    }

    fun cancelOtherYtDlpProcesses(focusedDownloadId: String?) {
        activeJobs.keys.forEach { id ->
            if (id != focusedDownloadId) {
                ytDlpManager.cancelProcess(id)
            }
        }
    }

    fun retryConversion(downloadId: String) {
        if (activeJobs[downloadId]?.isActive == true) return
        val job = scope.launch {
            val item = repository.dao.getById(downloadId) ?: return@launch
            val partialFile = item.partialFilePath?.let { File(it) }
            if (partialFile == null || !partialFile.exists() || partialFile.length() <= 0L) {
                startOrResume(downloadId)
                return@launch
            }
            val workDir = File(item.localTempPath).let { if (it.isDirectory) it else it.parentFile ?: File(context.filesDir, "transfers/${item.id}") }
            val headers = HeaderJsonCodec.decode(item.headersJson)
            val category = VdmStorage.categorize(
                fileName = item.fileName,
                mimeType = item.containerFormat.mimeType,
                streamKind = item.streamKind,
                url = item.url,
                headers = headers,
                sourceApp = item.sourceApp,
            )
            val canDirectWrite = item.saveFolderUri.isNullOrBlank() &&
                VdmStorage.canDirectWritePublicDownloads(context) &&
                VdmStorage.ensureVdmFoldersExist(context)
            val directDestDir = if (canDirectWrite) VdmStorage.publicCategoryDir(category).apply { mkdirs() } else null
            val hlsIndexFile = File("${partialFile.absolutePath}.hlsindex")

            try {
                runCatching { Transfers.ensureRunning(context) }
                remuxAndFinalizeHls(
                    initial = item,
                    progressiveFile = partialFile,
                    hlsIndexFile = hlsIndexFile,
                    workDir = workDir,
                    directDestDir = directDestDir,
                    category = category,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                val reason = err.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: err.message?.takeIf { it.isNotBlank() }
                    ?: err.javaClass.simpleName
                VdmLogger.error(context, "FFMPEG", "Retry conversion failed for ${item.fileName}: $reason", err)
                repository.dao.updateConversionStage(downloadId, null)
                repository.dao.updateStatus(downloadId, DownloadStatus.FAILED, reason)
                VdmEventBus.pendingNotice.value = reason.lineSequence().firstOrNull().orEmpty()
            } finally {
                clearLiveMetrics(downloadId)
                runCatching { syncTransferNotificationState() }
            }
        }
        activeJobs[downloadId] = job
        job.invokeOnCompletion {
            activeJobs.remove(downloadId)
        }
    }

    /**
     * Explicitly remuxes a preserved playable `.ts` partial file into an `.mkv` container
     * at the user's request. Never deletes the `.ts` source on failure.
     */
    fun remuxToMkv(downloadId: String) {
        if (activeJobs[downloadId]?.isActive == true) return
        val job = scope.launch {
            val item = repository.dao.getById(downloadId) ?: return@launch
            val partialFile = item.partialFilePath?.let { File(it) }
            if (partialFile == null || !partialFile.exists() || partialFile.length() <= 0L) {
                val msg = context.getString(R.string.msg_partial_not_ready)
                VdmEventBus.pendingNotice.value = msg
                return@launch
            }
            val workDir = File(item.localTempPath).let {
                if (it.isDirectory) it else it.parentFile ?: File(context.filesDir, "transfers/${item.id}")
            }
            val headers = HeaderJsonCodec.decode(item.headersJson)
            val category = VdmStorage.categorize(
                fileName = item.fileName,
                mimeType = ContainerFormat.MKV.mimeType,
                streamKind = item.streamKind,
                url = item.url,
                headers = headers,
                sourceApp = item.sourceApp,
            )
            val canDirectWrite = item.saveFolderUri.isNullOrBlank() &&
                VdmStorage.canDirectWritePublicDownloads(context) &&
                VdmStorage.ensureVdmFoldersExist(context)
            val directDestDir = if (canDirectWrite) VdmStorage.publicCategoryDir(category).apply { mkdirs() } else null
            val targetName = "${item.fileName.substringBeforeLast('.')}.mkv"

            try {
                runCatching { Transfers.ensureRunning(context) }
                clearLiveMetrics(item.id)
                repository.dao.updateConversionStage(item.id, "CONVERTING_MKV")
                repository.dao.updateStatus(item.id, DownloadStatus.MUXING, null)
                VdmEventBus.pendingNotice.value = context.getString(R.string.msg_remux_mkv_started)
                syncTransferNotificationState()

                val exportedUri: String
                val finalSize: Long
                val oldTsPath = partialFile.absolutePath
                val hlsIndexFile = File("$oldTsPath.hlsindex")
                if (directDestDir != null) {
                    val finalDestFile = MediaMuxerHelper.resolveUniqueFile(directDestDir, targetName)
                    val muxRes = MediaMuxerHelper.remuxCombinedFile(
                        context = context,
                        combinedStreamFile = partialFile,
                        outputFile = finalDestFile,
                        container = ContainerFormat.MKV,
                    )
                    if (muxRes.isFailure) {
                        MediaMuxerHelper.lastDiagnosticLogPath?.let { logPath ->
                            repository.dao.updateDiagnosticLogPath(item.id, logPath)
                        }
                        muxRes.getOrThrow()
                    }
                    check(finalDestFile.exists() && finalDestFile.length() > 0L) {
                        "FFmpeg MKV remux produced an empty output file"
                    }
                    runCatching { partialFile.delete() }
                    runCatching { hlsIndexFile.delete() }
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(oldTsPath, finalDestFile.absolutePath),
                        arrayOf(null, ContainerFormat.MKV.mimeType),
                        null,
                    )
                    exportedUri = finalDestFile.absolutePath
                    finalSize = finalDestFile.length()
                } else {
                    val muxedLocal = File(workDir, targetName)
                    val muxRes = MediaMuxerHelper.remuxCombinedFile(
                        context = context,
                        combinedStreamFile = partialFile,
                        outputFile = muxedLocal,
                        container = ContainerFormat.MKV,
                    )
                    if (muxRes.isFailure) {
                        MediaMuxerHelper.lastDiagnosticLogPath?.let { logPath ->
                            repository.dao.updateDiagnosticLogPath(item.id, logPath)
                        }
                        muxRes.getOrThrow()
                    }
                    exportedUri = MediaMuxerHelper.exportToDestination(
                        context = context,
                        sourceFile = muxedLocal,
                        fileName = targetName,
                        mimeType = ContainerFormat.MKV.mimeType,
                        saveFolderUri = item.saveFolderUri,
                        category = category,
                    ).getOrThrow()
                    finalSize = muxedLocal.length()
                    runCatching { partialFile.delete() }
                    runCatching { hlsIndexFile.delete() }
                }

                downloadExternalSubtitles(item.copy(fileName = targetName), exportedUri, directDestDir)
                repository.dao.renameAndSetContainer(item.id, targetName, ContainerFormat.MKV)
                repository.dao.updateConversionStage(item.id, "COMPLETED")
                repository.dao.markCompleted(item.id, exportedUri, finalSize)
                repository.dao.deleteSegmentsForDownload(item.id)
                workDir.deleteRecursively()
                updatePlaylistProgress(item.playlistId)
                VdmEventBus.pendingNotice.value = context.getString(R.string.msg_remux_mkv_done, targetName)
                Transfers.postCompletion(context, targetName, success = true)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                val baseReason = err.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: err.message?.takeIf { it.isNotBlank() }
                    ?: err.javaClass.simpleName
                val fullReason = "$baseReason\n${context.getString(R.string.msg_ts_preserved_mkv_hint)}"
                VdmLogger.error(context, "FFMPEG", "MKV remux failed for ${item.fileName}: $baseReason", err)
                MediaMuxerHelper.lastDiagnosticLogPath?.let { logPath ->
                    repository.dao.updateDiagnosticLogPath(item.id, logPath)
                }
                repository.dao.updateConversionStage(item.id, null)
                repository.dao.updateStatus(item.id, DownloadStatus.FAILED, fullReason)
                updatePlaylistProgress(item.playlistId)
                VdmEventBus.pendingNotice.value = baseReason.lineSequence().firstOrNull().orEmpty()
            } finally {
                clearLiveMetrics(downloadId)
                runCatching { syncTransferNotificationState() }
            }
        }
        activeJobs[downloadId] = job
        job.invokeOnCompletion {
            activeJobs.remove(downloadId)
        }
    }

    /**
     * Enqueues a validated Snaptube `schema_version = "1.0"` media package or ordered playlist.
     * Returns the created download entities (ordered for playlists).
     */
    suspend fun enqueueStructuredPayload(
        payload: SnaptubeMediaContract.ParsedContractPayload,
        queueId: String = "main",
        startImmediately: Boolean = true,
    ): List<DownloadEntity> {
        val settings = settingsStore.snapshot()
        val playlistId = if (payload.isPlaylist) UUID.randomUUID().toString() else null
        if (playlistId != null) {
            repository.dao.upsertPlaylist(
                PlaylistEntity(
                    id = playlistId,
                    title = payload.playlistTitle ?: "Playlist",
                    sourceApp = payload.sourceApp,
                    totalItems = payload.items.size,
                    completedItems = 0,
                    failedItems = 0,
                    isPaused = !startImmediately,
                ),
            )
        }

        val created = mutableListOf<DownloadEntity>()
        val total = payload.items.size
        val now = System.currentTimeMillis()
        payload.items.forEachIndexed { idx, item ->
            val primaryUrl = item.primaryUrl()
            if (SnaptubeMediaContract.validateHttpUrl(primaryUrl) == null) return@forEachIndexed

            val isAudioOnly = item.kind == SnaptubeMediaContract.MediaJobKind.AUDIO_ONLY
            val desiredContainer = if (item.processing.outputContainer.equals("mkv", ignoreCase = true)) {
                ContainerFormat.MKV
            } else {
                ContainerFormat.MP4
            }
            val streamKind = if (isAudioOnly) {
                StreamKind.DIRECT
            } else {
                IntentCaptureParser.detectStreamKind(primaryUrl, item.videoTrack?.mimeType)
            }
            val baseTitle = if (payload.isPlaylist) {
                item.formattedOrderedTitle(total)
            } else {
                IntentCaptureParser.sanitizeFileName(item.title).ifBlank { "media" }
            }
            val finalFileName = if (isAudioOnly) {
                val ext = item.audioTracks.firstOrNull()?.container?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                    ?: primaryUrl.substringBefore('?').substringAfterLast('.', "").lowercase()
                        .takeIf { it in setOf("m4a", "mp3", "aac", "opus", "ogg", "flac", "wav") }
                    ?: "m4a"
                val stripped = baseTitle.replace(Regex("\\.[a-zA-Z0-9]{2,5}$"), "")
                "$stripped.$ext"
            } else {
                IntentCaptureParser.buildFinalFileName(
                    baseOrRawTitle = baseTitle,
                    url = primaryUrl,
                    streamKind = streamKind,
                    container = desiredContainer,
                    hasExplicitTitle = true,
                )
            }
            val mimeType = if (isAudioOnly) {
                item.audioTracks.firstOrNull()?.mimeType ?: "audio/mp4"
            } else {
                item.videoTrack?.mimeType ?: desiredContainer.mimeType
            }
            val category = VdmStorage.categorize(
                fileName = finalFileName,
                mimeType = mimeType,
                streamKind = streamKind,
                url = primaryUrl,
                headers = item.primaryHeaders(),
                sourceApp = item.sourceApp ?: payload.sourceApp,
            )
            val saveDisplayPath = if (settings.defaultSaveFolderUri.isNullOrBlank()) {
                VdmStorage.defaultDisplayPathFor(category)
            } else {
                settings.defaultSaveFolderLabel
            }
            val id = UUID.randomUUID().toString()
            val workDir = File(context.filesDir, "transfers/$id").apply { mkdirs() }
            val tempPath = if (streamKind == StreamKind.DIRECT) {
                File(workDir, "payload.part").absolutePath
            } else {
                workDir.absolutePath
            }
            val secondaryAudioJson = if (!isAudioOnly && item.audioTracks.isNotEmpty()) {
                SnaptubeMediaContract.encodeAudioTracksJson(item.audioTracks)
            } else {
                "[]"
            }
            val entity = DownloadEntity(
                id = id,
                url = primaryUrl,
                fileName = finalFileName,
                displayTitle = baseTitle,
                saveFolderUri = settings.defaultSaveFolderUri,
                saveDisplayPath = saveDisplayPath,
                localTempPath = tempPath,
                mimeType = mimeType,
                streamKind = streamKind,
                containerFormat = desiredContainer,
                headersJson = HeaderJsonCodec.encode(item.primaryHeaders()),
                status = if (startImmediately) DownloadStatus.QUEUED else DownloadStatus.PAUSED,
                queueId = queueId,
                createdAtMs = now + idx,
                updatedAtMs = now + idx,
                sourceApp = item.sourceApp ?: payload.sourceApp,
                totalDurationMs = item.durationMs,
                ytDlpAudioOnlyExt = if (isAudioOnly) finalFileName.substringAfterLast('.', "m4a") else null,
                playlistId = playlistId,
                playlistIndex = item.index,
                mediaPayloadJson = item.rawItemJson,
                secondaryAudioJson = secondaryAudioJson,
                subtitlesJson = SnaptubeMediaContract.encodeSubtitlesJson(item.subtitles),
                subtitleMode = if (item.processing.subtitleMode == SnaptubeMediaContract.SubtitleMode.EMBEDDED) {
                    "embedded"
                } else {
                    SnaptubeMediaContract.DEFAULT_SUBTITLE_MODE
                },
                preserveTsOnFail = item.processing.preserveTsOnMp4Failure,
            )
            repository.dao.upsert(entity)
            created += entity
        }
        if (startImmediately) {
            created.forEach { startOrResume(it.id) }
        }
        return created
    }

    fun pausePlaylist(playlistId: String) {
        scope.launch {
            repository.dao.setPlaylistPaused(playlistId, true)
            repository.dao.getByPlaylist(playlistId)
                .filter { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.MUXING }
                .forEach { pause(it.id) }
        }
    }

    fun resumePlaylist(playlistId: String) {
        scope.launch {
            repository.dao.setPlaylistPaused(playlistId, false)
            repository.dao.getByPlaylist(playlistId)
                .filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.QUEUED }
                .forEach { startOrResume(it.id) }
        }
    }

    fun retryPlaylistFailed(playlistId: String) {
        scope.launch {
            repository.dao.setPlaylistPaused(playlistId, false)
            repository.dao.getByPlaylist(playlistId)
                .filter { it.status == DownloadStatus.FAILED }
                .forEach { startOrResume(it.id) }
        }
    }

    private suspend fun updatePlaylistProgress(playlistId: String?) {
        if (playlistId.isNullOrBlank()) return
        runCatching {
            val items = repository.dao.getByPlaylist(playlistId)
            val completed = items.count { it.status == DownloadStatus.COMPLETED }
            val failed = items.count { it.status == DownloadStatus.FAILED }
            repository.dao.updatePlaylistCounts(playlistId, completed, failed)
        }
    }

    private fun downloadExternalSubtitles(
        item: DownloadEntity,
        exportedUri: String,
        directDestDir: File?,
    ) {
        if (item.subtitlesJson.isBlank() || item.subtitlesJson == "[]") return
        val arr = runCatching { JSONArray(item.subtitlesJson) }.getOrNull() ?: return
        if (arr.length() == 0) return
        val parentDir = when {
            directDestDir != null -> directDestDir
            !exportedUri.startsWith("content://") -> File(exportedUri).parentFile
            else -> File(context.getExternalFilesDir(null) ?: context.filesDir, "VDM")
        } ?: return
        val subsDir = File(parentDir, "subtitles").apply { mkdirs() }
        val baseName = IntentCaptureParser.sanitizeFileName(item.fileName.substringBeforeLast('.')).ifBlank { "media" }
        val defaultHeaders = HeaderJsonCodec.decode(item.headersJson)
        val defaultUa = HttpHeaderClient.DEFAULT_USER_AGENT

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val url = SnaptubeMediaContract.validateHttpUrl(obj.optString("url")) ?: continue
            val lang = IntentCaptureParser.sanitizeFileName(obj.optString("language").ifBlank { "und" }).ifBlank { "und" }
            val fmt = obj.optString("format").trim().lowercase()
                .takeIf { it in setOf("srt", "vtt", "ass", "ssa") } ?: "srt"
            val subHeaders = linkedMapOf<String, String>().apply {
                putAll(defaultHeaders)
                obj.optJSONObject("headers")?.let { hObj ->
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()?.trim().orEmpty()
                        val v = hObj.optString(k).trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) put(k, v)
                    }
                }
            }
            val target = File(subsDir, "$baseName.$lang.$fmt")
            runCatching {
                val req = HttpHeaderClient.buildRequest(url = url, headers = subHeaders, defaultUserAgent = defaultUa)
                HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("Empty subtitle body")
                    FileOutputStream(target).use { out ->
                        body.byteStream().use { input -> input.copyTo(out) }
                    }
                }
                VdmLogger.info(context, "SUBTITLE", "Saved external subtitle ${target.name}")
            }.onFailure { err ->
                target.delete()
                VdmLogger.warn(context, "SUBTITLE", "Failed to download subtitle ($lang/$fmt): ${err.message}")
            }
        }
    }

    private fun downloadAdaptiveAudioTracks(
        item: DownloadEntity,
        workDir: File,
        defaultUa: String,
    ): Pair<List<File>, List<String?>> {
        if (item.secondaryAudioJson.isBlank() || item.secondaryAudioJson == "[]") {
            return emptyList<File>() to emptyList()
        }
        val arr = runCatching { JSONArray(item.secondaryAudioJson) }.getOrNull() ?: return emptyList<File>() to emptyList()
        val files = mutableListOf<File>()
        val langs = mutableListOf<String?>()
        val baseHeaders = HeaderJsonCodec.decode(item.headersJson)

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val url = SnaptubeMediaContract.validateHttpUrl(obj.optString("url")) ?: continue
            val lang = obj.optString("language").trim().takeIf { it.isNotEmpty() }
            val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
                .takeIf { it in setOf("m4a", "aac", "mp3", "opus", "ogg", "webm", "flac", "wav") }
                ?: "m4a"
            val trackFile = File(workDir, "audio_track_$i.$ext")
            val headers = linkedMapOf<String, String>().apply {
                putAll(baseHeaders)
                obj.optJSONObject("headers")?.let { hObj ->
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()?.trim().orEmpty()
                        val v = hObj.optString(k).trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) put(k, v)
                    }
                }
            }
            val req = HttpHeaderClient.buildRequest(url = url, headers = headers, defaultUserAgent = defaultUa)
            HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                if (resp.code == 103) {
                    VdmLogger.info(context, "HTTP", "HTTP 103 Early Hints received for audio track ${i + 1}; continuing")
                    return@use
                }
                if (!HttpHeaderClient.isAcceptableHttpStatus(resp.code, allowPartial = true)) {
                    throw HttpStatusException(resp.code, "Audio track ${i + 1} download failed: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IOException("Audio track ${i + 1} returned empty body")
                FileOutputStream(trackFile).use { out ->
                    body.byteStream().use { input -> input.copyTo(out) }
                }
            }
            files += trackFile
            langs += lang
        }
        return files to langs
    }

    fun convertCompletedMedia(downloadId: String, targetFormat: MediaConvertFormat) {
        scope.launch {
            val item = repository.dao.getById(downloadId) ?: return@launch
            val sourceRef = item.outputUri ?: item.partialFilePath ?: return@launch
            val tempDir = File(context.filesDir, "convert_tmp/${UUID.randomUUID()}").apply { mkdirs() }
            var copiedInput: File? = null
            try {
                repository.dao.updateConversionStage(item.id, "CONVERTING_${targetFormat.label}")
                VdmEventBus.pendingNotice.value = context.getString(R.string.conversion_converting_to, targetFormat.label)

                val inputFile = if (sourceRef.startsWith("content://")) {
                    val srcExt = item.fileName.substringAfterLast('.', "mp4").ifBlank { "mp4" }
                    val localCopy = File(tempDir, "source.$srcExt")
                    context.contentResolver.openInputStream(android.net.Uri.parse(sourceRef))?.use { input ->
                        FileOutputStream(localCopy).use { out -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Cannot open source media URI")
                    copiedInput = localCopy
                    localCopy
                } else {
                    File(sourceRef).also {
                        check(it.exists() && it.length() > 0L) { "Source media file missing: ${it.name}" }
                    }
                }

                val baseTitle = item.fileName.substringBeforeLast('.').ifBlank { item.displayTitle.ifBlank { "media" } }
                val targetFileName = "$baseTitle.${targetFormat.extension}"
                val targetCategory = if (targetFormat == MediaConvertFormat.MP3) {
                    DownloadCategory.MUSIC
                } else {
                    VdmStorage.categorize(
                        fileName = targetFileName,
                        mimeType = targetFormat.mimeType,
                        streamKind = item.streamKind,
                        url = item.url,
                        headers = HeaderJsonCodec.decode(item.headersJson),
                        sourceApp = item.sourceApp,
                    )
                }

                val convertedTemp = File(tempDir, targetFileName)
                MediaMuxerHelper.convertMediaFile(
                    context = context,
                    inputFile = inputFile,
                    outputFile = convertedTemp,
                    targetFormat = targetFormat,
                ).getOrThrow()

                val exportedUri = MediaMuxerHelper.exportToDestination(
                    context = context,
                    sourceFile = convertedTemp,
                    fileName = targetFileName,
                    mimeType = targetFormat.mimeType,
                    saveFolderUri = item.saveFolderUri,
                    category = targetCategory,
                ).getOrThrow()

                val finalSize = if (File(exportedUri).exists()) File(exportedUri).length() else convertedTemp.length()
                val newId = UUID.randomUUID().toString()
                val convertedEntity = DownloadEntity(
                    id = newId,
                    url = item.url,
                    fileName = File(exportedUri).takeIf { !exportedUri.startsWith("content://") }?.name ?: targetFileName,
                    displayTitle = baseTitle,
                    saveFolderUri = item.saveFolderUri,
                    saveDisplayPath = item.saveFolderUri?.let { item.saveDisplayPath } ?: VdmStorage.defaultDisplayPathFor(targetCategory),
                    outputUri = exportedUri,
                    localTempPath = exportedUri,
                    mimeType = targetFormat.mimeType,
                    streamKind = StreamKind.DIRECT,
                    containerFormat = if (targetFormat == MediaConvertFormat.MKV) ContainerFormat.MKV else ContainerFormat.MP4,
                    headersJson = item.headersJson,
                    status = DownloadStatus.COMPLETED,
                    bytesDownloaded = finalSize,
                    totalBytes = finalSize,
                    sourceApp = item.sourceApp,
                    conversionStage = "COMPLETED_${targetFormat.label}",
                )
                repository.dao.upsert(convertedEntity)
                repository.dao.updateConversionStage(item.id, null)
                VdmEventBus.pendingNotice.value = context.getString(R.string.conversion_format_done, targetFormat.label, convertedEntity.fileName)
            } catch (t: Throwable) {
                val reason = t.localizedMessage ?: t.message ?: t.javaClass.simpleName
                VdmLogger.error(context, "FFMPEG", "Convert media failed for ${item.fileName} -> ${targetFormat.label}", t)
                repository.dao.updateConversionStage(item.id, null)
                VdmEventBus.pendingNotice.value = context.getString(R.string.conversion_format_failed, targetFormat.label, reason.lineSequence().firstOrNull().orEmpty())
            } finally {
                runCatching { copiedInput?.delete() }
                runCatching { tempDir.deleteRecursively() }
            }
        }
    }

    fun pause(downloadId: String) {
        scope.launch {
            ytDlpManager.cancelProcess(downloadId)
            activeJobs.remove(downloadId)?.cancel()
            clearLiveMetrics(downloadId)
            GrowSignalRegistry.notifyStopped(downloadId)
            val item = repository.dao.getById(downloadId)
            if (item != null && item.status != DownloadStatus.COMPLETED) {
                repository.dao.updateStatus(downloadId, DownloadStatus.PAUSED, null)
                VdmLogger.info(context, "PAUSE", "Paused ${item.fileName}")
            }
            syncTransferNotificationState()
        }
    }

    suspend fun updateLinkAndResume(
        downloadId: String,
        newUrl: String,
        newHeaders: Map<String, String>,
    ) {
        ytDlpManager.cancelProcess(downloadId)
        activeJobs.remove(downloadId)?.cancel()
        clearLiveMetrics(downloadId)
        val item = repository.dao.getById(downloadId) ?: return
        val mergedHeaders = HeaderJsonCodec.decode(item.headersJson).toMutableMap().apply {
            putAll(newHeaders)
        }
        if (item.streamKind == StreamKind.HLS_M3U8) {
            hlsRefreshPendingIds.add(downloadId)
        }
        repository.dao.updateSourceUrlAndHeaders(
            id = downloadId,
            url = newUrl,
            headersJson = HeaderJsonCodec.encode(mergedHeaders),
        )
        VdmLogger.info(context, "REFRESH", "Updated link for ${item.fileName}; resuming without losing partial progress")
        startOrResume(downloadId)
    }

    fun pauseAll() {
        scope.launch {
            activeJobs.keys.toList().forEach { id ->
                ytDlpManager.cancelProcess(id)
                activeJobs.remove(id)?.cancel()
                clearLiveMetrics(id)
                GrowSignalRegistry.notifyStopped(id)
            }
            repository.dao.pauseAllActive()
            VdmLogger.info(context, "PAUSE", "Paused all active downloads")
            syncTransferNotificationState()
        }
    }

    fun resumeAll() {
        scope.launch {
            val all = repository.dao.getActiveOrQueued()
            all.forEach { startOrResume(it.id) }
        }
    }

    fun toggleTorrentSequential(downloadId: String, enabled: Boolean) {
        scope.launch {
            repository.dao.updateTorrentSequential(downloadId, enabled)
            TorrentEngineManager.setSequentialMode(downloadId, enabled)
        }
    }

    fun delete(downloadId: String) {
        scope.launch {
            ytDlpManager.cancelProcess(downloadId)
            activeJobs.remove(downloadId)?.cancel()
            clearLiveMetrics(downloadId)
            GrowSignalRegistry.clear(downloadId)
            repository.deleteDownloadAndCleanup(downloadId)
            syncTransferNotificationState()
        }
    }

    fun renameAndSwitchContainer(downloadId: String, newBaseOrName: String, container: ContainerFormat) {
        scope.launch {
            val item = repository.dao.getById(downloadId) ?: return@launch
            val finalName = IntentCaptureParser.buildFinalFileName(
                baseOrRawTitle = newBaseOrName,
                url = item.url,
                streamKind = item.streamKind,
                container = container,
                hasExplicitTitle = true,
            )
            repository.dao.renameAndSetContainer(downloadId, finalName, container)
        }
    }

    suspend fun dispatchNextQueued() {
        if (AppOperatingModeManager.isMovieFocusActive) return
        val settings = settingsStore.snapshot()
        val runningCount = activeJobs.count { it.value.isActive }
        val slots = (settings.maxConcurrentDownloads - runningCount).coerceAtLeast(0)
        if (slots <= 0) return

        val queued = repository.dao.getActiveOrQueued()
            .filter { it.status == DownloadStatus.QUEUED && activeJobs[it.id]?.isActive != true }
            .take(slots)
        queued.forEach { startOrResume(it.id) }
    }

    fun startQueue(queueId: String) {
        scope.launch {
            val q = repository.dao.getQueue(queueId) ?: return@launch
            repository.dao.upsertQueue(q.copy(isActive = true))
            val items = repository.dao.observeByQueue(queueId).first()
                .filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
            if (items.isNotEmpty()) {
                items.forEach { item ->
                    if (item.status != DownloadStatus.QUEUED) {
                        repository.dao.updateStatus(item.id, DownloadStatus.QUEUED, null)
                    }
                }
                items.take(q.maxConcurrent).forEach { startOrResume(it.id) }
                return@launch
            }
            Alarms.dueEnd(context)
        }
    }

    fun stopQueue(queueId: String) {
        scope.launch {
            val q = repository.dao.getQueue(queueId)
            if (q != null) {
                repository.dao.upsertQueue(q.copy(isActive = false))
            }
            val running = repository.dao.getCurrentlyRunning().filter { it.queueId == queueId }
            running.forEach { pause(it.id) }
        }
    }

    private suspend fun runDownloadTask(downloadId: String) {
        var currentFileName = ""
        try {
            val initialItem = repository.dao.getById(downloadId) ?: return
            currentFileName = initialItem.fileName
            var errorCount = initialItem.retryCount

            while (true) {
                coroutineContextOrCheckCancelled()
                val item = repository.dao.getById(downloadId) ?: return
                currentFileName = item.fileName
                val settings = settingsStore.snapshot()
                VdmLogger.redactTokens = settings.redactLogs

                if (settings.wifiOnly && !isOnUnmeteredWifi()) {
                    val wifiMsg = context.getString(R.string.waiting_wifi_error)
                    repository.dao.updateStatus(downloadId, DownloadStatus.PAUSED, wifiMsg)
                    VdmLogger.warn(context, "NET", "Paused ${item.fileName}: $wifiMsg")
                    syncTransferNotificationState()
                    return
                }

                // Enforce concurrency cap
                val runningNow = activeJobs.count { it.key != downloadId && it.value.isActive }
                if (runningNow >= settings.maxConcurrentDownloads) {
                    repository.dao.updateStatus(downloadId, DownloadStatus.QUEUED, null)
                    return
                }

                VdmStorage.ensureVdmFoldersExist(context)
                repository.dao.updateStatus(downloadId, DownloadStatus.RUNNING, null)
                runCatching { Transfers.ensureRunning(context) }
                syncTransferNotificationState()

                val headers = HeaderJsonCodec.decode(item.headersJson)
                VdmLogger.info(
                    context,
                    "START",
                    "Starting ${item.fileName} (${item.streamKind}) url=${item.url} threads=${settings.threadsPerDownload} mode=${settings.multiThreadingMode}",
                )

                try {
                    when (item.streamKind) {
                        StreamKind.DIRECT -> executeDirectMultiThread(item, headers, settings)
                        StreamKind.HLS_M3U8 -> {
                            val existingPartial = item.partialFilePath?.let { File(it) }
                            if (item.segmentsTotal > 0 &&
                                item.segmentsDone >= item.segmentsTotal &&
                                existingPartial != null &&
                                existingPartial.exists() &&
                                existingPartial.length() > 0L
                            ) {
                                val workDir = File(item.localTempPath).let {
                                    if (it.isDirectory) it else it.parentFile ?: File(context.filesDir, "transfers/${item.id}")
                                }
                                val category = VdmStorage.categorize(
                                    fileName = item.fileName,
                                    mimeType = item.containerFormat.mimeType,
                                    streamKind = item.streamKind,
                                    url = item.url,
                                    headers = headers,
                                    sourceApp = item.sourceApp,
                                )
                                val canDirectWrite = item.saveFolderUri.isNullOrBlank() &&
                                    VdmStorage.canDirectWritePublicDownloads(context) &&
                                    VdmStorage.ensureVdmFoldersExist(context)
                                val directDestDir = if (canDirectWrite) VdmStorage.publicCategoryDir(category).apply { mkdirs() } else null
                                remuxAndFinalizeHls(
                                    initial = item,
                                    progressiveFile = existingPartial,
                                    hlsIndexFile = File("${existingPartial.absolutePath}.hlsindex"),
                                    workDir = workDir,
                                    directDestDir = directDestDir,
                                    category = category,
                                )
                            } else {
                                executeHlsM3u8(item, headers, settings)
                            }
                        }
                        StreamKind.YTDLP -> executeYtDlp(item, headers, settings)
                        StreamKind.TORRENT_MAGNET -> TorrentEngineManager.executeTorrentDownload(
                            context = context,
                            initial = item,
                            repository = repository,
                            publishLiveMetrics = ::publishLiveMetrics,
                            syncNotification = ::syncTransferNotificationState,
                        )
                    }
                    VdmLogger.info(context, "DONE", "Completed ${item.fileName}")
                    return
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (err: Throwable) {
                    val reason = err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: err.message?.takeIf { it.isNotBlank() }
                        ?: err.javaClass.simpleName
                    VdmLogger.error(context, "RETRY", "Error on ${item.fileName}: $reason", err)

                    val retryable = shouldAutoRetry(err)
                    val maxRetries = settings.maxErrors.coerceIn(1, MAX_AUTO_RETRIES)
                    if (settings.autoResumeAfterError && retryable && errorCount < maxRetries) {
                        errorCount++
                        repository.dao.updateRuntimeMetrics(downloadId, activeThreads = 0, retryCount = errorCount)
                        val waitSec = computeRetryBackoffSec(settings.pauseAfterErrorSec, errorCount)
                        repository.dao.updateStatus(
                            downloadId,
                            DownloadStatus.RUNNING,
                            context.getString(R.string.msg_retrying_download, errorCount, maxRetries, waitSec),
                        )
                        syncTransferNotificationState()
                        delay(waitSec * 1000L)
                        continue
                    } else {
                        errorCount++
                        runCatching {
                            repository.dao.updateRuntimeMetrics(downloadId, activeThreads = 0, retryCount = errorCount)
                        }
                        throw err
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            val reason = err.localizedMessage?.takeIf { it.isNotBlank() }
                ?: err.message?.takeIf { it.isNotBlank() }
                ?: err.javaClass.simpleName
            VdmLogger.error(context, "FAILED", "Download failed ($currentFileName): $reason", err)
            runCatching {
                repository.dao.updateStatus(downloadId, DownloadStatus.FAILED, reason)
                updatePlaylistProgress(repository.dao.getById(downloadId)?.playlistId)
            }
            VdmEventBus.pendingNotice.value = context.getString(R.string.msg_download_failed_reason, reason)
            if (currentFileName.isNotEmpty()) {
                runCatching {
                    Transfers.postCompletion(context, currentFileName, success = false, message = reason)
                }
            }
        } finally {
            clearLiveMetrics(downloadId)
            runCatching { syncTransferNotificationState() }
        }
    }

    private fun shouldAutoRetry(err: Throwable): Boolean {
        if (err is HttpStatusException) {
            return err.code == 408 || err.code == 429 || err.code >= 500
        }
        return err is IOException
    }

    private suspend fun executeDirectMultiThread(
        initial: DownloadEntity,
        headers: Map<String, String>,
        settings: VdmSettings,
    ) {
        val partFile = File(initial.localTempPath).apply { parentFile?.mkdirs() }
        val defaultUa = settings.resolvedUserAgent()
        val speedLimiter = SpeedLimiter(settings.speedLimitKbps)
        var effectiveUrl = initial.url

        // Probe server headers for length, Content-Type, and Accept-Ranges support
        var probe = probeDirectTarget(effectiveUrl, headers, defaultUa)
        VdmLogger.info(
            context,
            "HTTP",
            "Probe ${initial.fileName}: code=${probe.statusCode}, len=${probe.totalBytes}, ranges=${probe.acceptRanges}, type=${probe.contentType}",
        )

        val shouldGuardHtml = HtmlMediaLinkExtractor.shouldRejectHtmlPayload(initial.fileName)
        if (shouldGuardHtml && HtmlMediaLinkExtractor.isHtmlContentType(probe.contentType)) {
            val html = fetchHtmlSnippet(effectiveUrl, headers, defaultUa)
            val extracted = HtmlMediaLinkExtractor.extractDirectMedia(html, effectiveUrl)
                ?: throw IllegalStateException(context.getString(R.string.err_html_page_not_media))
            VdmLogger.info(context, "HTML_MEDIA", "Resolved webpage ${initial.url} -> ${extracted.url} (hls=${extracted.isHls})")
            if (extracted.isHls) {
                executeHlsM3u8(initial.copy(url = extracted.url, streamKind = StreamKind.HLS_M3U8), headers, settings)
                return
            }
            effectiveUrl = extracted.url
            probe = probeDirectTarget(effectiveUrl, headers, defaultUa)
            if (HtmlMediaLinkExtractor.isHtmlContentType(probe.contentType)) {
                throw IllegalStateException(context.getString(R.string.err_html_page_not_media))
            }
        }

        repository.dao.updateRangeMetadata(
            id = initial.id,
            acceptRanges = probe.acceptRanges,
            etag = probe.etag,
            lastModified = probe.lastModified,
            totalBytes = probe.totalBytes,
        )

        val totalBytes = probe.totalBytes
        val minChunkBytes = settings.minThreadSizeKb * 1024L
        val targetThreads = when {
            !probe.acceptRanges || totalBytes <= 0L || settings.threadsPerDownload <= 1 -> 1
            settings.multiThreadingMode == "fixed" -> {
                if (totalBytes < minChunkBytes) 1 else settings.threadsPerDownload
            }
            else -> {
                val maxBySize = (totalBytes / minChunkBytes).toInt().coerceAtLeast(1)
                minOf(settings.threadsPerDownload, maxBySize)
            }
        }

        repository.dao.updateRuntimeMetrics(initial.id, activeThreads = targetThreads, retryCount = initial.retryCount)
        try {
            if (targetThreads <= 1) {
                try {
                    executeDirectSingleStream(initial, effectiveUrl, partFile, headers, defaultUa, probe, settings, speedLimiter)
                } catch (resolved: ResolvedHtmlMediaException) {
                    val media = resolved.media
                    VdmLogger.info(context, "HTML_MEDIA", "Resolved GET HTML -> ${media.url} (hls=${media.isHls})")
                    if (media.isHls) {
                        executeHlsM3u8(initial.copy(url = media.url, streamKind = StreamKind.HLS_M3U8), headers, settings)
                        return
                    }
                    val reProbe = probeDirectTarget(media.url, headers, defaultUa)
                    if (HtmlMediaLinkExtractor.isHtmlContentType(reProbe.contentType)) {
                        throw IllegalStateException(context.getString(R.string.err_html_page_not_media))
                    }
                    executeDirectSingleStream(initial, media.url, partFile, headers, defaultUa, reProbe, settings, speedLimiter)
                }
            } else {
                executeDirectChunked(initial, effectiveUrl, partFile, headers, defaultUa, probe, targetThreads, settings, speedLimiter)
            }
        } finally {
            runCatching {
                repository.dao.updateRuntimeMetrics(initial.id, activeThreads = 0, retryCount = repository.dao.getById(initial.id)?.retryCount ?: initial.retryCount)
            }
        }

        var sourceToExport = partFile
        var tempMuxedFile: File? = null
        val workDir = partFile.parentFile ?: File(context.filesDir, "transfers/${initial.id}").apply { mkdirs() }
        val adaptiveTracks = if (initial.secondaryAudioJson.isNotBlank() && initial.secondaryAudioJson != "[]") {
            repository.dao.updateConversionStage(initial.id, "CONVERTING")
            repository.dao.updateStatus(initial.id, DownloadStatus.MUXING, null)
            syncTransferNotificationState()
            downloadAdaptiveAudioTracks(initial, workDir, defaultUa)
        } else {
            emptyList<File>() to emptyList()
        }
        if (adaptiveTracks.first.isNotEmpty()) {
            val muxedOut = File(workDir, "adaptive_${initial.fileName}")
            val muxRes = MediaMuxerHelper.remuxAdaptiveStreams(
                context = context,
                videoFile = partFile,
                audioFiles = adaptiveTracks.first,
                outputFile = muxedOut,
                container = initial.containerFormat,
                audioLanguages = adaptiveTracks.second,
            )
            if (muxRes.isFailure) {
                MediaMuxerHelper.lastDiagnosticLogPath?.let { logPath ->
                    repository.dao.updateDiagnosticLogPath(initial.id, logPath)
                }
                repository.dao.updateConversionStage(initial.id, null)
                muxRes.getOrThrow()
            }
            tempMuxedFile = muxedOut
            sourceToExport = muxedOut
        }

        val mime = initial.mimeType ?: initial.containerFormat.mimeType
        val category = VdmStorage.categorize(
            fileName = initial.fileName,
            mimeType = mime,
            streamKind = initial.streamKind,
            url = effectiveUrl,
            headers = headers,
            sourceApp = initial.sourceApp,
        )
        val exportedUri = MediaMuxerHelper.exportToDestination(
            context = context,
            sourceFile = sourceToExport,
            fileName = initial.fileName,
            mimeType = mime,
            saveFolderUri = initial.saveFolderUri,
            category = category,
        ).getOrThrow()

        downloadExternalSubtitles(initial, exportedUri, if (exportedUri.startsWith("content://")) null else File(exportedUri).parentFile)

        val finalSize = if (File(exportedUri).exists()) File(exportedUri).length() else sourceToExport.length()
        if (tempMuxedFile != null) {
            repository.dao.updateConversionStage(initial.id, "COMPLETED")
            adaptiveTracks.first.forEach { runCatching { it.delete() } }
            if (tempMuxedFile.exists() && exportedUri != tempMuxedFile.absolutePath) {
                tempMuxedFile.delete()
            }
        }
        repository.dao.markCompleted(initial.id, exportedUri, finalSize)
        if (partFile.exists() && exportedUri != partFile.absolutePath) {
            partFile.delete()
        }
        File("${partFile.absolutePath}.chunks.json").delete()
        updatePlaylistProgress(initial.playlistId)
        Transfers.postCompletion(context, initial.fileName, success = true)
    }

    private data class ProbeResult(
        val statusCode: Int,
        val totalBytes: Long,
        val acceptRanges: Boolean,
        val etag: String?,
        val lastModified: String?,
        val contentType: String? = null,
    )

    private fun fetchHtmlSnippet(
        url: String,
        headers: Map<String, String>,
        defaultUa: String,
    ): String {
        val req = HttpHeaderClient.buildRequest(url, headers, defaultUserAgent = defaultUa)
        HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
            if (!HttpHeaderClient.isAcceptableHttpStatus(resp.code, allowPartial = false)) {
                throw HttpStatusException(resp.code, resp.message)
            }
            val stream = resp.body?.byteStream() ?: return ""
            val maxBytes = 512 * 1024
            val buffer = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < maxBytes) {
                val read = stream.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                if (read == -1) break
                out.write(buffer, 0, read)
                total += read
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun probeDirectTarget(
        url: String,
        headers: Map<String, String>,
        defaultUa: String,
    ): ProbeResult {
        val headReq = HttpHeaderClient.buildRequest(
            url = url,
            headers = headers,
            defaultUserAgent = defaultUa,
        ).newBuilder().head().build()

        runCatching {
            HttpHeaderClient.okHttp.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val ranges = resp.header("Accept-Ranges").equals("bytes", ignoreCase = true)
                    return ProbeResult(
                        statusCode = resp.code,
                        totalBytes = len,
                        acceptRanges = ranges,
                        etag = resp.header("ETag"),
                        lastModified = resp.header("Last-Modified"),
                        contentType = resp.header("Content-Type"),
                    )
                }
            }
        }

        val rangeProbeReq = HttpHeaderClient.buildRequest(
            url = url,
            headers = headers,
            rangeStart = 0L,
            rangeEnd = 0L,
            defaultUserAgent = defaultUa,
        )
        HttpHeaderClient.okHttp.newCall(rangeProbeReq).execute().use { resp ->
            if (!HttpHeaderClient.isAcceptableHttpStatus(resp.code, allowPartial = true)) {
                throw HttpStatusException(resp.code, resp.message)
            }
            val is206 = resp.code == 206
            val contentRangeTotal = resp.header("Content-Range")?.substringAfter('/', "")?.toLongOrNull()
            val len = contentRangeTotal ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L
            val ranges = is206 || resp.header("Accept-Ranges").equals("bytes", ignoreCase = true)
            return ProbeResult(
                statusCode = resp.code,
                totalBytes = len,
                acceptRanges = ranges,
                etag = resp.header("ETag"),
                lastModified = resp.header("Last-Modified"),
                contentType = resp.header("Content-Type"),
            )
        }
    }

    private suspend fun executeDirectSingleStream(
        initial: DownloadEntity,
        targetUrl: String,
        partFile: File,
        headers: Map<String, String>,
        defaultUa: String,
        probe: ProbeResult,
        settings: VdmSettings,
        speedLimiter: SpeedLimiter,
    ) {
        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        if (probe.totalBytes > 0L && existingBytes == probe.totalBytes) {
            return
        }
        val ifRange = initial.etag ?: probe.etag ?: initial.lastModified ?: probe.lastModified
        val request = HttpHeaderClient.buildRequest(
            url = targetUrl,
            headers = headers,
            rangeStart = if (existingBytes > 0L && probe.acceptRanges) existingBytes else null,
            ifRange = if (existingBytes > 0L && probe.acceptRanges) ifRange else null,
            defaultUserAgent = defaultUa,
        )

        HttpHeaderClient.okHttp.newCall(request).execute().use { response ->
            if (!HttpHeaderClient.isAcceptableHttpStatus(response.code, allowPartial = true)) {
                throw HttpStatusException(response.code, response.message)
            }
            val respContentType = response.header("Content-Type")
            if (HtmlMediaLinkExtractor.shouldRejectHtmlPayload(initial.fileName) &&
                HtmlMediaLinkExtractor.isHtmlContentType(respContentType)
            ) {
                val htmlBytes = ByteArray(256 * 1024)
                val out = java.io.ByteArrayOutputStream()
                response.body?.byteStream()?.use { stream ->
                    var total = 0
                    val chunk = ByteArray(8192)
                    while (total < htmlBytes.size) {
                        val r = stream.read(chunk, 0, minOf(chunk.size, htmlBytes.size - total))
                        if (r == -1) break
                        out.write(chunk, 0, r)
                        total += r
                    }
                }
                val html = out.toString(Charsets.UTF_8.name())
                val extracted = HtmlMediaLinkExtractor.extractDirectMedia(html, targetUrl)
                if (extracted != null) {
                    throw ResolvedHtmlMediaException(extracted)
                }
                throw IllegalStateException(context.getString(R.string.err_html_page_not_media))
            }
            val isPartial = response.code == 206
            val appendMode = isPartial && existingBytes > 0L
            if (!appendMode) {
                existingBytes = 0L
                if (settings.preallocateFile && probe.totalBytes > 0L) {
                    RandomAccessFile(partFile, "rw").use { it.setLength(probe.totalBytes) }
                }
            }

            val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
            val contentRangeTotal = response.header("Content-Range")?.substringAfter('/', "")?.toLongOrNull()
            val totalBytes = when {
                contentRangeTotal != null -> contentRangeTotal
                isPartial && contentLength > 0L -> existingBytes + contentLength
                contentLength > 0L -> contentLength
                else -> probe.totalBytes
            }

            val body = response.body ?: throw IllegalStateException("Empty HTTP response body")
            val buffer = ByteArray(64 * 1024)
            var downloaded = existingBytes
            var windowBytes = 0L
            var windowStartMs = System.currentTimeMillis()
            var lastUiEmitMs = windowStartMs
            var lastDbUpdateMs = windowStartMs
            var speedBps = 0L

            body.byteStream().use { input ->
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.seek(existingBytes)
                    while (true) {
                        coroutineContextOrCheckCancelled()
                        val read = input.read(buffer)
                        if (read == -1) break
                        speedLimiter.consume(read)
                        raf.write(buffer, 0, read)
                        downloaded += read
                        windowBytes += read
                        GrowSignalRegistry.notifyBytesAppended(initial.id, downloaded)

                        val now = System.currentTimeMillis()
                        val elapsedMs = now - windowStartMs
                        if (elapsedMs >= 450L) {
                            speedBps = (windowBytes * 1000L) / elapsedMs.coerceAtLeast(1L)
                            windowBytes = 0L
                            windowStartMs = now
                        }
                        val eta = if (totalBytes > downloaded && speedBps > 0L) {
                            (totalBytes - downloaded) / speedBps
                        } else -1L

                        if (now - lastUiEmitMs >= LIVE_METRICS_THROTTLE_MS) {
                            publishLiveMetrics(
                                LiveTransferMetrics(
                                    downloadId = initial.id,
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes,
                                    speedBytesPerSec = speedBps,
                                    etaSeconds = eta,
                                    activeThreads = 1,
                                ),
                            )
                            lastUiEmitMs = now
                        }

                        if (now - lastDbUpdateMs >= 1500L) {
                            repository.dao.updateProgress(
                                id = initial.id,
                                bytes = downloaded,
                                total = totalBytes,
                                speed = speedBps,
                                eta = eta,
                                segDone = 0,
                                segTotal = 0,
                                now = now,
                            )
                            syncTransferNotificationState()
                            lastDbUpdateMs = now
                        }
                    }
                    if (!settings.preallocateFile && partFile.length() > downloaded) {
                        raf.setLength(downloaded)
                    }
                    GrowSignalRegistry.notifyFinalized(initial.id, downloaded)
                    repository.dao.updateProgress(
                        id = initial.id,
                        bytes = downloaded,
                        total = totalBytes,
                        speed = speedBps,
                        eta = 0L,
                        segDone = 0,
                        segTotal = 0,
                    )
                }
            }
        }
    }

    private suspend fun executeDirectChunked(
        initial: DownloadEntity,
        targetUrl: String,
        partFile: File,
        headers: Map<String, String>,
        defaultUa: String,
        probe: ProbeResult,
        threadCount: Int,
        settings: VdmSettings,
        speedLimiter: SpeedLimiter,
    ) {
        val totalBytes = probe.totalBytes
        val chunksFile = File("${partFile.absolutePath}.chunks.json")
        val chunks = loadOrCreateChunks(chunksFile, partFile, totalBytes, threadCount)
        if (settings.preallocateFile && (!partFile.exists() || partFile.length() < totalBytes)) {
            RandomAccessFile(partFile, "rw").use { it.setLength(totalBytes) }
        }

        VdmLogger.info(
            context,
            "THREADS",
            "${initial.fileName}: using ${chunks.size} concurrent HTTP Range threads (${HttpHeaderClient.formatBytes(totalBytes)})",
        )

        val totalDone = AtomicLong(chunks.sumOf { (it.current - it.start).coerceAtLeast(0L) })
        val windowBytes = AtomicLong(0L)
        val startWindowMs = AtomicLong(System.currentTimeMillis())
        val lastUiEmitMs = AtomicLong(System.currentTimeMillis())
        val lastDbPushMs = AtomicLong(System.currentTimeMillis())
        val currentSpeed = AtomicLong(0L)
        val persistLock = Any()

        try {
            coroutineScope {
                chunks.filterNot { it.isComplete() }.map { chunk ->
                    async(Dispatchers.IO) {
                        val buffer = ByteArray(64 * 1024)
                        val req = HttpHeaderClient.buildRequest(
                            url = targetUrl,
                            headers = headers,
                            rangeStart = chunk.current,
                            rangeEnd = chunk.end,
                            ifRange = probe.etag ?: probe.lastModified,
                            defaultUserAgent = defaultUa,
                        )
                        HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                            if (resp.code != 206 && resp.code != 103 && !(chunk.current == 0L && resp.isSuccessful)) {
                                throw HttpStatusException(resp.code, resp.message)
                            }
                            val body = resp.body ?: throw IllegalStateException("Empty body on thread ${chunk.index}")
                            body.byteStream().use { input ->
                                RandomAccessFile(partFile, "rw").use { raf ->
                                    while (chunk.current <= chunk.end) {
                                        coroutineContextOrCheckCancelled()
                                        val remaining = (chunk.end - chunk.current + 1L).coerceAtMost(buffer.size.toLong()).toInt()
                                        val read = input.read(buffer, 0, remaining)
                                        if (read == -1) break
                                        speedLimiter.consume(read)
                                        synchronized(raf) {
                                            raf.seek(chunk.current)
                                            raf.write(buffer, 0, read)
                                        }
                                        chunk.current += read
                                        val doneNow = totalDone.addAndGet(read.toLong())
                                        val wBytes = windowBytes.addAndGet(read.toLong())
                                        GrowSignalRegistry.notifyBytesAppended(initial.id, doneNow)

                                        val now = System.currentTimeMillis()
                                        val prevWindow = startWindowMs.get()
                                        val elapsed = now - prevWindow
                                        if (elapsed >= 450L && startWindowMs.compareAndSet(prevWindow, now)) {
                                            currentSpeed.set((wBytes * 1000L) / elapsed.coerceAtLeast(1L))
                                            windowBytes.set(0L)
                                        }

                                        val spd = currentSpeed.get()
                                        val eta = if (totalBytes > doneNow && spd > 0L) {
                                            (totalBytes - doneNow) / spd
                                        } else -1L

                                        val prevUi = lastUiEmitMs.get()
                                        if (now - prevUi >= LIVE_METRICS_THROTTLE_MS && lastUiEmitMs.compareAndSet(prevUi, now)) {
                                            publishLiveMetrics(
                                                LiveTransferMetrics(
                                                    downloadId = initial.id,
                                                    bytesDownloaded = doneNow,
                                                    totalBytes = totalBytes,
                                                    speedBytesPerSec = spd,
                                                    etaSeconds = eta,
                                                    activeThreads = chunks.size,
                                                ),
                                            )
                                        }

                                        val prevPush = lastDbPushMs.get()
                                        if (now - prevPush >= 1500L && lastDbPushMs.compareAndSet(prevPush, now)) {
                                            synchronized(persistLock) {
                                                saveChunks(chunksFile, totalBytes, chunks)
                                            }
                                            repository.dao.updateProgress(
                                                id = initial.id,
                                                bytes = doneNow,
                                                total = totalBytes,
                                                speed = spd,
                                                eta = eta,
                                                segDone = 0,
                                                segTotal = 0,
                                                now = now,
                                            )
                                            syncTransferNotificationState()
                                        }
                                    }
                                }
                            }
                        }
                        if (!chunk.isComplete()) {
                            throw IOException("Thread ${chunk.index} ended prematurely at ${chunk.current}/${chunk.end}")
                        }
                    }
                }.awaitAll()
            }
        } finally {
            synchronized(persistLock) {
                runCatching { saveChunks(chunksFile, totalBytes, chunks) }
            }
            if (chunks.all { it.isComplete() }) {
                GrowSignalRegistry.notifyFinalized(initial.id, totalDone.get())
            } else {
                GrowSignalRegistry.notifyStopped(initial.id)
            }
        }
    }

    private fun loadOrCreateChunks(
        chunksFile: File,
        partFile: File,
        totalBytes: Long,
        threadCount: Int,
    ): List<DownloadChunk> {
        if (chunksFile.exists() && partFile.exists()) {
            val loaded = runCatching {
                val root = JSONObject(chunksFile.readText(Charsets.UTF_8))
                if (root.optLong("totalBytes", -1L) == totalBytes) {
                    val arr = root.getJSONArray("chunks")
                    List(arr.length()) { idx ->
                        val o = arr.getJSONObject(idx)
                        val s = o.getLong("start")
                        val e = o.getLong("end")
                        val c = o.getLong("current").coerceIn(s, e + 1L)
                        DownloadChunk(idx, s, e, c)
                    }
                } else null
            }.getOrNull()
            if (!loaded.isNullOrEmpty()) return loaded
        }

        val count = threadCount.coerceIn(1, 16)
        val baseSize = totalBytes / count
        var cursor = 0L
        val chunks = List(count) { idx ->
            val end = if (idx == count - 1) totalBytes - 1L else (cursor + baseSize - 1L)
            val chunk = DownloadChunk(index = idx, start = cursor, end = end, current = cursor)
            cursor = end + 1L
            chunk
        }
        saveChunks(chunksFile, totalBytes, chunks)
        return chunks
    }

    private fun saveChunks(chunksFile: File, totalBytes: Long, chunks: List<DownloadChunk>) {
        val arr = JSONArray()
        chunks.forEach { c ->
            arr.put(
                JSONObject()
                    .put("start", c.start)
                    .put("end", c.end)
                    .put("current", c.current),
            )
        }
        val root = JSONObject()
            .put("totalBytes", totalBytes)
            .put("chunks", arr)
        chunksFile.writeText(root.toString(), Charsets.UTF_8)
    }

    private suspend fun executeHlsM3u8(
        initial: DownloadEntity,
        headers: Map<String, String>,
        settings: VdmSettings,
    ) {
        val workDir = File(initial.localTempPath).apply { mkdirs() }
        val defaultUa = settings.resolvedUserAgent()
        val speedLimiter = SpeedLimiter(settings.speedLimitKbps)
        var segments = repository.dao.getSegments(initial.id)
        var initialEstimateBytes = initial.totalBytes

        if (segments.isEmpty()) {
            val playlistText = fetchTextWithRetries(initial.url, headers, defaultUa)
            var parsed = HlsPlaylistParser.parse(initial.url, playlistText)
            var mediaPlaylistUrl = initial.url

            if (parsed is ParsedHlsPlaylist.Master) {
                val best = parsed.variants.firstOrNull()
                    ?: throw IllegalStateException("HLS master playlist contains no playable variants")
                mediaPlaylistUrl = best.url
                val mediaText = fetchTextWithRetries(mediaPlaylistUrl, headers, defaultUa)
                parsed = HlsPlaylistParser.parse(mediaPlaylistUrl, mediaText)
            }

            val media = parsed as? ParsedHlsPlaylist.Media
                ?: throw IllegalStateException("Expected HLS media playlist")
            if (media.segments.isEmpty()) {
                throw IllegalStateException("HLS playlist has 0 media segments")
            }

            segments = media.segments.map { seg ->
                HlsSegmentEntity(
                    downloadId = initial.id,
                    segmentIndex = seg.index,
                    segmentUrl = seg.url,
                    durationSec = seg.durationSec,
                    byteRangeOffset = seg.byteRangeOffset,
                    byteRangeLength = seg.byteRangeLength,
                    keyUrl = seg.keyUrl,
                    keyIvHex = seg.keyIvHex,
                    initSegmentUrl = seg.initSegmentUrl,
                    localPartPath = File(workDir, String.format("seg_%05d.ts", seg.index)).absolutePath,
                )
            }
            repository.dao.upsertSegments(segments)

            initialEstimateBytes = estimateInitialHlsTotalBytes(segments, headers, defaultUa)
            repository.dao.updateProgress(
                id = initial.id,
                bytes = 0L,
                total = initialEstimateBytes,
                speed = 0L,
                eta = -1L,
                segDone = 0,
                segTotal = segments.size,
            )
            syncTransferNotificationState()
        } else {
            if (hlsRefreshPendingIds.remove(initial.id)) {
                runCatching {
                    val playlistText = fetchTextWithRetries(initial.url, headers, defaultUa)
                    var parsed = HlsPlaylistParser.parse(initial.url, playlistText)
                    if (parsed is ParsedHlsPlaylist.Master) {
                        val best = parsed.variants.firstOrNull()
                        if (best != null) {
                            val mediaText = fetchTextWithRetries(best.url, headers, defaultUa)
                            parsed = HlsPlaylistParser.parse(best.url, mediaText)
                        }
                    }
                    val refreshedMedia = parsed as? ParsedHlsPlaylist.Media
                    if (refreshedMedia != null && refreshedMedia.segments.isNotEmpty()) {
                        val byIndex = refreshedMedia.segments.associateBy { it.index }
                        val updated = segments.map { existing ->
                            if (!existing.completed) {
                                val fresh = byIndex[existing.segmentIndex]
                                if (fresh != null) {
                                    existing.copy(
                                        segmentUrl = fresh.url,
                                        keyUrl = fresh.keyUrl,
                                        keyIvHex = fresh.keyIvHex,
                                        initSegmentUrl = fresh.initSegmentUrl,
                                    )
                                } else existing
                            } else existing
                        }
                        segments = updated
                        repository.dao.upsertSegments(updated)
                        VdmLogger.info(context, "REFRESH", "Refreshed pending HLS segment URLs for ${initial.fileName}")
                    }
                }.onFailure { err ->
                    VdmLogger.warn(context, "REFRESH", "Could not re-parse refreshed HLS playlist: ${err.message}")
                }
            }
            if (initialEstimateBytes <= 0L) {
                initialEstimateBytes = estimateInitialHlsTotalBytes(segments, headers, defaultUa)
            }
        }

        val totalSegments = segments.size
        val totalDurationSec = segments.sumOf { it.durationSec.coerceAtLeast(0.0) }
        val totalDurationMs = WatchPriorityCoordinator.sumTotalDurationMs(segments)

        // Fetch init segment once if fMP4 HLS is used
        val initUrl = segments.firstOrNull { !it.initSegmentUrl.isNullOrBlank() }?.initSegmentUrl
        val initFile = if (initUrl != null) {
            val f = File(workDir, "init.mp4")
            if (!f.exists() || f.length() == 0L) {
                downloadBinaryWithRetries(initUrl, headers, defaultUa, -1L, -1L, f, speedLimiter)
            }
            f
        } else null

        val category = VdmStorage.categorize(
            fileName = initial.fileName,
            mimeType = initial.containerFormat.mimeType,
            streamKind = initial.streamKind,
            url = initial.url,
            headers = headers,
            sourceApp = initial.sourceApp,
        )
        val baseTitle = initial.fileName.substringBeforeLast('.').ifBlank { initial.displayTitle.ifBlank { "video" } }
        val progressiveName = if (initFile == null) "$baseTitle.ts" else "$baseTitle.partial.mp4"
        val canDirectWrite = initial.saveFolderUri.isNullOrBlank() &&
            VdmStorage.canDirectWritePublicDownloads(context) &&
            VdmStorage.ensureVdmFoldersExist(context)
        val directDestDir = if (canDirectWrite) VdmStorage.publicCategoryDir(category).apply { mkdirs() } else null

        val progressiveFile = initial.partialFilePath
            ?.takeIf { it.isNotBlank() }
            ?.let { existingPath ->
                val f = File(existingPath)
                f.parentFile?.mkdirs()
                f
            }
            ?: if (directDestDir != null) {
                MediaMuxerHelper.resolveUniqueFile(directDestDir, progressiveName)
            } else {
                File(workDir, progressiveName)
            }

        val hlsIndexFile = File("${progressiveFile.absolutePath}.hlsindex")
        var lastAppended = initial.lastAppendedSegmentIndex
        if (lastAppended >= 0 && (!progressiveFile.exists() || progressiveFile.length() == 0L)) {
            VdmLogger.warn(context, "HLS", "Progressive file missing on resume (${progressiveFile.name}); rebuilding from seg 0")
            repository.dao.resetSegmentsUpTo(initial.id, lastAppended)
            segments = repository.dao.getSegments(initial.id)
            lastAppended = -1
            runCatching { hlsIndexFile.delete() }
        } else if (lastAppended < 0) {
            if (progressiveFile.exists()) progressiveFile.delete()
            if (hlsIndexFile.exists()) hlsIndexFile.delete()
        }
        repository.dao.updateProgressiveState(initial.id, progressiveFile.absolutePath, lastAppended)

        val segmentByIndex = segments.associateBy { it.segmentIndex }
        val flushedDurationMsAcc = AtomicLong(
            (segments.filter { it.segmentIndex <= lastAppended }.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1000.0).toLong(),
        )
        repository.dao.updateDurationMetadata(initial.id, totalDurationMs, flushedDurationMsAcc.get())

        val completedSegments = segments.filter { seg ->
            seg.completed && (seg.segmentIndex <= lastAppended ||
                File(seg.localPartPath).let { it.exists() && it.length() > 0L })
        }
        val completedCount = AtomicInteger(completedSegments.size)
        val baselineBytes = completedSegments.sumOf { it.bytesDownloaded }
        val totalBytesAcc = AtomicLong(baselineBytes)
        val inFlightBytesAcc = AtomicLong(0L)
        val doneDurationMsAcc = AtomicLong(
            (completedSegments.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1000.0).toLong(),
        )
        val smoothedEstimate = AtomicLong(initialEstimateBytes)

        val readySegments = ConcurrentHashMap<Int, File>()
        completedSegments.filter { it.segmentIndex > lastAppended }.forEach { seg ->
            val f = File(seg.localPartPath)
            if (f.exists() && f.length() > 0L) {
                readySegments[seg.segmentIndex] = f
            }
        }

        val pending = segments.filterNot { seg ->
            seg.completed && (seg.segmentIndex <= lastAppended ||
                File(seg.localPartPath).let { it.exists() && it.length() > 0L })
        }.sortedBy { it.segmentIndex }

        val appendMutex = Mutex()
        val nextAppendIndex = AtomicInteger(lastAppended + 1)
        val appendScans = AtomicInteger(0)

        suspend fun flushSequentialSegments(forceScan: Boolean = false) {
            appendMutex.withLock {
                var appendedAny = false
                while (true) {
                    val idx = nextAppendIndex.get()
                    val segFile = readySegments.remove(idx) ?: break
                    if (segFile.exists() && segFile.length() > 0L) {
                        progressiveFile.parentFile?.mkdirs()
                        val startOffset = progressiveFile.length()
                        FileOutputStream(progressiveFile, true).use { out ->
                            if (idx == 0 && startOffset == 0L && initFile != null && initFile.exists()) {
                                FileInputStream(initFile).use { it.copyTo(out, 64 * 1024) }
                            }
                            FileInputStream(segFile).use { it.copyTo(out, 64 * 1024) }
                            out.flush()
                        }
                        val writtenBytes = (progressiveFile.length() - startOffset).coerceAtLeast(0L)
                        if (writtenBytes > 0L) {
                            GrowSignalRegistry.notifyBytesAppended(initial.id, progressiveFile.length())
                            val durSec = (segmentByIndex[idx]?.durationSec ?: 4.0).coerceAtLeast(0.1)
                            runCatching {
                                FileOutputStream(hlsIndexFile, true).bufferedWriter(Charsets.UTF_8).use { writer ->
                                    writer.write("$idx,$durSec,$startOffset,$writtenBytes\n")
                                }
                            }
                        }
                    }
                    val segDurMs = ((segmentByIndex[idx]?.durationSec ?: 0.0).coerceAtLeast(0.0) * 1000.0).toLong()
                    val flushedDurNow = flushedDurationMsAcc.addAndGet(segDurMs)
                    repository.dao.updateProgressiveState(initial.id, progressiveFile.absolutePath, idx)
                    repository.dao.updateDownloadedDuration(initial.id, flushedDurNow)
                    runCatching { segFile.delete() }
                    nextAppendIndex.incrementAndGet()
                    appendedAny = true
                    if (!AppOperatingModeManager.isMovieFocusActive && appendScans.incrementAndGet() % 4 == 0) {
                        MediaScannerConnection.scanFile(
                            context,
                            arrayOf(progressiveFile.absolutePath),
                            arrayOf(if (initFile == null) "video/mp2t" else "video/mp4"),
                            null,
                        )
                    }
                }
                if (forceScan && appendedAny && progressiveFile.exists() && !AppOperatingModeManager.isMovieFocusActive) {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(progressiveFile.absolutePath),
                        arrayOf(if (initFile == null) "video/mp2t" else "video/mp4"),
                        null,
                    )
                }
            }
        }

        // Flush any already-completed out-of-order segments from a prior run before starting workers
        flushSequentialSegments(forceScan = true)

        val startMs = System.currentTimeMillis()
        val sessionBytesAcc = AtomicLong(0L)
        val lastUiEmitMs = AtomicLong(startMs)
        val lastDbPushMs = AtomicLong(startMs)
        val workerCount = if (pending.isEmpty()) 0 else settings.threadsPerDownload.coerceIn(1, 16).coerceAtMost(pending.size)
        val scheduler = AdaptiveSegmentScheduler(
            allSegments = segments,
            pendingSegments = pending,
            downloadId = initial.id,
            priorityBurstConcurrency = minOf(3, workerCount.coerceAtLeast(1)),
        )

        fun emitHlsLiveSnapshot(now: Long, forceDb: Boolean = false) {
            val accBytes = totalBytesAcc.get() + inFlightBytesAcc.get().coerceAtLeast(0L)
            val sessBytes = sessionBytesAcc.get() + inFlightBytesAcc.get().coerceAtLeast(0L)
            val done = completedCount.get()
            val doneDurMs = doneDurationMsAcc.get()
            val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.4)
            val speedBps = (sessBytes / elapsedSec).toLong()

            val instantEst = when {
                doneDurMs > 0L && totalDurationSec > 0.0 ->
                    ((accBytes.toDouble() / (doneDurMs / 1000.0)) * totalDurationSec).toLong()
                done > 0 -> (accBytes * totalSegments) / done
                else -> -1L
            }
            val prevSmooth = smoothedEstimate.get()
            val nextSmooth = when {
                prevSmooth <= 0L && (done >= 3 || done == totalSegments) -> instantEst.coerceAtLeast(accBytes)
                prevSmooth > 0L && instantEst > 0L ->
                    ((prevSmooth * 0.85) + (instantEst * 0.15)).toLong().coerceAtLeast(accBytes)
                prevSmooth > 0L -> prevSmooth.coerceAtLeast(accBytes)
                else -> -1L
            }
            if (nextSmooth > 0L) smoothedEstimate.set(nextSmooth)

            val eta = if (nextSmooth > accBytes && speedBps > 0L) {
                (nextSmooth - accBytes) / speedBps
            } else {
                val remainingSegs = (totalSegments - done).coerceAtLeast(0)
                val sessionDone = (done - completedSegments.size).coerceAtLeast(1)
                val avgSecPerSeg = elapsedSec / sessionDone
                (remainingSegs * avgSecPerSeg).toLong()
            }

            val flushedDur = flushedDurationMsAcc.get()
            val activeWorkerNow = if (scheduler.isWatchingActive()) minOf(3, workerCount) else workerCount

            val prevUi = lastUiEmitMs.get()
            if (forceDb || (now - prevUi >= LIVE_METRICS_THROTTLE_MS && lastUiEmitMs.compareAndSet(prevUi, now))) {
                publishLiveMetrics(
                    LiveTransferMetrics(
                        downloadId = initial.id,
                        bytesDownloaded = accBytes,
                        totalBytes = nextSmooth,
                        speedBytesPerSec = speedBps,
                        etaSeconds = eta,
                        segmentsDone = done,
                        segmentsTotal = totalSegments,
                        totalDurationMs = totalDurationMs,
                        downloadedDurationMs = flushedDur,
                        activeThreads = activeWorkerNow,
                    ),
                )
            }

            val prevDb = lastDbPushMs.get()
            if (forceDb || (now - prevDb >= DB_PROGRESS_THROTTLE_MS && lastDbPushMs.compareAndSet(prevDb, now))) {
                val dbGuard = hlsDbWriteInFlight.getOrPut(initial.id) { java.util.concurrent.atomic.AtomicBoolean(false) }
                if (forceDb || dbGuard.compareAndSet(false, true)) {
                    scope.launch {
                        try {
                            val cur = repository.dao.getById(initial.id)
                            if (cur != null && cur.status == DownloadStatus.RUNNING) {
                                repository.dao.updateProgress(
                                    id = initial.id,
                                    bytes = accBytes,
                                    total = nextSmooth,
                                    speed = speedBps,
                                    eta = eta,
                                    segDone = done,
                                    segTotal = totalSegments,
                                    now = now,
                                )
                                syncTransferNotificationState()
                            }
                        } finally {
                            if (!forceDb) dbGuard.set(false)
                        }
                    }
                }
            }
        }

        repository.dao.updateRuntimeMetrics(
            initial.id,
            activeThreads = if (scheduler.isWatchingActive()) minOf(3, workerCount) else workerCount,
            retryCount = repository.dao.getById(initial.id)?.retryCount ?: initial.retryCount,
        )

        val activeSegmentJobs = ConcurrentHashMap<Int, Job>()
        val segmentAttemptSeq = AtomicInteger(0)

        try {
            if (pending.isNotEmpty()) {
                coroutineScope {
                    List(workerCount) { workerSlot ->
                        async(Dispatchers.IO) {
                            while (true) {
                                coroutineContextOrCheckCancelled()
                                if (scheduler.shouldYieldForWatchPriority(workerSlot)) {
                                    if (!scheduler.hasPendingOrInFlight()) break
                                    delay(250L)
                                    continue
                                }
                                val seg = scheduler.acquireNext(workerSlot)
                                if (seg == null) {
                                    if (!scheduler.hasPendingOrInFlight()) break
                                    delay(150L)
                                    continue
                                }

                                // Ensure any prior worker attempt for this segment has fully stopped before retrying
                                val previousJob = activeSegmentJobs.remove(seg.segmentIndex)
                                if (previousJob != null && previousJob.isActive) {
                                    previousJob.cancel()
                                    runCatching { previousJob.join() }
                                }
                                val currentJob = kotlinx.coroutines.currentCoroutineContext()[Job]
                                if (currentJob != null) {
                                    activeSegmentJobs[seg.segmentIndex] = currentJob
                                }

                                val target = File(seg.localPartPath)
                                val attemptToken = segmentAttemptSeq.incrementAndGet()
                                val tmp = File("${seg.localPartPath}.part.$attemptToken")
                                val segInFlight = AtomicLong(0L)
                                try {
                                    target.parentFile?.mkdirs()
                                    downloadBinaryWithRetries(
                                        url = seg.segmentUrl,
                                        headers = headers,
                                        defaultUa = defaultUa,
                                        byteOffset = seg.byteRangeOffset,
                                        byteLength = seg.byteRangeLength,
                                        outFile = tmp,
                                        speedLimiter = speedLimiter,
                                        onDeltaBytes = { delta ->
                                            if (delta > 0) {
                                                segInFlight.addAndGet(delta.toLong())
                                                inFlightBytesAcc.addAndGet(delta.toLong())
                                                emitHlsLiveSnapshot(System.currentTimeMillis())
                                            }
                                        },
                                        onAttemptReset = {
                                            val rollback = segInFlight.getAndSet(0L)
                                            if (rollback > 0L) {
                                                inFlightBytesAcc.addAndGet(-rollback)
                                            }
                                        },
                                    )

                                    if (!tmp.exists() || tmp.length() <= 0L) {
                                        throw IOException("HLS segment temp file missing or empty: ${tmp.name}")
                                    }

                                    // Decrypt AES-128 if encrypted
                                    if (!seg.keyUrl.isNullOrBlank()) {
                                        val keyBytes = fetchAesKey(seg.keyUrl, headers, defaultUa)
                                        val encrypted = tmp.readBytes()
                                        val decrypted = decryptAes128Cbc(encrypted, keyBytes, seg.keyIvHex)
                                        val decTmp = File("${seg.localPartPath}.dec.$attemptToken")
                                        decTmp.writeBytes(decrypted)
                                        atomicReplaceSegmentFile(decTmp, target)
                                        runCatching { tmp.delete() }
                                    } else {
                                        atomicReplaceSegmentFile(tmp, target)
                                    }

                                    val segSize = target.length()
                                    val flushedChunk = segInFlight.getAndSet(0L)
                                    if (flushedChunk > 0L) {
                                        inFlightBytesAcc.addAndGet(-flushedChunk)
                                    }
                                    totalBytesAcc.addAndGet(segSize)
                                    sessionBytesAcc.addAndGet(segSize)
                                    doneDurationMsAcc.addAndGet((seg.durationSec.coerceAtLeast(0.0) * 1000.0).toLong())
                                    val done = completedCount.incrementAndGet()

                                    repository.dao.markSegmentCompleted(initial.id, seg.segmentIndex, segSize)
                                    scheduler.markFinished(seg.segmentIndex)

                                    readySegments[seg.segmentIndex] = target
                                    flushSequentialSegments()
                                    emitHlsLiveSnapshot(System.currentTimeMillis(), forceDb = (done == totalSegments))
                                } catch (t: Throwable) {
                                    runCatching { tmp.delete() }
                                    val rollback = segInFlight.getAndSet(0L)
                                    if (rollback > 0L) {
                                        inFlightBytesAcc.addAndGet(-rollback)
                                    }
                                    scheduler.requeueOnFailure(seg.segmentIndex)
                                    throw t
                                } finally {
                                    if (currentJob != null) {
                                        activeSegmentJobs.remove(seg.segmentIndex, currentJob)
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
        } finally {
            runCatching { flushSequentialSegments(forceScan = true) }
            runCatching {
                repository.dao.updateRuntimeMetrics(
                    initial.id,
                    activeThreads = 0,
                    retryCount = repository.dao.getById(initial.id)?.retryCount ?: initial.retryCount,
                )
            }
        }

        // Verify all segments were sequentially appended before remux
        coroutineContextOrCheckCancelled()
        flushSequentialSegments(forceScan = true)
        check(progressiveFile.exists() && progressiveFile.length() > 0L) {
            "Progressive HLS stream file missing after segment downloads"
        }

        remuxAndFinalizeHls(
            initial = initial,
            progressiveFile = progressiveFile,
            hlsIndexFile = hlsIndexFile,
            workDir = workDir,
            directDestDir = directDestDir,
            category = category,
        )
    }

    private suspend fun remuxAndFinalizeHls(
        initial: DownloadEntity,
        progressiveFile: File,
        hlsIndexFile: File,
        workDir: File,
        directDestDir: File?,
        category: DownloadCategory,
    ) {
        // Mux progressive stream to exact user-chosen filename + container (.mp4 or .mkv)
        clearLiveMetrics(initial.id)
        repository.dao.updateConversionStage(initial.id, "CONVERTING")
        repository.dao.updateStatus(initial.id, DownloadStatus.MUXING, null)
        syncTransferNotificationState()

        val exportedUri: String
        val finalSize: Long
        val targetContainer = initial.containerFormat
        val targetName = initial.fileName
        if (directDestDir != null) {
            val finalDestFile = MediaMuxerHelper.resolveUniqueFile(directDestDir, targetName)
            val muxResult = MediaMuxerHelper.remuxCombinedFile(
                context = context,
                combinedStreamFile = progressiveFile,
                outputFile = finalDestFile,
                container = targetContainer,
            )
            if (muxResult.isFailure) {
                MediaMuxerHelper.lastDiagnosticLogPath?.let { logPath ->
                    repository.dao.updateDiagnosticLogPath(initial.id, logPath)
                }
                val errMsg = muxResult.exceptionOrNull()?.message ?: "FFmpeg failed to build ${targetContainer.label} container"
                val hint = if (targetContainer == ContainerFormat.MP4 && progressiveFile.exists()) {
                    "\n${context.getString(R.string.msg_ts_preserved_mkv_hint)}"
                } else ""
                throw IllegalStateException("$errMsg$hint", muxResult.exceptionOrNull())
            }
            check(finalDestFile.exists() && finalDestFile.length() > 0L) {
                "FFmpeg mux produced an empty output file"
            }
            val oldTsPath = progressiveFile.absolutePath
            runCatching { progressiveFile.delete() }
            runCatching { hlsIndexFile.delete() }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(oldTsPath, finalDestFile.absolutePath),
                arrayOf(null, targetContainer.mimeType),
                null,
            )
            exportedUri = finalDestFile.absolutePath
            finalSize = finalDestFile.length()
        } else {
            val muxedLocal = File(workDir, targetName)
            val muxResult = MediaMuxerHelper.remuxCombinedFile(
                context = context,
                combinedStreamFile = progressiveFile,
                outputFile = muxedLocal,
                container = targetContainer,
            )
            if (muxResult.isFailure) {
                MediaMuxerHelper.lastDiagnosticLogPath?.let { logPath ->
                    repository.dao.updateDiagnosticLogPath(initial.id, logPath)
                }
                val errMsg = muxResult.exceptionOrNull()?.message ?: "FFmpeg failed to build ${targetContainer.label} container"
                val hint = if (targetContainer == ContainerFormat.MP4 && progressiveFile.exists()) {
                    "\n${context.getString(R.string.msg_ts_preserved_mkv_hint)}"
                } else ""
                throw IllegalStateException("$errMsg$hint", muxResult.exceptionOrNull())
            }
            exportedUri = MediaMuxerHelper.exportToDestination(
                context = context,
                sourceFile = muxedLocal,
                fileName = targetName,
                mimeType = targetContainer.mimeType,
                saveFolderUri = initial.saveFolderUri,
                category = category,
            ).getOrThrow()
            finalSize = muxedLocal.length()
            runCatching { progressiveFile.delete() }
            runCatching { hlsIndexFile.delete() }
        }

        GrowSignalRegistry.notifyFinalized(initial.id, finalSize)
        downloadExternalSubtitles(initial, exportedUri, directDestDir)
        repository.dao.updateConversionStage(initial.id, "COMPLETED")
        repository.dao.markCompleted(initial.id, exportedUri, finalSize)
        repository.dao.deleteSegmentsForDownload(initial.id)
        workDir.deleteRecursively()
        updatePlaylistProgress(initial.playlistId)
        VdmEventBus.pendingNotice.value = context.getString(R.string.conversion_status_completed)
        Transfers.postCompletion(context, initial.fileName, success = true)
    }

    private suspend fun estimateInitialHlsTotalBytes(
        segments: List<HlsSegmentEntity>,
        headers: Map<String, String>,
        defaultUa: String,
    ): Long {
        if (segments.isEmpty()) return -1L
        val exactRanges = segments.sumOf { it.byteRangeLength.coerceAtLeast(0L) }
        if (exactRanges > 0L && segments.all { it.byteRangeLength > 0L }) {
            return exactRanges
        }

        val sampleCount = minOf(8, segments.size)
        val indices = if (sampleCount == segments.size) {
            segments.indices.toList()
        } else {
            (0 until sampleCount).map { i ->
                ((i.toDouble() / (sampleCount - 1).coerceAtLeast(1)) * (segments.size - 1)).toInt()
                    .coerceIn(0, segments.lastIndex)
            }.distinct()
        }

        val headClient = HttpHeaderClient.okHttp.newBuilder()
            .callTimeout(4, TimeUnit.SECONDS)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()

        val samples = coroutineScope {
            indices.map { idx ->
                async(Dispatchers.IO) {
                    val seg = segments[idx]
                    val len = runCatching {
                        val req = HttpHeaderClient.buildRequest(
                            url = seg.segmentUrl,
                            headers = headers,
                            defaultUserAgent = defaultUa,
                        ).newBuilder().head().build()
                        headClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                resp.header("Content-Length")?.toLongOrNull() ?: -1L
                            } else -1L
                        }
                    }.getOrDefault(-1L)
                    len to seg.durationSec.coerceAtLeast(0.0)
                }
            }.awaitAll()
        }.filter { it.first > 0L }

        if (samples.isEmpty()) return -1L
        val sampledBytes = samples.sumOf { it.first }
        val sampledDur = samples.sumOf { it.second }
        val totalDur = segments.sumOf { it.durationSec.coerceAtLeast(0.0) }
        return if (sampledDur > 0.0 && totalDur > 0.0) {
            ((sampledBytes.toDouble() / sampledDur) * totalDur).toLong()
        } else {
            (sampledBytes * segments.size) / samples.size
        }
    }

    private suspend fun executeYtDlp(
        initial: DownloadEntity,
        headers: Map<String, String>,
        settings: VdmSettings,
    ) {
        ytDlpManager.ensureInitialized().getOrThrow()
        val workDir = File(initial.localTempPath).parentFile ?: File(context.filesDir, "transfers/${initial.id}")
        workDir.mkdirs()

        repository.dao.updateRuntimeMetrics(initial.id, activeThreads = 1, retryCount = initial.retryCount)
        val produced = try {
            ytDlpManager.executeDownload(
                processId = initial.id,
                url = initial.url,
                outputDir = workDir,
                baseFileName = initial.fileName,
                container = initial.containerFormat,
                headers = headers,
                formatId = initial.ytDlpFormatId,
                audioOnlyExt = initial.ytDlpAudioOnlyExt,
                subtitleLang = initial.ytDlpSubtitleLang,
                embedSubtitles = initial.ytDlpEmbedSubtitles,
                defaultUserAgent = settings.resolvedUserAgent(),
            ) { percent, eta, line ->
                if (line.contains("ERROR", ignoreCase = true) || line.contains("WARNING", ignoreCase = true)) {
                    VdmLogger.warn(context, "YTDLP", line)
                }
                scope.launch {
                    val diskBytes = producedLengthHint(workDir)
                    val estTotal = when {
                        diskBytes > 0 && percent > 1f -> ((diskBytes * 100f) / percent).toLong()
                        diskBytes > 0 -> diskBytes
                        else -> 100L
                    }
                    val doneBytes = if (diskBytes > 0) diskBytes else ((percent / 100f) * estTotal).toLong().coerceAtLeast(0L)
                    repository.dao.updateProgress(
                        id = initial.id,
                        bytes = doneBytes,
                        total = estTotal,
                        speed = 0L,
                        eta = eta,
                        segDone = percent.toInt().coerceIn(0, 100),
                        segTotal = 100,
                    )
                    syncTransferNotificationState()
                }
            }
        } finally {
            runCatching {
                repository.dao.updateRuntimeMetrics(
                    initial.id,
                    activeThreads = 0,
                    retryCount = repository.dao.getById(initial.id)?.retryCount ?: initial.retryCount,
                )
            }
        }

        val mime = when (produced.extension.lowercase()) {
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "opus" -> "audio/opus"
            else -> initial.containerFormat.mimeType
        }
        val category = VdmStorage.categorize(
            fileName = produced.name,
            mimeType = mime,
            streamKind = initial.streamKind,
            url = initial.url,
            headers = headers,
            sourceApp = initial.sourceApp,
        )
        val finalDisplayName = if (initial.ytDlpAudioOnlyExt != null && !produced.name.equals(initial.fileName, ignoreCase = true)) {
            "${initial.fileName.substringBeforeLast('.')}.${produced.extension}"
        } else {
            initial.fileName
        }
        val exportedUri = MediaMuxerHelper.exportToDestination(
            context = context,
            sourceFile = produced,
            fileName = finalDisplayName,
            mimeType = mime,
            saveFolderUri = initial.saveFolderUri,
            category = category,
        ).getOrThrow()

        repository.dao.markCompleted(initial.id, exportedUri, produced.length())
        workDir.deleteRecursively()
        Transfers.postCompletion(context, finalDisplayName, success = true)
    }

    private fun producedLengthHint(dir: File): Long =
        dir.listFiles()?.sumOf { it.length() } ?: -1L

    private suspend fun fetchTextWithRetries(
        url: String,
        headers: Map<String, String>,
        defaultUa: String,
    ): String {
        var lastErr: Throwable? = null
        repeat(3) { attempt ->
            coroutineContextOrCheckCancelled()
            try {
                val req = HttpHeaderClient.buildRequest(url, headers, defaultUserAgent = defaultUa)
                HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                    if (resp.code == 103) {
                        VdmLogger.info(context, "HTTP", "HTTP 103 Early Hints received for playlist; retrying request")
                        throw IOException("Informational HTTP 103 Early Hints")
                    }
                    if (!HttpHeaderClient.isAcceptableHttpStatus(resp.code, allowPartial = false)) {
                        throw HttpStatusException(resp.code, resp.message)
                    }
                    return resp.body?.string() ?: throw IllegalStateException("Empty playlist body")
                }
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < 2) delay(600L * (attempt + 1))
            }
        }
        throw lastErr ?: IllegalStateException("Failed to fetch playlist")
    }

    private suspend fun downloadBinaryWithRetries(
        url: String,
        headers: Map<String, String>,
        defaultUa: String,
        byteOffset: Long,
        byteLength: Long,
        outFile: File,
        speedLimiter: SpeedLimiter,
        onDeltaBytes: ((Int) -> Unit)? = null,
        onAttemptReset: (() -> Unit)? = null,
    ) {
        var lastErr: Throwable? = null
        val stallTimeoutMs = 60_000L
        repeat(3) { attempt ->
            coroutineContextOrCheckCancelled()
            val lastDataTimestampMs = AtomicLong(System.currentTimeMillis())
            try {
                val rangeStart = if (byteOffset >= 0L && byteLength > 0L) byteOffset else null
                val rangeEnd = if (byteOffset >= 0L && byteLength > 0L) byteOffset + byteLength - 1 else null
                val req = HttpHeaderClient.buildRequest(
                    url = url,
                    headers = headers,
                    rangeStart = rangeStart,
                    rangeEnd = rangeEnd,
                    defaultUserAgent = defaultUa,
                )
                val call = HttpHeaderClient.okHttp.newCall(req)
                val watchdogJob = scope.launch(Dispatchers.Default) {
                    while (isActive) {
                        delay(5_000L)
                        val idleMs = System.currentTimeMillis() - lastDataTimestampMs.get()
                        if (idleMs >= stallTimeoutMs) {
                            VdmLogger.warn(context, "HLS_STALL", "Rolling 60s stall watchdog triggered (idle=${idleMs}ms) for $url")
                            runCatching { call.cancel() }
                            break
                        }
                    }
                }
                try {
                    call.execute().use { resp ->
                        if (resp.code == 103) {
                            VdmLogger.info(context, "HLS", "HTTP 103 Early Hints received for segment; retrying cleanly")
                            throw IOException("Informational HTTP 103 Early Hints")
                        }
                        if (!HttpHeaderClient.isAcceptableHttpStatus(resp.code, allowPartial = true)) {
                            throw HttpStatusException(resp.code, "${resp.message} (url=$url)")
                        }
                        val body = resp.body ?: throw IllegalStateException("Empty segment body (url=$url)")
                        val buf = ByteArray(32 * 1024)
                        lastDataTimestampMs.set(System.currentTimeMillis())
                        body.byteStream().use { input ->
                            FileOutputStream(outFile).use { output ->
                                while (true) {
                                    coroutineContextOrCheckCancelled()
                                    val r = input.read(buf)
                                    if (r == -1) break
                                    lastDataTimestampMs.set(System.currentTimeMillis())
                                    speedLimiter.consume(r)
                                    output.write(buf, 0, r)
                                    onDeltaBytes?.invoke(r)
                                }
                            }
                        }
                        return
                    }
                } finally {
                    watchdogJob.cancel()
                }
            } catch (t: Throwable) {
                onAttemptReset?.invoke()
                val idleMs = System.currentTimeMillis() - lastDataTimestampMs.get()
                val diagMsg = "HLS segment attempt ${attempt + 1}/3 failed (idle=${idleMs}ms): ${t.message ?: t.javaClass.simpleName}"
                lastErr = if (idleMs >= stallTimeoutMs) java.io.IOException(diagMsg, t) else t
                VdmLogger.warn(context, "HLS", diagMsg)
                if (attempt < 2) delay(1000L shl attempt) // 1s, 2s, 4s exponential backoff
            }
        }
        throw lastErr ?: IllegalStateException("Failed to fetch HLS segment after 3 retries (url=$url)")
    }

    private suspend fun fetchAesKey(
        keyUrl: String,
        headers: Map<String, String>,
        defaultUa: String,
    ): ByteArray {
        keyCache[keyUrl]?.let { return it }
        var lastErr: Throwable? = null
        val stallTimeoutMs = 60_000L
        repeat(3) { attempt ->
            coroutineContextOrCheckCancelled()
            val lastDataTimestampMs = AtomicLong(System.currentTimeMillis())
            try {
                val req = HttpHeaderClient.buildRequest(keyUrl, headers, defaultUserAgent = defaultUa)
                val call = HttpHeaderClient.okHttp.newCall(req)
                val watchdogJob = scope.launch(Dispatchers.Default) {
                    while (isActive) {
                        delay(5_000L)
                        val idleMs = System.currentTimeMillis() - lastDataTimestampMs.get()
                        if (idleMs >= stallTimeoutMs) {
                            VdmLogger.warn(context, "HLS_KEY", "AES key rolling 60s stall watchdog triggered for $keyUrl")
                            runCatching { call.cancel() }
                            break
                        }
                    }
                }
                try {
                    call.execute().use { resp ->
                        if (resp.code == 103) {
                            VdmLogger.info(context, "HLS_KEY", "HTTP 103 Early Hints received for AES key; retrying cleanly")
                            throw IOException("Informational HTTP 103 Early Hints")
                        }
                        if (!HttpHeaderClient.isAcceptableHttpStatus(resp.code, allowPartial = false)) {
                            throw HttpStatusException(resp.code, "${resp.message} (keyUrl=$keyUrl)")
                        }
                        val body = resp.body ?: throw IllegalStateException("Empty AES key body (keyUrl=$keyUrl)")
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(32 * 1024)
                        lastDataTimestampMs.set(System.currentTimeMillis())
                        body.byteStream().use { input ->
                            while (true) {
                                coroutineContextOrCheckCancelled()
                                val r = input.read(buf)
                                if (r == -1) break
                                lastDataTimestampMs.set(System.currentTimeMillis())
                                out.write(buf, 0, r)
                            }
                        }
                        val bytes = out.toByteArray()
                        if (bytes.isEmpty()) throw IllegalStateException("Empty AES key bytes (keyUrl=$keyUrl)")
                        keyCache[keyUrl] = bytes
                        return bytes
                    }
                } finally {
                    watchdogJob.cancel()
                }
            } catch (t: Throwable) {
                lastErr = t
                VdmLogger.warn(context, "HLS_KEY", "AES key attempt ${attempt + 1}/3 failed for $keyUrl: ${t.message}")
                if (attempt < 2) delay(1000L shl attempt) // 1s, 2s, 4s exponential backoff
            }
        }
        throw lastErr ?: IllegalStateException("Unable to fetch HLS decryption key after 3 retries (keyUrl=$keyUrl)")
    }

    private fun decryptAes128Cbc(data: ByteArray, key: ByteArray, ivHex: String?): ByteArray {
        val ivBytes = parseIv(ivHex)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes))
        return cipher.doFinal(data)
    }

    private fun parseIv(ivHex: String?): ByteArray {
        val cleaned = ivHex?.removePrefix("0x")?.removePrefix("0X")?.padStart(32, '0')
            ?: return ByteArray(16)
        val out = ByteArray(16)
        for (i in 0 until 16) {
            val idx = i * 2
            if (idx + 2 <= cleaned.length) {
                out[i] = cleaned.substring(idx, idx + 2).toInt(16).toByte()
            }
        }
        return out
    }

    private suspend fun syncTransferNotificationState() {
        val active = repository.dao.getCurrentlyRunning()
        if (active.isEmpty()) {
            Transfers.stopRunning(context)
            return
        }
        com.misterdownloadmanager.android.Locks.renewIfHeld()
        val names = active.map { it.fileName }
        val totalSpeed = active.sumOf { it.speedBytesPerSec }
        val totalDone = active.sumOf { it.bytesDownloaded }
        val totalKnown = active.filter { it.totalBytes > 0L }.sumOf { it.totalBytes }
        val permille = com.misterdownloadmanager.android.ui.VdmProgressPalette.computeProgressPermille(totalDone, totalKnown)
        val hasHls = active.any { it.streamKind == StreamKind.HLS_M3U8 }
        val line = buildString {
            append(HttpHeaderClient.formatBytes(totalDone))
            if (totalKnown > 0L) {
                append(" / ")
                if (hasHls) append("~")
                append(HttpHeaderClient.formatBytes(totalKnown))
            }
            append(" · ")
            append(context.getString(R.string.notif_active_status, active.size))
            if (totalSpeed > 0L) append(" · ${HttpHeaderClient.formatSpeed(totalSpeed)}")
            val eta = active.firstOrNull { it.etaSeconds > 0L }?.etaSeconds ?: -1L
            if (eta > 0L) append(" · ${context.getString(R.string.notif_eta_left, HttpHeaderClient.formatEta(eta))}")
        }
        Transfers.updateProgress(
            context = context,
            names = names,
            statusLine = line,
            permille = permille,
        )
    }

    private fun isOnUnmeteredWifi(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun coroutineContextOrCheckCancelled() {
        kotlinx.coroutines.currentCoroutineContext()[Job]?.let {
            if (!it.isActive) throw CancellationException("Paused by user")
        }
    }

    companion object {
        internal const val LIVE_METRICS_THROTTLE_MS = 300L
        internal const val DB_PROGRESS_THROTTLE_MS = 2000L
        internal const val MAX_AUTO_RETRIES = 20
        internal const val MAX_RETRY_BACKOFF_SEC = 60

        internal fun computeRetryBackoffSec(baseDelaySec: Int, attempt: Int): Int {
            val base = baseDelaySec.coerceIn(1, MAX_RETRY_BACKOFF_SEC)
            val expShift = (attempt - 1).coerceIn(0, 6)
            return (base * (1 shl expShift)).coerceIn(base, MAX_RETRY_BACKOFF_SEC)
        }

        @Volatile
        private var INSTANCE: DownloadManagerCore? = null

        fun getInstance(context: Context): DownloadManagerCore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DownloadManagerCore(context.applicationContext).also { INSTANCE = it }
            }

        /**
         * Safely moves a completed HLS segment temp file into place.
         * Guards against missing/empty `.part` files and prefers atomic move before verified copy fallback.
         */
        fun atomicReplaceSegmentFile(source: File, target: File) {
            if (!source.exists() || source.length() <= 0L) {
                throw IOException("Source segment temp file missing or empty: ${source.name}")
            }
            target.parentFile?.mkdirs()
            if (target.exists() && target.absolutePath != source.absolutePath) {
                runCatching { target.delete() }
            }
            val moved = try {
                java.nio.file.Files.move(
                    source.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                true
            } catch (_: Throwable) {
                runCatching { source.renameTo(target) }.getOrDefault(false)
            }
            if (!moved) {
                if (!source.exists()) {
                    throw IOException("Segment temp file disappeared before copy: ${source.name}")
                }
                source.copyTo(target, overwrite = true)
                runCatching { source.delete() }
            }
        }
    }
}
