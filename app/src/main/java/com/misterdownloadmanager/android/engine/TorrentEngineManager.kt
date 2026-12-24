package com.misterdownloadmanager.android.engine

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadCategory
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadRepository
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.VdmStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class TorrentFileEntry(
    val index: Int,
    val name: String,
    val relativePath: String,
    val sizeBytes: Long,
    val isPlayableVideo: Boolean,
)

data class TorrentMetadataPreview(
    val sourceUriOrPath: String,
    val torrentName: String,
    val infoHash: String,
    val totalSizeBytes: Long,
    val files: List<TorrentFileEntry>,
    val resolvedTorrentFilePath: String? = null,
)

object TorrentEngineManager {
    private val sessionLock = Any()
    @Volatile
    private var session: SessionManager? = null
    @Volatile
    private var contextRef: Context? = null

    private val resumeTargets = ConcurrentHashMap<String, File>() // infoHashHex -> fastresume.dat
    private val activeDownloadHashes = ConcurrentHashMap<String, Sha1Hash>() // downloadId -> infoHash
    private val resumeIoExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vdm-torrent-resume-io").apply { isDaemon = true }
    }

    private const val POLL_INTERVAL_MS = 1_500L
    private const val DB_UPDATE_INTERVAL_MS = 2_000L
    private const val PLAYABLE_CHECK_INTERVAL_MS = 4_000L
    private val VIDEO_EXTS = setOf("mp4", "mkv", "avi", "mov", "webm", "ts", "m4v", "flv")

    fun parseSelectedIndices(json: String?): Set<Int> {
        if (json.isNullOrBlank() || json == "[]") return emptySet()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { arr.getInt(it) }.toSet()
        }.getOrDefault(emptySet())
    }

    fun encodeSelectedIndices(indices: Set<Int>): String {
        if (indices.isEmpty()) return "[]"
        val arr = JSONArray()
        indices.sorted().forEach { arr.put(it) }
        return arr.toString()
    }

    private fun ensureSession(context: Context): SessionManager {
        contextRef = context.applicationContext
        session?.let { s ->
            if (s.isRunning) return s
        }
        synchronized(sessionLock) {
            session?.let { s ->
                if (s.isRunning) return s
            }
            val sm = SessionManager()
            sm.addListener(object : AlertListener {
                override fun types(): IntArray = intArrayOf(AlertType.SAVE_RESUME_DATA.swig())

                override fun alert(alert: Alert<*>) {
                    val saveAlert = alert as? SaveResumeDataAlert ?: return
                    val hashHex = saveAlert.handle().infoHash().toHex().lowercase()
                    val resumeFile = resumeTargets[hashHex] ?: return
                    val buf = runCatching { AddTorrentParams.writeResumeDataBuf(saveAlert.params()) }.getOrNull() ?: return
                    resumeIoExecutor.execute {
                        runCatching {
                            resumeFile.parentFile?.mkdirs()
                            val tmpFile = File(resumeFile.parentFile, "${resumeFile.name}.tmp")
                            tmpFile.writeBytes(buf)
                            if (!tmpFile.renameTo(resumeFile)) {
                                resumeFile.writeBytes(buf)
                                tmpFile.delete()
                            }
                        }
                    }
                }
            })
            sm.start()
            session = sm
            VdmLogger.info(context, "TORRENT", "libtorrent4j SessionManager started (DHT=${sm.isDhtRunning})")
            return sm
        }
    }

    fun setSequentialMode(downloadId: String, enabled: Boolean) {
        val hash = activeDownloadHashes[downloadId] ?: return
        val sm = session ?: return
        runCatching {
            val handle = sm.find(hash)
            if (handle != null && handle.isValid) {
                if (enabled) {
                    handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                } else {
                    handle.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                }
            }
        }
    }

    suspend fun inspectLocalTorrentFile(context: Context, uri: Uri): Result<TorrentMetadataPreview> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmpDir = File(context.filesDir, "torrents_cache").apply { mkdirs() }
                val destFile = File(tmpDir, "import_${UUID.randomUUID()}.torrent")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { out -> input.copyTo(out) }
                } ?: throw IllegalStateException("Unable to read selected .torrent file")
                inspectTorrentFileInternal(destFile, uri.toString())
            }
        }

    suspend fun fetchMagnetMetadata(
        context: Context,
        magnetUri: String,
        timeoutSeconds: Int = 25,
    ): Result<TorrentMetadataPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val sm = ensureSession(context)
            val tmpDir = File(context.filesDir, "torrents_cache").apply { mkdirs() }
            val data = sm.fetchMagnet(magnetUri, timeoutSeconds, tmpDir)
                ?: throw IllegalStateException("Timed out fetching magnet metadata")
            val ti = TorrentInfo.bdecode(data)
            val infoHash = ti.infoHash().toHex().lowercase()
            val savedTorrent = File(tmpDir, "$infoHash.torrent")
            savedTorrent.writeBytes(data)
            previewFromTorrentInfo(ti, sourceUriOrPath = magnetUri, resolvedTorrentPath = savedTorrent.absolutePath)
        }
    }

    private fun inspectTorrentFileInternal(file: File, sourceRef: String): TorrentMetadataPreview {
        val ti = TorrentInfo(file)
        return previewFromTorrentInfo(ti, sourceUriOrPath = sourceRef, resolvedTorrentPath = file.absolutePath)
    }

    internal fun previewFromTorrentInfo(
        ti: TorrentInfo,
        sourceUriOrPath: String,
        resolvedTorrentPath: String?,
    ): TorrentMetadataPreview {
        val storage = ti.files()
        val count = ti.numFiles()
        val entries = (0 until count).map { idx ->
            val name = storage.fileName(idx)
            val relPath = storage.filePath(idx)
            val size = storage.fileSize(idx)
            val ext = name.substringAfterLast('.', "").lowercase()
            TorrentFileEntry(
                index = idx,
                name = name,
                relativePath = relPath,
                sizeBytes = size,
                isPlayableVideo = ext in VIDEO_EXTS,
            )
        }
        return TorrentMetadataPreview(
            sourceUriOrPath = sourceUriOrPath,
            torrentName = ti.name().ifBlank { "torrent" },
            infoHash = ti.infoHash().toHex().lowercase(),
            totalSizeBytes = ti.totalSize(),
            files = entries,
            resolvedTorrentFilePath = resolvedTorrentPath,
        )
    }

    suspend fun executeTorrentDownload(
        context: Context,
        initial: DownloadEntity,
        repository: DownloadRepository,
        publishLiveMetrics: (LiveTransferMetrics) -> Unit,
        syncNotification: suspend () -> Unit,
    ) = withContext(Dispatchers.IO) {
        val sm = ensureSession(context)
        val transferDir = File(context.filesDir, "transfers/${initial.id}").apply { mkdirs() }
        val resumeFile = File(transferDir, "fastresume.dat")
        val canDirectPublic = initial.saveFolderUri.isNullOrBlank() &&
            VdmStorage.canDirectWritePublicDownloads(context) &&
            VdmStorage.ensureVdmFoldersExist(context)
        val saveDir = if (canDirectPublic) {
            VdmStorage.publicCategoryDir(DownloadCategory.TORRENTS).apply { mkdirs() }
        } else {
            File(transferDir, "payload").apply { mkdirs() }
        }

        val torrentInfo: TorrentInfo = resolveTorrentInfoForEntity(context, sm, initial, transferDir)
        val infoHash = torrentInfo.infoHash()
        val hashHex = infoHash.toHex().lowercase()
        resumeTargets[hashHex] = resumeFile
        activeDownloadHashes[initial.id] = infoHash

        val selectedIndices = parseSelectedIndices(initial.torrentSelectedFilesJson)
        val priorities = Priority.array(Priority.DEFAULT, torrentInfo.numFiles())
        if (selectedIndices.isNotEmpty()) {
            for (i in 0 until torrentInfo.numFiles()) {
                priorities[i] = if (i in selectedIndices) {
                    if (initial.torrentSequential) Priority.TOP_PRIORITY else Priority.DEFAULT
                } else {
                    Priority.IGNORE
                }
            }
        }

        val flags = if (initial.torrentSequential) {
            TorrentFlags.SEQUENTIAL_DOWNLOAD
        } else {
            org.libtorrent4j.swig.torrent_flags_t()
        }
        sm.download(
            torrentInfo,
            saveDir,
            resumeFile.takeIf { it.exists() && it.length() > 0L },
            priorities,
            null,
            flags,
        )

        var handle: TorrentHandle? = null
        var lastResumeSaveMs = System.currentTimeMillis()
        var lastDbUpdateMs = 0L
        var lastPlayableCheckMs = 0L
        val cachedPlayableVideoFile = findPrimaryVideoFile(torrentInfo, saveDir, selectedIndices)
        var cachedPlayablePath: String? = null

        try {
            // Wait up to 8s for handle registration
            var waitCount = 0
            while (waitCount < 40) {
                handle = sm.find(infoHash)
                if (handle != null && handle.isValid) break
                delay(200L)
                waitCount++
            }
            val activeHandle = handle ?: throw IllegalStateException("Torrent handle failed to initialize")

            while (currentCoroutineContext().isActive) {
                if (!AppOperatingModeManager.isDownloadAllowed(initial.id)) {
                    runCatching { activeHandle.saveResumeData() }
                    throw CancellationException("Paused for MOVIE_FOCUS_MODE")
                }
                val st = activeHandle.status()
                val done = st.totalWantedDone().coerceAtLeast(0L)
                val total = st.totalWanted().takeIf { it > 0L } ?: st.total().coerceAtLeast(torrentInfo.totalSize())
                val dlSpeed = st.downloadPayloadRate().toLong().coerceAtLeast(0L)
                val ulSpeed = st.uploadPayloadRate().toLong().coerceAtLeast(0L)
                val seeds = st.numSeeds().coerceAtLeast(0)
                val peers = st.numPeers().coerceAtLeast(0)
                val eta = if (total > done && dlSpeed > 0L) (total - done) / dlSpeed else -1L

                val now = System.currentTimeMillis()
                if (cachedPlayableVideoFile != null && now - lastPlayableCheckMs >= PLAYABLE_CHECK_INTERVAL_MS) {
                    cachedPlayablePath = cachedPlayableVideoFile
                        .takeIf { it.exists() && it.length() >= 256 * 1024L }
                        ?.absolutePath
                    lastPlayableCheckMs = now
                }

                publishLiveMetrics(
                    LiveTransferMetrics(
                        downloadId = initial.id,
                        bytesDownloaded = done,
                        totalBytes = total,
                        speedBytesPerSec = dlSpeed,
                        etaSeconds = eta,
                        activeThreads = peers,
                    ),
                )

                if (now - lastDbUpdateMs >= DB_UPDATE_INTERVAL_MS) {
                    repository.dao.updateProgress(
                        id = initial.id,
                        bytes = done,
                        total = total,
                        speed = dlSpeed,
                        eta = eta,
                        segDone = 0,
                        segTotal = 0,
                        now = now,
                    )
                    repository.dao.updateTorrentStats(
                        id = initial.id,
                        seeds = seeds,
                        peers = peers,
                        uploadSpeed = ulSpeed,
                        playablePath = cachedPlayablePath,
                        now = now,
                    )
                    syncNotification()
                    lastDbUpdateMs = now
                }

                if (now - lastResumeSaveMs >= 15_000L) {
                    runCatching { activeHandle.saveResumeData() }
                    lastResumeSaveMs = now
                }

                if (st.isFinished || st.isSeeding) {
                    runCatching { activeHandle.saveResumeData() }
                    break
                }
                delay(POLL_INTERVAL_MS)
            }

            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Torrent paused")
            }

            // Completed: locate primary output file and export if needed
            val primaryFile = findPrimaryCompletedFile(torrentInfo, saveDir, selectedIndices)
            val finalSize = torrentInfo.files().let { fs ->
                (0 until torrentInfo.numFiles())
                    .filter { selectedIndices.isEmpty() || it in selectedIndices }
                    .sumOf { File(saveDir, fs.filePath(it)).takeIf { f -> f.exists() }?.length() ?: 0L }
                    .takeIf { it > 0L } ?: torrentInfo.totalSize()
            }

            val exportedUri: String = if (canDirectPublic) {
                val allCompletedFiles = (0 until torrentInfo.numFiles())
                    .filter { selectedIndices.isEmpty() || it in selectedIndices }
                    .map { File(saveDir, torrentInfo.files().filePath(it)) }
                    .filter { it.exists() }
                if (allCompletedFiles.isNotEmpty() && !AppOperatingModeManager.isMovieFocusActive) {
                    MediaScannerConnection.scanFile(
                        context,
                        allCompletedFiles.map { it.absolutePath }.toTypedArray(),
                        null,
                        null,
                    )
                }
                primaryFile?.absolutePath ?: saveDir.absolutePath
            } else {
                var firstUri: String? = null
                val fs = torrentInfo.files()
                for (i in 0 until torrentInfo.numFiles()) {
                    if (selectedIndices.isNotEmpty() && i !in selectedIndices) continue
                    val localF = File(saveDir, fs.filePath(i))
                    if (localF.exists() && localF.length() > 0L) {
                        val mime = guessMimeForFileName(localF.name)
                        val resUri = MediaMuxerHelper.exportToDestination(
                            context = context,
                            sourceFile = localF,
                            fileName = localF.name,
                            mimeType = mime,
                            saveFolderUri = initial.saveFolderUri,
                            category = DownloadCategory.TORRENTS,
                        ).getOrThrow()
                        if (firstUri == null) firstUri = resUri
                    }
                }
                firstUri ?: saveDir.absolutePath
            }

            // Stop seeding in background so battery/data aren't drained unexpectedly after finish
            runCatching { sm.remove(activeHandle) }
            repository.dao.markCompleted(initial.id, exportedUri, finalSize)
            if (!canDirectPublic) {
                runCatching { saveDir.deleteRecursively() }
            }
            com.misterdownloadmanager.android.Transfers.postCompletion(context, initial.fileName, success = true)
        } catch (cancel: CancellationException) {
            runCatching {
                handle?.takeIf { it.isValid }?.let { h ->
                    h.saveResumeData()
                    h.pause()
                }
            }
            throw cancel
        } finally {
            activeDownloadHashes.remove(initial.id)
            resumeTargets.remove(hashHex)
        }
    }

    private fun resolveTorrentInfoForEntity(
        context: Context,
        sm: SessionManager,
        entity: DownloadEntity,
        transferDir: File,
    ): TorrentInfo {
        val cachedTorrent = File(transferDir, "source.torrent")
        if (cachedTorrent.exists() && cachedTorrent.length() > 0L) {
            return TorrentInfo(cachedTorrent)
        }
        val url = entity.url
        return when {
            url.startsWith("magnet:", ignoreCase = true) -> {
                val data = sm.fetchMagnet(url, 30, transferDir)
                    ?: throw IllegalStateException("Could not resolve magnet metadata (no peers responded yet)")
                cachedTorrent.writeBytes(data)
                TorrentInfo.bdecode(data)
            }
            url.startsWith("content://") -> {
                context.contentResolver.openInputStream(Uri.parse(url))?.use { input ->
                    FileOutputStream(cachedTorrent).use { out -> input.copyTo(out) }
                } ?: throw IllegalStateException("Cannot read .torrent URI")
                TorrentInfo(cachedTorrent)
            }
            else -> {
                val localFile = File(url)
                if (localFile.exists() && localFile.isFile) {
                    localFile.copyTo(cachedTorrent, overwrite = true)
                    TorrentInfo(cachedTorrent)
                } else {
                    throw IllegalStateException("Invalid torrent source: $url")
                }
            }
        }
    }

    private fun findPrimaryVideoFile(
        ti: TorrentInfo,
        saveDir: File,
        selectedIndices: Set<Int>,
    ): File? {
        val fs = ti.files()
        var best: File? = null
        var bestSize = -1L
        for (i in 0 until ti.numFiles()) {
            if (selectedIndices.isNotEmpty() && i !in selectedIndices) continue
            val name = fs.fileName(i)
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext in VIDEO_EXTS) {
                val sz = fs.fileSize(i)
                if (sz > bestSize) {
                    bestSize = sz
                    best = File(saveDir, fs.filePath(i))
                }
            }
        }
        return best
    }

    private fun findPrimaryCompletedFile(
        ti: TorrentInfo,
        saveDir: File,
        selectedIndices: Set<Int>,
    ): File? {
        findPrimaryVideoFile(ti, saveDir, selectedIndices)?.takeIf { it.exists() }?.let { return it }
        val fs = ti.files()
        var best: File? = null
        var bestSize = -1L
        for (i in 0 until ti.numFiles()) {
            if (selectedIndices.isNotEmpty() && i !in selectedIndices) continue
            val f = File(saveDir, fs.filePath(i))
            if (f.exists() && f.length() > bestSize) {
                bestSize = f.length()
                best = f
            }
        }
        return best
    }

    private fun guessMimeForFileName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> ContainerFormat.MP4.mimeType
            "mkv" -> ContainerFormat.MKV.mimeType
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}
