package com.misterdownloadmanager.android.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.Browser
import com.misterdownloadmanager.android.IntentCaptureParser
import com.misterdownloadmanager.android.Motion
import com.misterdownloadmanager.android.Opener
import com.misterdownloadmanager.android.ParsedCaptureRequest
import com.misterdownloadmanager.android.VdmEventBus
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.QueueEntity
import com.misterdownloadmanager.android.data.VdmSettings
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.YtDlpStatusState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Calendar

enum class VdmSectionTab {
    DOWNLOADS,
    QUEUES,
    SETTINGS,
}

enum class DownloadFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
}

data class VdmUiState(
    val downloads: List<DownloadEntity> = emptyList(),
    val queues: List<QueueEntity> = emptyList(),
    val settings: VdmSettings = VdmSettings(),
    val ytDlpState: YtDlpStatusState = YtDlpStatusState(),
    val selectedTab: VdmSectionTab = VdmSectionTab.DOWNLOADS,
    val filter: DownloadFilter = DownloadFilter.ALL,
    val searchQuery: String = "",
    val pendingCapture: ParsedCaptureRequest? = null,
    val showAddLinkDialog: Boolean = false,
    val renameTarget: DownloadEntity? = null,
    val snackbarMessage: String? = null,
)

private data class LocalUiSlice(
    val selectedTab: VdmSectionTab = VdmSectionTab.DOWNLOADS,
    val filter: DownloadFilter = DownloadFilter.ALL,
    val searchQuery: String = "",
    val showAddLinkDialog: Boolean = false,
    val renameTarget: DownloadEntity? = null,
    val snackbarMessage: String? = null,
)

class VdmViewModel(application: Application) : AndroidViewModel(application) {
    private val core = DownloadManagerCore.getInstance(application)
    private val localSlice = MutableStateFlow(LocalUiSlice())

    val uiState: StateFlow<VdmUiState> = combine(
        core.downloadsFlow,
        core.repository.queuesFlow,
        core.settingsStore.settingsFlow,
        core.ytDlpManager.state,
        VdmEventBus.pendingCapture,
        localSlice,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val downloads = values[0] as List<DownloadEntity>
        @Suppress("UNCHECKED_CAST")
        val queues = values[1] as List<QueueEntity>
        val settings = values[2] as VdmSettings
        val ytDlp = values[3] as YtDlpStatusState
        val pendingCapture = values[4] as ParsedCaptureRequest?
        val slice = values[5] as LocalUiSlice

        VdmUiState(
            downloads = downloads,
            queues = queues,
            settings = settings,
            ytDlpState = ytDlp,
            selectedTab = slice.selectedTab,
            filter = slice.filter,
            searchQuery = slice.searchQuery,
            pendingCapture = pendingCapture,
            showAddLinkDialog = slice.showAddLinkDialog,
            renameTarget = slice.renameTarget,
            snackbarMessage = slice.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VdmUiState(),
    )

    init {
        viewModelScope.launch {
            core.ytDlpManager.ensureInitialized()
        }
        viewModelScope.launch {
            VdmEventBus.requestedTab.collect { tab ->
                when (tab) {
                    "downloads" -> selectTab(VdmSectionTab.DOWNLOADS)
                    "queues" -> selectTab(VdmSectionTab.QUEUES)
                    "settings" -> selectTab(VdmSectionTab.SETTINGS)
                }
                if (tab != null) VdmEventBus.requestedTab.value = null
            }
        }
        viewModelScope.launch {
            core.settingsStore.settingsFlow.collect { s ->
                getApplication<Application>()
                    .getSharedPreferences("vdm_ui_cache", Context.MODE_PRIVATE)
                    .edit()
                    .putString("theme_mode", s.themeMode)
                    .apply()
            }
        }
    }

    fun selectTab(tab: VdmSectionTab) {
        localSlice.value = localSlice.value.copy(selectedTab = tab)
    }

    fun setFilter(filter: DownloadFilter) {
        localSlice.value = localSlice.value.copy(filter = filter)
    }

    fun setSearchQuery(query: String) {
        localSlice.value = localSlice.value.copy(searchQuery = query)
    }

    fun openAddLinkDialog() {
        localSlice.value = localSlice.value.copy(showAddLinkDialog = true)
    }

    fun closeAddLinkDialog() {
        localSlice.value = localSlice.value.copy(showAddLinkDialog = false)
    }

    fun openRenameDialog(item: DownloadEntity) {
        localSlice.value = localSlice.value.copy(renameTarget = item)
    }

    fun closeRenameDialog() {
        localSlice.value = localSlice.value.copy(renameTarget = null)
    }

    fun clearSnackbar() {
        localSlice.value = localSlice.value.copy(snackbarMessage = null)
    }

    fun postMessage(msg: String) {
        localSlice.value = localSlice.value.copy(snackbarMessage = msg)
    }

    fun handleIncomingIntent(context: Context, intent: Intent?) {
        if (intent == null) return
        if (intent.action == Alarms.ACTION_START_QUEUE) {
            val queue = intent.getStringExtra(Alarms.EXTRA_QUEUE)
            intent.action = Intent.ACTION_MAIN
            if (queue != null && Alarms.dueQueue(context, queue)) {
                Alarms.clearNotice(context)
                core.startQueue(queue)
                selectTab(VdmSectionTab.QUEUES)
                postMessage("Started scheduled queue")
            }
            return
        }
        if (intent.getBooleanExtra(Browser.EXTRA_OPEN, false)) {
            intent.removeExtra(Browser.EXTRA_OPEN)
            Browser.open(context, intent.getStringExtra(Browser.EXTRA_URL), Motion.SECTION)
            return
        }

        val preferred = uiState.value.settings.defaultContainer
        val parsed = IntentCaptureParser.parseFromIntent(intent, preferred) ?: return
        if (parsed.isBrowserPageOnly) {
            Browser.open(context, parsed.url, Motion.PUSH)
        } else {
            // Always show Capture Dialog for FaselHD & downloadable links so user can verify/edit name & MP4/MKV
            VdmEventBus.pendingCapture.value = parsed
            selectTab(VdmSectionTab.DOWNLOADS)
        }
    }

    fun submitManualUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return
        val normalized = if (!trimmed.contains("://") && !trimmed.startsWith("magnet:", ignoreCase = true)) {
            "https://$trimmed"
        } else {
            trimmed
        }
        val parsed = IntentCaptureParser.parseFields(
            url = normalized,
            preferredContainer = uiState.value.settings.defaultContainer,
            hasExplicitDownloadExtras = true,
        )
        localSlice.value = localSlice.value.copy(showAddLinkDialog = false)
        VdmEventBus.pendingCapture.value = parsed
    }

    fun confirmCapture(
        capture: ParsedCaptureRequest,
        editedName: String,
        container: ContainerFormat,
        saveFolderUri: String?,
        saveDisplayPath: String,
        startPaused: Boolean,
        queueId: String = "main",
    ) {
        viewModelScope.launch {
            val finalFileName = IntentCaptureParser.buildFinalFileName(
                baseOrRawTitle = editedName.ifBlank { capture.sanitizedBaseTitle },
                url = capture.url,
                streamKind = capture.streamKind,
                container = container,
                hasExplicitTitle = true,
            )
            val entity = core.repository.createDownloadFromCapture(
                capture = capture,
                editedFileName = finalFileName,
                containerFormat = container,
                saveFolderUri = saveFolderUri,
                saveDisplayPath = saveDisplayPath,
                queueId = queueId,
                startPaused = startPaused,
            )
            VdmEventBus.pendingCapture.value = null
            if (!startPaused) {
                core.startOrResume(entity.id)
                postMessage("Started $finalFileName")
            } else {
                postMessage("Queued $finalFileName (paused)")
            }
        }
    }

    fun dismissCapture() {
        VdmEventBus.pendingCapture.value = null
    }

    fun pauseDownload(id: String) = core.pause(id)
    fun resumeDownload(id: String) = core.startOrResume(id)
    fun deleteDownload(id: String) = core.delete(id)
    fun pauseAll() = core.pauseAll()
    fun resumeAll() = core.resumeAll()

    fun clearCompleted() {
        viewModelScope.launch {
            core.repository.dao.clearCompleted()
            postMessage("Cleared finished downloads")
        }
    }

    fun renameDownload(item: DownloadEntity, newTitle: String, container: ContainerFormat) {
        core.renameAndSwitchContainer(item.id, newTitle, container)
        closeRenameDialog()
        postMessage("Updated download")
    }

    fun openFile(context: Context, item: DownloadEntity) {
        val target = item.outputUri ?: return
        runCatching { Opener.open(context, "view", target) }
            .onFailure { postMessage(it.message ?: "No app found to open this file") }
    }

    fun shareFile(context: Context, item: DownloadEntity) {
        val target = item.outputUri ?: return
        runCatching { Opener.open(context, "share", target) }
            .onFailure { postMessage(it.message ?: "Unable to share file") }
    }

    fun openSaveFolder(context: Context, item: DownloadEntity) {
        val target = item.saveFolderUri ?: item.outputUri ?: ""
        runCatching { Opener.open(context, "folder", target) }
            .onFailure { postMessage("Open Downloads app to browse VDM folder") }
    }

    fun openBrowser(context: Context, url: String? = null) {
        Browser.open(context, url, Motion.SECTION)
    }

    fun openBrowserSettings(context: Context) {
        Browser.call(context, "settings", null, null)
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { core.settingsStore.setThemeMode(mode) }
    }

    fun setDefaultContainer(format: ContainerFormat) {
        viewModelScope.launch { core.settingsStore.setDefaultContainer(format) }
    }

    fun setMaxConcurrent(count: Int) {
        viewModelScope.launch {
            core.settingsStore.setMaxConcurrent(count)
            core.dispatchNextQueued()
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { core.settingsStore.setWifiOnly(enabled) }
    }

    fun setUpdateChannel(channel: String) {
        viewModelScope.launch { core.settingsStore.setUpdateChannel(channel) }
    }

    fun updateSaveFolderFromSaf(context: Context, treeUri: Uri?) {
        if (treeUri == null) return
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val label = extractFriendlyFolderName(treeUri)
        viewModelScope.launch {
            core.settingsStore.setSaveFolder(treeUri.toString(), label)
            postMessage("Save path: $label")
        }
    }

    fun resetSaveFolderToDefault() {
        viewModelScope.launch {
            core.settingsStore.setSaveFolder(null, "Downloads/VDM")
            postMessage("Reset save path to Downloads/VDM")
        }
    }

    fun installOrUpdateYtDlp() {
        viewModelScope.launch {
            val channel = uiState.value.settings.updateChannel
            val res = core.ytDlpManager.installOrUpdate(channel)
            res.onSuccess { postMessage(it) }
                .onFailure { postMessage(it.message ?: "yt-dlp update failed") }
        }
    }

    fun startQueue(queueId: String) {
        core.startQueue(queueId)
    }

    fun stopQueue(queueId: String) {
        core.stopQueue(queueId)
    }

    fun toggleQueueSchedule(context: Context, queue: QueueEntity, enabled: Boolean, hour: Int, minute: Int) {
        viewModelScope.launch {
            val nextStartEpochSec = if (enabled) computeNextAlarmEpochSeconds(hour, minute) else 0L
            val updated = queue.copy(
                startEnabled = enabled,
                startHour = hour,
                startMinute = minute,
                nextStartEpochMs = nextStartEpochSec * 1000L,
            )
            core.repository.dao.upsertQueue(updated)

            if (enabled) {
                val atSec = (nextStartEpochSec - 60L).coerceAtLeast(System.currentTimeMillis() / 1000 + 5)
                val words = JSONObject()
                    .put("waiting", "Waiting for ${queue.name}")
                    .put("due_title", "${queue.name} scheduled")
                    .put("due_text", "Tap to start scheduled downloads")
                    .toString()
                val mode = Alarms.wakeAt(context, "$atSec,$nextStartEpochSec", queue.id, words)
                postMessage("Scheduled ${queue.name} for %02d:%02d ($mode)".format(hour, minute))
            } else {
                Alarms.wakeAt(context, null, null, null)
                postMessage("Schedule disabled for ${queue.name}")
            }
        }
    }

    private fun computeNextAlarmEpochSeconds(hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis() + 5_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis / 1000L
    }

    private fun extractFriendlyFolderName(treeUri: Uri): String {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val inside = docId.substringAfter(':', docId)
            inside.ifBlank { "Selected Folder" }
        }.getOrDefault("Selected Folder")
    }
}
