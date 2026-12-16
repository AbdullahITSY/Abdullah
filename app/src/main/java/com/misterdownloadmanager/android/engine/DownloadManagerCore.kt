package com.misterdownloadmanager.android.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.IntentCaptureParser
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.Transfers
import com.misterdownloadmanager.android.VdmEventBus
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadRepository
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.HeaderJsonCodec
import com.misterdownloadmanager.android.data.HlsSegmentEntity
import com.misterdownloadmanager.android.data.SettingsStore
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.VdmStorage
import kotlinx.coroutines.flow.first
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DownloadManagerCore private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settingsStore = SettingsStore(context)
    val repository = DownloadRepository(context)
    val ytDlpManager = YtDlpManager(context, settingsStore)

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val keyCache = ConcurrentHashMap<String, ByteArray>()

    val downloadsFlow: Flow<List<DownloadEntity>> = repository.downloadsFlow

    init {
        scope.launch {
            repository.ensureDefaultQueues()
            repository.reconcileInterruptedDownloads()
        }
    }

    fun startOrResume(downloadId: String) {
        if (activeJobs[downloadId]?.isActive == true) return
        val job = scope.launch {
            runDownloadTask(downloadId)
        }
        activeJobs[downloadId] = job
        job.invokeOnCompletion {
            activeJobs.remove(downloadId)
            scope.launch { dispatchNextQueued() }
        }
    }

    fun pause(downloadId: String) {
        scope.launch {
            ytDlpManager.cancelProcess(downloadId)
            activeJobs.remove(downloadId)?.cancel()
            val item = repository.dao.getById(downloadId)
            if (item != null && item.status != DownloadStatus.COMPLETED) {
                repository.dao.updateStatus(downloadId, DownloadStatus.PAUSED, null)
            }
            syncTransferNotificationState()
        }
    }

    fun pauseAll() {
        scope.launch {
            activeJobs.keys.toList().forEach { id ->
                ytDlpManager.cancelProcess(id)
                activeJobs.remove(id)?.cancel()
            }
            repository.dao.pauseAllActive()
            syncTransferNotificationState()
        }
    }

    fun resumeAll() {
        scope.launch {
            val all = repository.dao.getActiveOrQueued()
            all.forEach { startOrResume(it.id) }
        }
    }

    fun delete(downloadId: String) {
        scope.launch {
            ytDlpManager.cancelProcess(downloadId)
            activeJobs.remove(downloadId)?.cancel()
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
            val item = repository.dao.getById(downloadId) ?: return
            currentFileName = item.fileName
            val settings = settingsStore.snapshot()

            if (settings.wifiOnly && !isOnUnmeteredWifi()) {
                repository.dao.updateStatus(
                    downloadId,
                    DownloadStatus.PAUSED,
                    context.getString(R.string.waiting_wifi_error),
                )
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
            when (item.streamKind) {
                StreamKind.DIRECT -> executeDirectHttpRange(item, headers)
                StreamKind.HLS_M3U8 -> executeHlsM3u8(item, headers)
                StreamKind.YTDLP -> executeYtDlp(item, headers)
                StreamKind.TORRENT_MAGNET -> {
                    throw IllegalStateException(context.getString(R.string.torrent_engine_error))
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            val reason = err.localizedMessage?.takeIf { it.isNotBlank() }
                ?: err.message?.takeIf { it.isNotBlank() }
                ?: err.javaClass.simpleName
            runCatching {
                repository.dao.updateStatus(
                    downloadId,
                    DownloadStatus.FAILED,
                    reason,
                )
            }
            VdmEventBus.pendingNotice.value = context.getString(R.string.msg_download_failed_reason, reason)
            if (currentFileName.isNotEmpty()) {
                runCatching {
                    Transfers.postCompletion(context, currentFileName, success = false, message = reason)
                }
            }
        } finally {
            runCatching { syncTransferNotificationState() }
        }
    }

    private suspend fun executeDirectHttpRange(
        initial: DownloadEntity,
        headers: Map<String, String>,
    ) {
        val partFile = File(initial.localTempPath).apply { parentFile?.mkdirs() }
        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        val ifRange = initial.etag ?: initial.lastModified

        val request = HttpHeaderClient.buildRequest(
            url = initial.url,
            headers = headers,
            rangeStart = if (existingBytes > 0L) existingBytes else null,
            ifRange = if (existingBytes > 0L) ifRange else null,
        )

        HttpHeaderClient.okHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IllegalStateException("HTTP ${response.code}: ${response.message}")
            }

            val isPartial = response.code == 206
            val appendMode = isPartial && existingBytes > 0L
            if (!appendMode) {
                existingBytes = 0L
            }

            val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
            val contentRangeTotal = response.header("Content-Range")
                ?.substringAfter('/', "")
                ?.toLongOrNull()
            val totalBytes = when {
                contentRangeTotal != null -> contentRangeTotal
                isPartial && contentLength > 0L -> existingBytes + contentLength
                contentLength > 0L -> contentLength
                else -> -1L
            }

            val acceptRanges = isPartial || response.header("Accept-Ranges").equals("bytes", ignoreCase = true)
            val etag = response.header("ETag")
            val lastMod = response.header("Last-Modified")

            repository.dao.updateRangeMetadata(
                id = initial.id,
                acceptRanges = acceptRanges,
                etag = etag,
                lastModified = lastMod,
                totalBytes = totalBytes,
            )

            val body = response.body ?: throw IllegalStateException("Empty HTTP response body")
            val buffer = ByteArray(64 * 1024)
            var downloaded = existingBytes
            var windowBytes = 0L
            var windowStartMs = System.currentTimeMillis()
            var lastDbUpdateMs = windowStartMs
            var speedBps = 0L

            body.byteStream().use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    while (true) {
                        coroutineContextOrCheckCancelled()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        windowBytes += read

                        val now = System.currentTimeMillis()
                        val elapsedMs = now - windowStartMs
                        if (elapsedMs >= 500L) {
                            speedBps = (windowBytes * 1000L) / elapsedMs.coerceAtLeast(1L)
                            windowBytes = 0L
                            windowStartMs = now
                        }
                        if (now - lastDbUpdateMs >= 350L) {
                            val eta = if (totalBytes > downloaded && speedBps > 0L) {
                                (totalBytes - downloaded) / speedBps
                            } else -1L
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
                    output.flush()
                }
            }

            // Export completed file to Downloads/VDM/<Category> or chosen SAF folder
            val mime = initial.mimeType ?: initial.containerFormat.mimeType
            val category = VdmStorage.categorize(initial.fileName, mime, initial.streamKind)
            val exportedUri = MediaMuxerHelper.exportToDestination(
                context = context,
                sourceFile = partFile,
                fileName = initial.fileName,
                mimeType = mime,
                saveFolderUri = initial.saveFolderUri,
                category = category,
            ).getOrThrow()

            val finalSize = partFile.length()
            repository.dao.markCompleted(initial.id, exportedUri, finalSize)
            partFile.delete()
            Transfers.postCompletion(context, initial.fileName, success = true)
        }
    }

    private suspend fun executeHlsM3u8(
        initial: DownloadEntity,
        headers: Map<String, String>,
    ) {
        val workDir = File(initial.localTempPath).apply { mkdirs() }
        var segments = repository.dao.getSegments(initial.id)

        if (segments.isEmpty()) {
            val playlistText = fetchTextWithRetries(initial.url, headers)
            var parsed = HlsPlaylistParser.parse(initial.url, playlistText)
            var mediaPlaylistUrl = initial.url

            if (parsed is ParsedHlsPlaylist.Master) {
                val best = parsed.variants.firstOrNull()
                    ?: throw IllegalStateException("HLS master playlist contains no playable variants")
                mediaPlaylistUrl = best.url
                val mediaText = fetchTextWithRetries(mediaPlaylistUrl, headers)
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
        }

        val totalSegments = segments.size
        val completedCount = AtomicInteger(segments.count { it.completed && File(it.localPartPath).exists() })
        val totalBytesAcc = AtomicLong(segments.filter { it.completed }.sumOf { it.bytesDownloaded })

        // Fetch init segment once if present
        val initUrl = segments.firstOrNull { !it.initSegmentUrl.isNullOrBlank() }?.initSegmentUrl
        val initFile = if (initUrl != null) {
            val f = File(workDir, "init.mp4")
            if (!f.exists() || f.length() == 0L) {
                downloadBinaryWithRetries(initUrl, headers, -1L, -1L, f)
            }
            f
        } else null

        val pending = segments.filterNot { it.completed && File(it.localPartPath).exists() && File(it.localPartPath).length() > 0L }
        val startMs = System.currentTimeMillis()
        val semaphore = Semaphore(4)
        val lastUiPushMs = AtomicLong(startMs)

        coroutineScope {
            pending.map { seg ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        coroutineContextOrCheckCancelled()
                        val target = File(seg.localPartPath)
                        val tmp = File("${seg.localPartPath}.part")
                        downloadBinaryWithRetries(
                            url = seg.segmentUrl,
                            headers = headers,
                            byteOffset = seg.byteRangeOffset,
                            byteLength = seg.byteRangeLength,
                            outFile = tmp,
                        )

                        // Decrypt AES-128 if encrypted
                        if (!seg.keyUrl.isNullOrBlank()) {
                            val keyBytes = fetchAesKey(seg.keyUrl, headers)
                            val encrypted = tmp.readBytes()
                            val decrypted = decryptAes128Cbc(encrypted, keyBytes, seg.keyIvHex)
                            target.writeBytes(decrypted)
                            tmp.delete()
                        } else {
                            if (target.exists()) target.delete()
                            if (!tmp.renameTo(target)) {
                                tmp.copyTo(target, overwrite = true)
                                tmp.delete()
                            }
                        }

                        val segSize = target.length()
                        repository.dao.markSegmentCompleted(initial.id, seg.segmentIndex, segSize)
                        val done = completedCount.incrementAndGet()
                        val accBytes = totalBytesAcc.addAndGet(segSize)

                        val now = System.currentTimeMillis()
                        if (now - lastUiPushMs.get() >= 350L || done == totalSegments) {
                            lastUiPushMs.set(now)
                            val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.5)
                            val speedBps = (accBytes / elapsedSec).toLong()
                            val estTotal = if (done > 0) (accBytes * totalSegments) / done else -1L
                            val remainingSegs = (totalSegments - done).coerceAtLeast(0)
                            val avgSecPerSeg = elapsedSec / done.coerceAtLeast(1)
                            val eta = (remainingSegs * avgSecPerSeg).toLong()
                            repository.dao.updateProgress(
                                id = initial.id,
                                bytes = accBytes,
                                total = estTotal,
                                speed = speedBps,
                                eta = eta,
                                segDone = done,
                                segTotal = totalSegments,
                                now = now,
                            )
                            syncTransferNotificationState()
                        }
                    }
                }
            }.awaitAll()
        }

        // Mux segments to exact user-chosen filename + container (.mp4 or .mkv)
        coroutineContextOrCheckCancelled()
        repository.dao.updateStatus(initial.id, DownloadStatus.MUXING, null)
        syncTransferNotificationState()

        val orderedFiles = segments.sortedBy { it.segmentIndex }.map { File(it.localPartPath) }
        val muxedLocal = File(workDir, initial.fileName)
        MediaMuxerHelper.muxHlsSegments(
            context = context,
            segmentFiles = orderedFiles,
            initSegmentFile = initFile,
            outputFile = muxedLocal,
            container = initial.containerFormat,
        ).getOrThrow()

        val category = VdmStorage.categorize(initial.fileName, initial.containerFormat.mimeType, initial.streamKind)
        val exportedUri = MediaMuxerHelper.exportToDestination(
            context = context,
            sourceFile = muxedLocal,
            fileName = initial.fileName,
            mimeType = initial.containerFormat.mimeType,
            saveFolderUri = initial.saveFolderUri,
            category = category,
        ).getOrThrow()

        val finalSize = muxedLocal.length()
        repository.dao.markCompleted(initial.id, exportedUri, finalSize)
        repository.dao.deleteSegmentsForDownload(initial.id)
        workDir.deleteRecursively()
        Transfers.postCompletion(context, initial.fileName, success = true)
    }

    private suspend fun executeYtDlp(
        initial: DownloadEntity,
        headers: Map<String, String>,
    ) {
        ytDlpManager.ensureInitialized().getOrThrow()
        val workDir = File(initial.localTempPath).parentFile ?: File(context.filesDir, "transfers/${initial.id}")
        workDir.mkdirs()

        val produced = ytDlpManager.executeDownload(
            processId = initial.id,
            url = initial.url,
            outputDir = workDir,
            baseFileName = initial.fileName,
            container = initial.containerFormat,
            headers = headers,
        ) { percent, eta, _ ->
            scope.launch {
                val estTotal = if (producedLengthHint(workDir) > 0) producedLengthHint(workDir) else 100L
                val doneBytes = ((percent / 100f) * estTotal).toLong().coerceAtLeast(0L)
                repository.dao.updateProgress(
                    id = initial.id,
                    bytes = doneBytes,
                    total = estTotal,
                    speed = 0L,
                    eta = eta,
                    segDone = percent.toInt().coerceIn(0, 100),
                    segTotal = 100,
                )
            }
        }

        val category = VdmStorage.categorize(initial.fileName, initial.containerFormat.mimeType, initial.streamKind)
        val exportedUri = MediaMuxerHelper.exportToDestination(
            context = context,
            sourceFile = produced,
            fileName = initial.fileName,
            mimeType = initial.containerFormat.mimeType,
            saveFolderUri = initial.saveFolderUri,
            category = category,
        ).getOrThrow()

        repository.dao.markCompleted(initial.id, exportedUri, produced.length())
        workDir.deleteRecursively()
        Transfers.postCompletion(context, initial.fileName, success = true)
    }

    private fun producedLengthHint(dir: File): Long =
        dir.listFiles()?.sumOf { it.length() } ?: -1L

    private suspend fun fetchTextWithRetries(url: String, headers: Map<String, String>): String {
        var lastErr: Throwable? = null
        repeat(3) { attempt ->
            coroutineContextOrCheckCancelled()
            try {
                val req = HttpHeaderClient.buildRequest(url, headers)
                HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching playlist")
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
        byteOffset: Long,
        byteLength: Long,
        outFile: File,
    ) {
        var lastErr: Throwable? = null
        repeat(3) { attempt ->
            coroutineContextOrCheckCancelled()
            try {
                val customHeaders = if (byteOffset >= 0L && byteLength > 0L) {
                    headers + ("Range" to "bytes=$byteOffset-${byteOffset + byteLength - 1}")
                } else {
                    headers
                }
                val builder = HttpHeaderClient.buildRequest(url, customHeaders).newBuilder()
                if (byteOffset >= 0L && byteLength > 0L) {
                    builder.header("Range", "bytes=$byteOffset-${byteOffset + byteLength - 1}")
                }
                HttpHeaderClient.okHttp.newCall(builder.build()).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IllegalStateException("HTTP ${resp.code} fetching segment")
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty segment body")
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                    return
                }
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < 2) delay(500L * (attempt + 1))
            }
        }
        throw lastErr ?: IllegalStateException("Failed to fetch HLS segment")
    }

    private suspend fun fetchAesKey(keyUrl: String, headers: Map<String, String>): ByteArray {
        keyCache[keyUrl]?.let { return it }
        var lastErr: Throwable? = null
        repeat(3) { attempt ->
            coroutineContextOrCheckCancelled()
            try {
                val req = HttpHeaderClient.buildRequest(keyUrl, headers)
                HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching AES key")
                    val bytes = resp.body?.bytes() ?: throw IllegalStateException("Empty AES key")
                    keyCache[keyUrl] = bytes
                    return bytes
                }
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < 2) delay(400L * (attempt + 1))
            }
        }
        throw lastErr ?: IllegalStateException("Unable to fetch HLS decryption key")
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
        val names = active.map { it.fileName }
        val totalSpeed = active.sumOf { it.speedBytesPerSec }
        val totalDone = active.sumOf { it.bytesDownloaded }
        val totalKnown = active.filter { it.totalBytes > 0L }.sumOf { it.totalBytes }
        val permille = if (totalKnown > 0L) ((totalDone * 1000L) / totalKnown).toInt().coerceIn(0, 1000) else -1
        val line = buildString {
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
        @Volatile
        private var INSTANCE: DownloadManagerCore? = null

        fun getInstance(context: Context): DownloadManagerCore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DownloadManagerCore(context.applicationContext).also { INSTANCE = it }
            }
    }
}
