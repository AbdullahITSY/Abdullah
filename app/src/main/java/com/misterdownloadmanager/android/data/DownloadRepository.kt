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
    ): DownloadEntity {
        val id = UUID.randomUUID().toString()
        val tempRoot = File(context.filesDir, "transfers/$id").apply { mkdirs() }
        val localTemp = if (capture.streamKind == StreamKind.HLS_M3U8) {
            tempRoot.absolutePath
        } else {
            File(tempRoot, "payload.part").absolutePath
        }

        val entity = DownloadEntity(
            id = id,
            url = capture.url,
            fileName = editedFileName,
            displayTitle = editedFileName.substringBeforeLast('.').ifBlank { editedFileName },
            saveFolderUri = saveFolderUri,
            saveDisplayPath = saveDisplayPath,
            localTempPath = localTemp,
            mimeType = capture.mimeType,
            streamKind = capture.streamKind,
            containerFormat = containerFormat,
            headersJson = HeaderJsonCodec.encode(capture.headers),
            secureUri = capture.secureUri,
            status = if (startPaused) DownloadStatus.PAUSED else DownloadStatus.QUEUED,
            queueId = queueId,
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
        }
    }
}
