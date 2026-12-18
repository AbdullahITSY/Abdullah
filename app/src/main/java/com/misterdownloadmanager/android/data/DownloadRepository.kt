package com.misterdownloadmanager.android.data

import android.content.Context
import com.misterdownloadmanager.android.ParsedCaptureRequest
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.UUID

class DownloadRepository(private val context: Context) {
    private val db = VdmDatabase.getInstance(context)
    val dao: DownloadDao = db.downloadDao()

    val downloadsFlow: Flow<List<DownloadEntity>> = dao.observeAll()
    val queuesFlow: Flow<List<QueueEntity>> = dao.observeQueues()

    suspend fun ensureDefaultQueues() {
        if (dao.getQueue("main") == null) {
            dao.upsertQueue(
                QueueEntity(
                    id = "main",
                    name = "Main Queue",
                    maxConcurrent = 3,
                )
            )
        }
        if (dao.getQueue("scheduled") == null) {
            dao.upsertQueue(
                QueueEntity(
                    id = "scheduled",
                    name = "Night Schedule",
                    maxConcurrent = 2,
                    startEnabled = false,
                    startHour = 2,
                    startMinute = 0,
                    stopEnabled = false,
                    stopHour = 7,
                    stopMinute = 0,
                )
            )
        }
    }

    /**
     * Reconciles interrupted `RUNNING`/`MUXING` rows back to `PAUSED` on cold startup so that
     * partial files and HLS segment progress can be resumed cleanly.
     */
    suspend fun reconcileInterruptedDownloads() {
        dao.getCurrentlyRunning().forEach { item ->
            dao.updateStatus(item.id, DownloadStatus.PAUSED, errorMessage = null)
        }
    }

    suspend fun createDownloadFromCapture(
        capture: ParsedCaptureRequest,
        editedFileName: String,
        containerFormat: ContainerFormat,
        saveFolderUri: String?,
        saveDisplayPath: String,
        queueId: String = "main",
        startPaused: Boolean = false,
        ytDlpFormatId: String? = null,
        ytDlpAudioOnlyExt: String? = null,
        ytDlpSubtitleLang: String? = null,
        ytDlpEmbedSubtitles: Boolean = false,
        torrentSequential: Boolean = false,
        torrentSelectedFilesJson: String = "[]",
    ): DownloadEntity {
        val id = UUID.randomUUID().toString()
        val tempRoot = File(context.filesDir, "transfers/$id").apply { mkdirs() }
        val category = VdmStorage.categorize(
            fileName = editedFileName,
            mimeType = capture.mimeType,
            streamKind = capture.streamKind,
            url = capture.url,
            headers = capture.headers,
            sourceApp = capture.sourceApp,
        )

        val localTemp = when {
            capture.streamKind == StreamKind.HLS_M3U8 || capture.streamKind == StreamKind.TORRENT_MAGNET ->
                tempRoot.absolutePath
            capture.streamKind == StreamKind.DIRECT &&
                saveFolderUri.isNullOrBlank() &&
                VdmStorage.canDirectWritePublicDownloads(context) &&
                VdmStorage.ensureVdmFoldersExist(context) -> {
                val destDir = VdmStorage.publicCategoryDir(category).apply { mkdirs() }
                File(destDir, "$editedFileName.part").absolutePath
            }
            else -> File(tempRoot, "payload.part").absolutePath
        }

        val entity = DownloadEntity(
            id = id,
            url = capture.url,
            fileName = editedFileName,
            displayTitle = editedFileName.substringBeforeLast('.').ifBlank { editedFileName },
            saveFolderUri = saveFolderUri,
            saveDisplayPath = saveDisplayPath,
            localTempPath = localTemp,
            partialFilePath = if (capture.streamKind == StreamKind.DIRECT) localTemp else null,
            mimeType = capture.mimeType,
            streamKind = capture.streamKind,
            containerFormat = containerFormat,
            headersJson = HeaderJsonCodec.encode(capture.headers),
            secureUri = capture.secureUri,
            status = if (startPaused) DownloadStatus.PAUSED else DownloadStatus.QUEUED,
            queueId = queueId,
            sourceApp = capture.sourceApp,
            ytDlpFormatId = ytDlpFormatId,
            ytDlpAudioOnlyExt = ytDlpAudioOnlyExt,
            ytDlpSubtitleLang = ytDlpSubtitleLang,
            ytDlpEmbedSubtitles = ytDlpEmbedSubtitles,
            torrentSequential = torrentSequential,
            torrentSelectedFilesJson = torrentSelectedFilesJson,
        )
        dao.upsert(entity)
        return entity
    }

    suspend fun deleteDownloadAndCleanup(id: String) {
        val item = dao.getById(id)
        dao.deleteSegmentsForDownload(id)
        dao.deleteById(id)
        if (item != null) {
            val dir = File(context.filesDir, "transfers/$id")
            if (dir.exists()) dir.deleteRecursively()
            runCatching {
                val temp = File(item.localTempPath)
                if (temp.isFile && temp.name.endsWith(".part") && temp.exists()) {
                    temp.delete()
                }
                val partial = item.partialFilePath?.let { File(it) }
                if (partial != null && partial.isFile && partial.exists()) {
                    partial.delete()
                    android.media.MediaScannerConnection.scanFile(
                        context,
                        arrayOf(partial.absolutePath),
                        null,
                        null,
                    )
                }
                val chunkMeta = File("${item.localTempPath}.chunks.json")
                if (chunkMeta.exists()) chunkMeta.delete()
            }
        }
    }
}
