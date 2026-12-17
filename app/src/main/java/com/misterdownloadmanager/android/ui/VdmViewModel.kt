package com.misterdownloadmanager.android.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.Browser
import com.misterdownloadmanager.android.IntentCaptureParser
import com.misterdownloadmanager.android.Motion
import com.misterdownloadmanager.android.Opener
import com.misterdownloadmanager.android.ParsedCaptureRequest
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.VdmEventBus
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.HeaderJsonCodec
import com.misterdownloadmanager.android.data.QueueEntity
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.VdmSettings
import com.misterdownloadmanager.android.data.VdmStorage
import com.misterdownloadmanager.android.data.hasPlayableLocalSource
import com.misterdownloadmanager.android.data.isPlayableVideo
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.MediaAnalysisResult
import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.engine.YtDlpCookieManager
import com.misterdownloadmanager.android.engine.YtDlpStatusState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

enum class VdmSectionTab {
    DOWNLOADS,
    QUEUES,
    SETTINGS,
}

enum class DownloadFilter(@StringRes val labelRes: Int) {
    ALL(R.string.filter_all),
    ACTIVE(R.string.filter_active),
    PAUSED(R.string.filter_paused),
    COMPLETED(R.string.filter_completed),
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
    val analysisCapture: ParsedCaptureRequest? = null,
    val isAnalyzing: Boolean = false,
    val analysisResult: MediaAnalysisResult? = null,
    val analysisError: String? = null,
    val showAddLinkDialog: Boolean = false,
    val renameTarget: DownloadEntity? = null,
    val selectedDownloadId: String? = null,
    val showErrorLogSheet: Boolean = false,
    val snackbarMessage: String? = null,
)

private data class AnalysisSlice(
    val capture: ParsedCaptureRequest? = null,
    val isAnalyzing: Boolean = false,
    val result: MediaAnalysisResult? = null,
    val error: String? = null,
)

private data class LocalUiSlice(
    val selectedTab: VdmSectionTab = VdmSectionTab.DOWNLOADS,
    val filter: DownloadFilter = DownloadFilter.ALL,
    val searchQuery: String = "",
    val showAddLinkDialog: Boolean = false,
    val renameTarget: DownloadEntity? = null,
    val selectedDownloadId: String? = null,
    val showErrorLogSheet: Boolean = false,
    val snackbarMessage: String? = null,
)

class VdmViewModel(application: Application) : AndroidViewModel(application) {
    private val core = DownloadManagerCore.getInstance(application)
    private val localSlice = MutableStateFlow(LocalUiSlice())
    private val analysisSlice = MutableStateFlow(AnalysisSlice())
    private var analysisJob: Job? = null

    val uiState: StateFlow<VdmUiState> = combine(
        core.downloadsFlow,
        core.liveMetricsFlow,
        core.repository.queuesFlow,
        core.settingsStore.settingsFlow,
        core.ytDlpManager.state,
        VdmEventBus.pendingCapture,
        localSlice,
        analysisSlice,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val rawDownloads = values[0] as List<DownloadEntity>
        @Suppress("UNCHECKED_CAST")
        val liveMap = values[1] as Map<String, com.misterdownloadmanager.android.engine.LiveTransferMetrics>
        @Suppress("UNCHECKED_CAST")
        val queues = values[2] as List<QueueEntity>
        val settings = values[3] as VdmSettings
        val ytDlp = values[4] as YtDlpStatusState
        val pendingCapture = values[5] as ParsedCaptureRequest?
        val slice = values[6] as LocalUiSlice
        val analysis = values[7] as AnalysisSlice

        val mergedDownloads = if (liveMap.isEmpty()) {
            rawDownloads
        } else {
            rawDownloads.map { item ->
                val live = liveMap[item.id]
                if (live != null && item.status == com.misterdownloadmanager.android.data.DownloadStatus.RUNNING) {
                    item.copy(
                        bytesDownloaded = maxOf(item.bytesDownloaded, live.bytesDownloaded),
                        totalBytes = if (live.totalBytes > 0L) live.totalBytes else item.totalBytes,
                        speedBytesPerSec = live.speedBytesPerSec,
                        etaSeconds = live.etaSeconds,
                        segmentsDone = maxOf(item.segmentsDone, live.segmentsDone),
                        segmentsTotal = maxOf(item.segmentsTotal, live.segmentsTotal),
                        totalDurationMs = maxOf(item.totalDurationMs, live.totalDurationMs),
                        downloadedDurationMs = maxOf(item.downloadedDurationMs, live.downloadedDurationMs),
                        activeThreads = if (live.activeThreads > 0) live.activeThreads else item.activeThreads,
                    )
                } else {
                    item
                }
            }
        }

        VdmUiState(
            downloads = mergedDownloads,
            queues = queues,
            settings = settings,
            ytDlpState = ytDlp,
            selectedTab = slice.selectedTab,
            filter = slice.filter,
            searchQuery = slice.searchQuery,
            pendingCapture = pendingCapture,
            analysisCapture = analysis.capture,
            isAnalyzing = analysis.isAnalyzing,
            analysisResult = analysis.result,
            analysisError = analysis.error,
            showAddLinkDialog = slice.showAddLinkDialog,
            renameTarget = slice.renameTarget,
            selectedDownloadId = slice.selectedDownloadId,
            showErrorLogSheet = slice.showErrorLogSheet,
            snackbarMessage = slice.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VdmUiState(),
    )

    private fun appContext(): Application = getApplication()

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
            VdmEventBus.pendingAnalysis.collect { capture ->
                if (capture != null) {
                    VdmEventBus.pendingAnalysis.value = null
                    startYtDlpAnalysis(capture)
                }
            }
        }
        viewModelScope.launch {
            VdmEventBus.pendingNotice.collect { notice ->
                if (!notice.isNullOrBlank()) {
                    postMessage(notice)
                    VdmEventBus.pendingNotice.value = null
                }
            }
        }
        viewModelScope.launch {
            core.settingsStore.settingsFlow.collect { s ->
                appContext()
                    .getSharedPreferences("vdm_ui_cache", Context.MODE_PRIVATE)
                    .edit()
                    .putString("theme_mode", s.themeMode)
                    .putString("language_mode", s.languageMode)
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

    fun openErrorLogSheet() {
        localSlice.value = localSlice.value.copy(showErrorLogSheet = true)
    }

    fun closeErrorLogSheet() {
        localSlice.value = localSlice.value.copy(showErrorLogSheet = false)
    }

    fun selectDownload(item: DownloadEntity?) {
        localSlice.value = localSlice.value.copy(selectedDownloadId = item?.id)
    }

    fun clearSnackbar() {
        localSlice.value = localSlice.value.copy(snackbarMessage = null)
    }

    fun postMessage(msg: String) {
        localSlice.value = localSlice.value.copy(snackbarMessage = msg)
    }

    fun handleIncomingIntent(context: Context, intent: Intent?, referrerHost: String? = null) {
        if (intent == null) return
        if (intent.action == Alarms.ACTION_START_QUEUE) {
            val queue = intent.getStringExtra(Alarms.EXTRA_QUEUE)
            intent.action = Intent.ACTION_MAIN
            if (queue != null && Alarms.dueQueue(context, queue)) {
                Alarms.clearNotice(context)
                core.startQueue(queue)
                selectTab(VdmSectionTab.QUEUES)
                postMessage(appContext().getString(R.string.msg_started_scheduled_queue))
            }
            return
        }
        if (intent.getBooleanExtra(Browser.EXTRA_OPEN, false)) {
            intent.removeExtra(Browser.EXTRA_OPEN)
            Browser.open(context, intent.getStringExtra(Browser.EXTRA_URL), Motion.SECTION)
            return
        }

        val preferred = uiState.value.settings.defaultContainer
        val rawParsed = IntentCaptureParser.parseFromIntent(intent, preferred) ?: return
        val parsed = rawParsed.copy(sourceApp = referrerHost ?: rawParsed.sourceApp)

        if (parsed.isBrowserPageOnly) {
            Browser.open(context, parsed.url, Motion.PUSH)
        } else if (parsed.streamKind == StreamKind.YTDLP) {
            selectTab(VdmSectionTab.DOWNLOADS)
            startYtDlpAnalysis(parsed)
        } else {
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
        if (parsed.streamKind == StreamKind.YTDLP) {
            startYtDlpAnalysis(parsed)
        } else {
            VdmEventBus.pendingCapture.value = parsed
        }
    }

    fun startYtDlpAnalysis(capture: ParsedCaptureRequest) {
        analysisJob?.cancel()
        analysisSlice.value = AnalysisSlice(
            capture = capture,
            isAnalyzing = true,
            result = null,
            error = null,
        )
        analysisJob = viewModelScope.launch {
            try {
                val defaultUa = uiState.value.settings.resolvedUserAgent()
                val res = core.ytDlpManager.analyzeUrl(capture.url, capture.headers, defaultUa)
                res.onSuccess { info ->
                    analysisSlice.value = AnalysisSlice(
                        capture = capture,
                        isAnalyzing = false,
                        result = info,
                        error = null,
                    )
                }.onFailure { err ->
                    analysisSlice.value = AnalysisSlice(
                        capture = capture,
                        isAnalyzing = false,
                        result = null,
                        error = err.localizedMessage ?: err.message ?: appContext().getString(R.string.ytdlp_init_failed),
                    )
                }
            } catch (t: Throwable) {
                if (t is CancellationException && t !is TimeoutCancellationException) throw t
                VdmLogger.error(appContext(), "ANALYZE", "Unhandled analyzer error", t)
                analysisSlice.value = AnalysisSlice(
                    capture = capture,
                    isAnalyzing = false,
                    result = null,
                    error = t.localizedMessage ?: t.message ?: appContext().getString(R.string.ytdlp_init_failed),
                )
            }
        }
    }

    fun retryYtDlpAnalysis() {
        val current = analysisSlice.value.capture ?: return
        startYtDlpAnalysis(current)
    }

    fun fallbackAnalysisToCapture() {
        val current = analysisSlice.value.capture
        analysisJob?.cancel()
        analysisSlice.value = AnalysisSlice()
        if (current != null) {
            val fallbackKind = if (current.streamKind == StreamKind.YTDLP) StreamKind.DIRECT else current.streamKind
            val fallbackName = IntentCaptureParser.buildFinalFileName(
                baseOrRawTitle = current.sanitizedBaseTitle,
                url = current.url,
                streamKind = fallbackKind,
                container = current.defaultContainer,
                hasExplicitTitle = current.rawTitle != null,
            )
            VdmEventBus.pendingCapture.value = current.copy(
                streamKind = fallbackKind,
                resolvedFileName = fallbackName,
                mimeType = if (fallbackKind == StreamKind.DIRECT && current.mimeType == "text/html") null else current.mimeType,
            )
        }
    }

    fun dismissAnalysis() {
        analysisJob?.cancel()
        analysisSlice.value = AnalysisSlice()
    }

    fun confirmYtDlpSelection(
        capture: ParsedCaptureRequest,
        editedName: String,
        container: ContainerFormat,
        saveFolderUri: String?,
        saveDisplayPath: String,
        startPaused: Boolean,
        queueId: String,
        formatId: String?,
        audioOnlyExt: String?,
        subtitleLang: String?,
        embedSubs: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                val baseTitle = IntentCaptureParser.sanitizeFileName(editedName.ifBlank { capture.sanitizedBaseTitle })
                val ext = audioOnlyExt?.takeIf { it.isNotBlank() } ?: container.extension
                val finalFileName = "$baseTitle.$ext"
                val resolvedPath = if (saveFolderUri.isNullOrBlank()) {
                    val category = VdmStorage.categorize(
                        fileName = finalFileName,
                        mimeType = capture.mimeType,
                        streamKind = capture.streamKind,
                        url = capture.url,
                        headers = capture.headers,
                        sourceApp = capture.sourceApp,
                    )
                    VdmStorage.defaultDisplayPathFor(category)
                } else {
                    saveDisplayPath
                }

                val entity = core.repository.createDownloadFromCapture(
                    capture = capture,
                    editedFileName = finalFileName,
                    containerFormat = container,
                    saveFolderUri = saveFolderUri,
                    saveDisplayPath = resolvedPath,
                    queueId = queueId,
                    startPaused = startPaused,
                    ytDlpFormatId = formatId,
                    ytDlpAudioOnlyExt = audioOnlyExt,
                    ytDlpSubtitleLang = subtitleLang,
                    ytDlpEmbedSubtitles = embedSubs,
                )
                analysisSlice.value = AnalysisSlice()
                if (!startPaused) {
                    core.startOrResume(entity.id)
                    postMessage(appContext().getString(R.string.msg_started_download, finalFileName))
                } else {
                    postMessage(appContext().getString(R.string.msg_queued_paused, finalFileName))
                }
            }.onFailure { err ->
                val reason = err.localizedMessage ?: err.message ?: err.javaClass.simpleName
                postMessage(appContext().getString(R.string.msg_download_failed_reason, reason))
            }
        }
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
            runCatching {
                val finalFileName = IntentCaptureParser.buildFinalFileName(
                    baseOrRawTitle = editedName.ifBlank { capture.sanitizedBaseTitle },
                    url = capture.url,
                    streamKind = capture.streamKind,
                    container = container,
                    hasExplicitTitle = true,
                )
                val resolvedPath = if (saveFolderUri.isNullOrBlank()) {
                    val category = VdmStorage.categorize(
                        fileName = finalFileName,
                        mimeType = capture.mimeType,
                        streamKind = capture.streamKind,
                        url = capture.url,
                        headers = capture.headers,
                        sourceApp = capture.sourceApp,
                    )
                    VdmStorage.defaultDisplayPathFor(category)
                } else {
                    saveDisplayPath
                }
                val entity = core.repository.createDownloadFromCapture(
                    capture = capture,
                    editedFileName = finalFileName,
                    containerFormat = container,
                    saveFolderUri = saveFolderUri,
                    saveDisplayPath = resolvedPath,
                    queueId = queueId,
                    startPaused = startPaused,
                )
                VdmEventBus.pendingCapture.value = null
                if (!startPaused) {
                    core.startOrResume(entity.id)
                    postMessage(appContext().getString(R.string.msg_started_download, finalFileName))
                } else {
                    postMessage(appContext().getString(R.string.msg_queued_paused, finalFileName))
                }
            }.onFailure { err ->
                val reason = err.localizedMessage ?: err.message ?: err.javaClass.simpleName
                postMessage(appContext().getString(R.string.msg_download_failed_reason, reason))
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
            postMessage(appContext().getString(R.string.msg_cleared_completed))
        }
    }

    fun renameDownload(item: DownloadEntity, newTitle: String, container: ContainerFormat) {
        core.renameAndSwitchContainer(item.id, newTitle, container)
        closeRenameDialog()
        postMessage(appContext().getString(R.string.msg_updated_download))
    }

    fun openFile(context: Context, item: DownloadEntity) {
        if (item.isPlayableVideo() && item.hasPlayableLocalSource()) {
            watchInPlayer(context, item)
            return
        }
        openFileExternally(context, item, useChooser = false)
    }

    fun watchInPlayer(context: Context, item: DownloadEntity) {
        val partialReady = item.partialFilePath?.takeIf { path ->
            runCatching { File(path).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
        }
        val target = if (item.status == com.misterdownloadmanager.android.data.DownloadStatus.COMPLETED) {
            item.outputUri ?: partialReady
        } else {
            partialReady ?: item.outputUri
        }
        if (target == null) {
            postMessage(appContext().getString(R.string.msg_partial_not_ready))
            return
        }
        if (item.isPlayableVideo()) {
            com.misterdownloadmanager.android.ui.player.PlayerActivity.launch(context, item, target)
        } else {
            runCatching { Opener.open(context, "view", target) }
                .onFailure { postMessage(it.message ?: appContext().getString(R.string.msg_no_app_open)) }
        }
    }

    fun openFileExternally(context: Context, item: DownloadEntity, useChooser: Boolean = true) {
        val partialReady = item.partialFilePath?.takeIf { path ->
            runCatching { File(path).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
        }
        val target = item.outputUri ?: partialReady
        if (target == null) {
            postMessage(appContext().getString(R.string.msg_partial_not_ready))
            return
        }
        runCatching { Opener.open(context, if (useChooser) "chooser" else "view", target) }
            .onFailure { postMessage(it.message ?: appContext().getString(R.string.msg_no_app_open)) }
    }

    fun refreshDownloadLink(id: String, newUrl: String, referer: String?) {
        viewModelScope.launch {
            val item = core.repository.dao.getById(id) ?: return@launch
            val headers = HeaderJsonCodec.decode(item.headersJson).toMutableMap()
            if (!referer.isNullOrBlank()) {
                headers["Referer"] = referer
            }
            core.repository.dao.updateSourceUrlAndHeaders(
                id = id,
                url = newUrl,
                headersJson = HeaderJsonCodec.encode(headers),
            )
            postMessage(appContext().getString(R.string.msg_link_refreshed))
        }
    }

    fun shareFile(context: Context, item: DownloadEntity) {
        val target = item.outputUri ?: return
        runCatching { Opener.open(context, "share", target) }
            .onFailure { postMessage(it.message ?: appContext().getString(R.string.msg_unable_share)) }
    }

    fun openSaveFolder(context: Context, item: DownloadEntity) {
        val target = item.saveFolderUri ?: item.outputUri ?: item.partialFilePath ?: ""
        runCatching { Opener.open(context, "folder", target) }
            .onFailure { postMessage(appContext().getString(R.string.msg_open_downloads_hint)) }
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

    fun setLanguageMode(mode: String) {
        viewModelScope.launch {
            core.settingsStore.setLanguageMode(mode)
            val locales = when (mode) {
                "en" -> LocaleListCompat.forLanguageTags("en")
                "ar" -> LocaleListCompat.forLanguageTags("ar")
                else -> LocaleListCompat.getEmptyLocaleList()
            }
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }

    fun markStoragePromptShown() {
        viewModelScope.launch { core.settingsStore.setStoragePromptShown(true) }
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

    fun setThreadsPerDownload(threads: Int) {
        viewModelScope.launch { core.settingsStore.setThreadsPerDownload(threads) }
    }

    fun setSpeedLimitKbps(kbps: Int) {
        viewModelScope.launch { core.settingsStore.setSpeedLimitKbps(kbps) }
    }

    fun setMinThreadSizeKb(kb: Int) {
        viewModelScope.launch { core.settingsStore.setMinThreadSizeKb(kb) }
    }

    fun setMaxErrors(max: Int) {
        viewModelScope.launch { core.settingsStore.setMaxErrors(max) }
    }

    fun setPauseAfterErrorSec(sec: Int) {
        viewModelScope.launch { core.settingsStore.setPauseAfterErrorSec(sec) }
    }

    fun setMultiThreadingMode(mode: String) {
        viewModelScope.launch { core.settingsStore.setMultiThreadingMode(mode) }
    }

    fun setPreallocateFile(enabled: Boolean) {
        viewModelScope.launch { core.settingsStore.setPreallocateFile(enabled) }
    }

    fun setAutoResumeAfterError(enabled: Boolean) {
        viewModelScope.launch { core.settingsStore.setAutoResumeAfterError(enabled) }
    }

    fun setUserAgentPreset(preset: String) {
        viewModelScope.launch { core.settingsStore.setUserAgentPreset(preset) }
    }

    fun setCustomUserAgent(ua: String) {
        viewModelScope.launch { core.settingsStore.setCustomUserAgent(ua) }
    }

    fun setRedactLogs(enabled: Boolean) {
        VdmLogger.redactTokens = enabled
        viewModelScope.launch { core.settingsStore.setRedactLogs(enabled) }
    }

    fun dismissBatteryBanner() {
        viewModelScope.launch { core.settingsStore.setBatteryBannerDismissed(true) }
    }

    fun setBurnedInSubtitleScaleEnabled(enabled: Boolean) {
        viewModelScope.launch { core.settingsStore.setBurnedInSubtitleScaleEnabled(enabled) }
    }

    fun exportLogsToUri(context: Context, uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            VdmLogger.exportToUri(context, uri)
                .onSuccess { postMessage(appContext().getString(R.string.logs_exported_ok)) }
                .onFailure { postMessage(it.message ?: appContext().getString(R.string.logs_export_failed)) }
        }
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
            postMessage(appContext().getString(R.string.msg_save_path_updated, label))
        }
    }

    fun resetSaveFolderToDefault() {
        viewModelScope.launch {
            core.settingsStore.setSaveFolder(null, "")
            postMessage(appContext().getString(R.string.msg_save_path_reset))
        }
    }

    fun installOrUpdateYtDlp() {
        viewModelScope.launch {
            val channel = uiState.value.settings.updateChannel
            val res = core.ytDlpManager.installOrUpdate(channel)
            res.onSuccess { postMessage(it) }
                .onFailure {
                    postMessage(it.message ?: appContext().getString(R.string.ytdlp_init_failed))
                }
        }
    }

    fun openYouTubeSignIn(context: Context) {
        Browser.open(context, "https://accounts.google.com/ServiceLogin?service=youtube", Motion.PUSH)
    }

    fun importYtDlpCookies(context: Context, uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                YtDlpCookieManager.importFromUri(context, uri)
            }
            core.ytDlpManager.refreshCookieFlag()
            res.onSuccess { count ->
                postMessage(appContext().getString(R.string.msg_cookies_imported, count))
            }.onFailure { err ->
                postMessage(err.localizedMessage ?: err.message ?: appContext().getString(R.string.msg_cookies_import_failed))
            }
        }
    }

    fun syncYtDlpCookiesFromBrowser(context: Context) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                YtDlpCookieManager.syncFromWebViewCookieManager(context)
            }
            core.ytDlpManager.refreshCookieFlag()
            res.onSuccess { count ->
                postMessage(appContext().getString(R.string.msg_cookies_imported, count))
            }.onFailure { err ->
                postMessage(err.localizedMessage ?: err.message ?: appContext().getString(R.string.msg_cookies_browser_empty))
            }
        }
    }

    fun clearYtDlpCookies(context: Context) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                YtDlpCookieManager.clearCookies(context)
            }
            core.ytDlpManager.refreshCookieFlag()
            postMessage(appContext().getString(R.string.msg_cookies_cleared))
        }
    }

    fun refreshYtDlpCookieState() {
        core.ytDlpManager.refreshCookieFlag()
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

            val queueTitle = when (queue.id) {
                "main" -> appContext().getString(R.string.queue_main_name)
                "scheduled" -> appContext().getString(R.string.queue_night_name)
                else -> queue.name
            }

            if (enabled) {
                val atSec = (nextStartEpochSec - 60L).coerceAtLeast(System.currentTimeMillis() / 1000 + 5)
                val words = JSONObject()
                    .put("waiting", appContext().getString(R.string.notif_queue_waiting, queueTitle))
                    .put("due_title", appContext().getString(R.string.notif_queue_due_title, queueTitle))
                    .put("due_text", appContext().getString(R.string.notif_queue_due_text))
                    .toString()
                Alarms.wakeAt(context, "$atSec,$nextStartEpochSec", queue.id, words)
                val formattedTime = String.format(Locale.US, "%02d:%02d", hour, minute)
                postMessage(appContext().getString(R.string.msg_queue_scheduled_for, queueTitle, formattedTime))
            } else {
                Alarms.wakeAt(context, null, null, null)
                postMessage(appContext().getString(R.string.msg_schedule_disabled, queueTitle))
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
            inside.ifBlank { "SAF" }
        }.getOrDefault("SAF")
    }
}
