package com.misterdownloadmanager.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Queue
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.misterdownloadmanager.android.data.VdmStorage
import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.ui.CaptureDialogSheet
import com.misterdownloadmanager.android.ui.DownloadDetailsSheet
import com.misterdownloadmanager.android.ui.DownloadsScreen
import com.misterdownloadmanager.android.ui.ErrorLogSheet
import com.misterdownloadmanager.android.ui.ManualAddLinkDialog
import com.misterdownloadmanager.android.ui.QueuesScreen
import com.misterdownloadmanager.android.ui.RenameDownloadDialog
import com.misterdownloadmanager.android.ui.SettingsScreen
import com.misterdownloadmanager.android.ui.TorrentCaptureSheet
import com.misterdownloadmanager.android.ui.VdmSectionTab
import com.misterdownloadmanager.android.ui.VdmViewModel
import com.misterdownloadmanager.android.ui.WhatsAppStatusScreen
import com.misterdownloadmanager.android.ui.YtDlpFormatSheet
import com.misterdownloadmanager.android.ui.theme.VdmTheme
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val viewModel: VdmViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Mdm)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        applySavedLocaleIfNeeded()

        Platform.init(applicationContext)
        Browser.init(applicationContext)
        if (Alarms.hasPendingFutureAlarm(applicationContext)) {
            Alarms.rearm(applicationContext)
        }
        lifecycleScope.launch(Dispatchers.IO) {
            VdmStorage.ensureVdmFoldersExist(applicationContext)
        }

        if (savedInstanceState == null) {
            viewModel.handleIncomingIntent(this, intent, referrer?.host)
        }

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val snackbarHostState = remember { SnackbarHostState() }
            val lifecycleOwner = LocalLifecycleOwner.current
            var storageRefreshTick by remember { mutableIntStateOf(0) }
            var showStoragePrompt by remember { mutableStateOf(false) }
            var showWhatsAppStatuses by remember { mutableStateOf(false) }

            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { /* Foreground service continues whether granted or denied */ }

            val legacyStorageLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        VdmStorage.ensureVdmFoldersExist(applicationContext)
                    }
                }
                storageRefreshTick++
            }

            val manageAllFilesLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) {
                lifecycleScope.launch(Dispatchers.IO) {
                    VdmStorage.ensureVdmFoldersExist(applicationContext)
                }
                storageRefreshTick++
            }

            val batteryOptLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) {
                storageRefreshTick++
            }

            val safFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree(),
            ) { uri ->
                viewModel.updateSaveFolderFromSaf(this, uri)
            }

            val exportLogTxtLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("text/plain"),
            ) { uri ->
                viewModel.exportLogsToUri(this, uri)
            }

            val importCookiesLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                viewModel.importYtDlpCookies(this, uri)
            }

            val pickTorrentLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                viewModel.openTorrentUri(this, uri)
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            VdmStorage.ensureVdmFoldersExist(applicationContext)
                        }
                        viewModel.refreshYtDlpCookieState()
                        storageRefreshTick++
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else {
                    lifecycleScope.launch(Dispatchers.IO) {
                        VdmStorage.ensureVdmFoldersExist(applicationContext)
                    }
                }
            }

            LaunchedEffect(uiState.settings.storagePromptShown, storageRefreshTick) {
                if (VdmStorage.needsAllFilesPrompt(this@MainActivity) && !uiState.settings.storagePromptShown) {
                    showStoragePrompt = true
                } else if (VdmStorage.hasStorageAccess(this@MainActivity)) {
                    showStoragePrompt = false
                }
            }

            LaunchedEffect(uiState.snackbarMessage) {
                val msg = uiState.snackbarMessage
                if (!msg.isNullOrBlank()) {
                    snackbarHostState.showSnackbar(msg)
                    viewModel.clearSnackbar()
                }
            }

            val ensureNotificationPermission = remember {
                {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            val requestBatteryUnrestricted = remember {
                {
                    runCatching {
                        batteryOptLauncher.launch(BatteryHelper.createRequestIgnoreIntent(this@MainActivity))
                    }.onFailure { err ->
                        viewModel.postMessage(err.message ?: getString(R.string.battery_opt_restricted))
                    }
                    Unit
                }
            }

            val activeLang = when (uiState.settings.languageMode) {
                "ar" -> "ar"
                "en" -> "en"
                else -> (AppCompatDelegate.getApplicationLocales()[0] ?: Locale.getDefault()).language
            }
            val layoutDirection = if (activeLang == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr

            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                VdmTheme(themeMode = uiState.settings.themeMode) {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val useRail = maxWidth >= 840.dp
                        var streamToLaptopDownloadId by remember { mutableStateOf<String?>(null) }
                        var streamToLaptopExplorerOpen by remember { mutableStateOf(false) }

                        Scaffold(
                            contentWindowInsets = WindowInsets.safeDrawing,
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            bottomBar = {
                                if (!useRail) {
                                    NavigationBar(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        NavigationBarItem(
                                            selected = uiState.selectedTab == VdmSectionTab.DOWNLOADS,
                                            onClick = { viewModel.selectTab(VdmSectionTab.DOWNLOADS) },
                                            icon = {
                                                Icon(
                                                    imageVector = if (uiState.selectedTab == VdmSectionTab.DOWNLOADS) {
                                                        Icons.Filled.Download
                                                    } else {
                                                        Icons.Outlined.Download
                                                    },
                                                    contentDescription = stringResource(R.string.nav_downloads),
                                                )
                                            },
                                            label = { Text(stringResource(R.string.nav_downloads)) },
                                            modifier = Modifier.testTag("nav_downloads"),
                                        )
                                        NavigationBarItem(
                                            selected = false,
                                            onClick = { viewModel.openBrowser(this@MainActivity) },
                                            icon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Public,
                                                    contentDescription = stringResource(R.string.nav_browser),
                                                )
                                            },
                                            label = { Text(stringResource(R.string.nav_browser)) },
                                            modifier = Modifier.testTag("nav_browser"),
                                        )
                                        NavigationBarItem(
                                            selected = uiState.selectedTab == VdmSectionTab.QUEUES,
                                            onClick = { viewModel.selectTab(VdmSectionTab.QUEUES) },
                                            icon = {
                                                Icon(
                                                    imageVector = if (uiState.selectedTab == VdmSectionTab.QUEUES) {
                                                        Icons.Filled.Queue
                                                    } else {
                                                        Icons.Outlined.Queue
                                                    },
                                                    contentDescription = stringResource(R.string.nav_queues),
                                                )
                                            },
                                            label = { Text(stringResource(R.string.nav_queues)) },
                                            modifier = Modifier.testTag("nav_queues"),
                                        )
                                        NavigationBarItem(
                                            selected = uiState.selectedTab == VdmSectionTab.SETTINGS,
                                            onClick = { viewModel.selectTab(VdmSectionTab.SETTINGS) },
                                            icon = {
                                                Icon(
                                                    imageVector = if (uiState.selectedTab == VdmSectionTab.SETTINGS) {
                                                        Icons.Filled.Settings
                                                    } else {
                                                        Icons.Outlined.Settings
                                                    },
                                                    contentDescription = stringResource(R.string.nav_settings),
                                                )
                                            },
                                            label = { Text(stringResource(R.string.nav_settings)) },
                                            modifier = Modifier.testTag("nav_settings"),
                                        )
                                    }
                                }
                            },
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding),
                            ) {
                                if (useRail) {
                                    NavigationRail(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        NavigationRailItem(
                                            selected = uiState.selectedTab == VdmSectionTab.DOWNLOADS,
                                            onClick = { viewModel.selectTab(VdmSectionTab.DOWNLOADS) },
                                            icon = { Icon(Icons.Filled.Download, contentDescription = stringResource(R.string.nav_downloads)) },
                                            label = { Text(stringResource(R.string.nav_downloads)) },
                                            modifier = Modifier.testTag("rail_downloads"),
                                        )
                                        NavigationRailItem(
                                            selected = false,
                                            onClick = { viewModel.openBrowser(this@MainActivity) },
                                            icon = { Icon(Icons.Filled.Public, contentDescription = stringResource(R.string.nav_browser)) },
                                            label = { Text(stringResource(R.string.nav_browser)) },
                                            modifier = Modifier.testTag("rail_browser"),
                                        )
                                        NavigationRailItem(
                                            selected = uiState.selectedTab == VdmSectionTab.QUEUES,
                                            onClick = { viewModel.selectTab(VdmSectionTab.QUEUES) },
                                            icon = { Icon(Icons.Filled.Queue, contentDescription = stringResource(R.string.nav_queues)) },
                                            label = { Text(stringResource(R.string.nav_queues)) },
                                            modifier = Modifier.testTag("rail_queues"),
                                        )
                                        NavigationRailItem(
                                            selected = uiState.selectedTab == VdmSectionTab.SETTINGS,
                                            onClick = { viewModel.selectTab(VdmSectionTab.SETTINGS) },
                                            icon = { Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.nav_settings)) },
                                            label = { Text(stringResource(R.string.nav_settings)) },
                                            modifier = Modifier.testTag("rail_settings"),
                                        )
                                    }
                                }

                                when (uiState.selectedTab) {
                                    VdmSectionTab.DOWNLOADS -> DownloadsScreen(
                                        uiState = uiState,
                                        storageRefreshTick = storageRefreshTick,
                                        onAddLink = viewModel::openAddLinkDialog,
                                        onOpenBrowser = { viewModel.openBrowser(this@MainActivity) },
                                        onOpenWhatsAppStatuses = { showWhatsAppStatuses = true },
                                        onCastToLaptop = {
                                            ensureNotificationPermission()
                                            streamToLaptopDownloadId = null
                                            streamToLaptopExplorerOpen = true
                                        },
                                        onFilterChange = viewModel::setFilter,
                                        onSearchChange = viewModel::setSearchQuery,
                                        onPauseAll = viewModel::pauseAll,
                                        onResumeAll = {
                                            ensureNotificationPermission()
                                            viewModel.resumeAll()
                                        },
                                        onClearCompleted = viewModel::clearCompleted,
                                        onPauseItem = { viewModel.pauseDownload(it.id) },
                                        onResumeItem = {
                                            ensureNotificationPermission()
                                            viewModel.resumeDownload(it.id)
                                        },
                                        onSelectItem = { viewModel.selectDownload(it) },
                                        onDeleteItem = { viewModel.deleteDownload(it.id) },
                                        onRenameItem = viewModel::openRenameDialog,
                                        onOpenFile = { viewModel.openFile(this@MainActivity, it) },
                                        onWatchNow = { viewModel.watchInPlayer(this@MainActivity, it) },
                                        onStreamItem = {
                                            ensureNotificationPermission()
                                            streamToLaptopExplorerOpen = false
                                            streamToLaptopDownloadId = it.id
                                        },
                                        onOpenExternal = { viewModel.openFileExternally(this@MainActivity, it) },
                                        onShareFile = { viewModel.shareFile(this@MainActivity, it) },
                                        onOpenFolder = { viewModel.openSaveFolder(this@MainActivity, it) },
                                        onRetryConversion = {
                                            ensureNotificationPermission()
                                            viewModel.retryConversion(it.id)
                                        },
                                        onRemuxToMkv = {
                                            ensureNotificationPermission()
                                            viewModel.remuxToMkv(it.id)
                                        },
                                        onInstallApk = { viewModel.installApk(this@MainActivity, it) },
                                        onPausePlaylist = { viewModel.pausePlaylist(it) },
                                        onResumePlaylist = {
                                            ensureNotificationPermission()
                                            viewModel.resumePlaylist(it)
                                        },
                                        onRetryPlaylistFailed = {
                                            ensureNotificationPermission()
                                            viewModel.retryPlaylistFailed(it)
                                        },
                                        onConvertFormat = { item, fmt ->
                                            viewModel.convertMediaFormat(item.id, fmt)
                                        },
                                        onMarkWaitingForRefresh = { viewModel.markWaitingForRefresh(it) },
                                        onCopyErrorNotice = {
                                            viewModel.postMessage(getString(R.string.msg_error_copied))
                                        },
                                        onCopyUrlNotice = {
                                            viewModel.postMessage(getString(R.string.msg_url_copied))
                                        },
                                        onSignInAccountBrowser = { provider ->
                                            viewModel.signInAccountViaBrowser(this@MainActivity, provider)
                                        },
                                        onConnectAccountOAuth = { provider ->
                                            viewModel.connectAccountOAuth(this@MainActivity, provider)
                                        },
                                        onDisconnectAccount = { provider ->
                                            viewModel.disconnectAccount(this@MainActivity, provider)
                                        },
                                        onDisableBatteryOptimization = requestBatteryUnrestricted,
                                        onDismissBatteryBanner = viewModel::dismissBatteryBanner,
                                    )
                                    VdmSectionTab.QUEUES -> QueuesScreen(
                                        queues = uiState.queues,
                                        downloads = uiState.downloads,
                                        onStartQueue = {
                                            ensureNotificationPermission()
                                            viewModel.startQueue(it)
                                        },
                                        onStopQueue = viewModel::stopQueue,
                                        onToggleSchedule = { queue, enabled, hour, minute ->
                                            viewModel.toggleQueueSchedule(this@MainActivity, queue, enabled, hour, minute)
                                        },
                                    )
                                    VdmSectionTab.SETTINGS -> SettingsScreen(
                                        settings = uiState.settings,
                                        ytDlpState = uiState.ytDlpState,
                                        storageRefreshTick = storageRefreshTick,
                                        onSetThemeMode = viewModel::setThemeMode,
                                        onSetLanguageMode = viewModel::setLanguageMode,
                                        onSetDefaultContainer = viewModel::setDefaultContainer,
                                        onPickSaveFolder = { safFolderLauncher.launch(null) },
                                        onResetSaveFolder = viewModel::resetSaveFolderToDefault,
                                        onGrantStorageAccess = {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                                manageAllFilesLauncher.launch(VdmStorage.createManageAllFilesIntent(this@MainActivity))
                                            } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                                                legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                            }
                                        },
                                        onDisableBatteryOptimization = requestBatteryUnrestricted,
                                        onSetMaxConcurrent = viewModel::setMaxConcurrent,
                                        onSetThreadsPerDownload = viewModel::setThreadsPerDownload,
                                        onSetSpeedLimitKbps = viewModel::setSpeedLimitKbps,
                                        onSetMinThreadSizeKb = viewModel::setMinThreadSizeKb,
                                        onSetMaxErrors = viewModel::setMaxErrors,
                                        onSetPauseAfterErrorSec = viewModel::setPauseAfterErrorSec,
                                        onSetMultiThreadingMode = viewModel::setMultiThreadingMode,
                                        onSetPreallocateFile = viewModel::setPreallocateFile,
                                        onSetAutoResumeAfterError = viewModel::setAutoResumeAfterError,
                                        onSetUserAgentPreset = viewModel::setUserAgentPreset,
                                        onSetCustomUserAgent = viewModel::setCustomUserAgent,
                                        onSetWifiOnly = viewModel::setWifiOnly,
                                        onSetUpdateChannel = viewModel::setUpdateChannel,
                                        onInstallOrUpdateYtDlp = viewModel::installOrUpdateYtDlp,
                                        onOpenYouTubeSignIn = { viewModel.openYouTubeSignIn(this@MainActivity) },
                                        onSyncBrowserCookies = { viewModel.syncYtDlpCookiesFromBrowser(this@MainActivity) },
                                        onImportCookies = { importCookiesLauncher.launch(arrayOf("text/plain", "*/*")) },
                                        onClearCookies = { viewModel.clearYtDlpCookies(this@MainActivity) },
                                        onOpenBrowser = { viewModel.openBrowser(this@MainActivity) },
                                        onOpenBrowserSettings = { viewModel.openBrowserSettings(this@MainActivity) },
                                        onSetRedactLogs = viewModel::setRedactLogs,
                                        onViewLogs = viewModel::openErrorLogSheet,
                                        onClearLogs = viewModel::postMessage,
                                        onShareLogs = {
                                            runCatching { startActivity(VdmLogger.createShareIntent(this@MainActivity)) }
                                                .onFailure { viewModel.postMessage(getString(R.string.logs_export_failed)) }
                                        },
                                        accountsState = uiState.accountsState,
                                        onSignInAccountBrowser = { provider ->
                                            viewModel.signInAccountViaBrowser(this@MainActivity, provider)
                                        },
                                        onConnectAccountOAuth = { provider ->
                                            viewModel.connectAccountOAuth(this@MainActivity, provider)
                                        },
                                        onDisconnectAccount = { provider ->
                                            viewModel.disconnectAccount(this@MainActivity, provider)
                                        },
                                    )
                                }
                            }
                        }

                        // Social / Video Format Analyzer Bottom Sheet (yt-dlp --dump-single-json)
                        val analysisCapture = uiState.analysisCapture
                        if (analysisCapture != null) {
                            YtDlpFormatSheet(
                                capture = analysisCapture,
                                isAnalyzing = uiState.isAnalyzing,
                                result = uiState.analysisResult,
                                analysisError = uiState.analysisError,
                                hasYtCookies = uiState.ytDlpState.hasCookies,
                                queues = uiState.queues,
                                defaultSaveFolderUri = uiState.settings.defaultSaveFolderUri,
                                defaultSaveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                onPickSaveFolder = { safFolderLauncher.launch(null) },
                                onRetry = viewModel::retryYtDlpAnalysis,
                                onFallbackToStandard = viewModel::fallbackAnalysisToCapture,
                                onOpenYouTubeSignIn = { viewModel.openYouTubeSignIn(this@MainActivity) },
                                onImportCookies = { importCookiesLauncher.launch(arrayOf("text/plain", "*/*")) },
                                onSyncBrowserCookies = { viewModel.syncYtDlpCookiesFromBrowser(this@MainActivity) },
                                onDownloadNow = { editedName, container, queueId, formatId, audioOnlyExt, subtitleLang, embedSubs ->
                                    ensureNotificationPermission()
                                    viewModel.confirmYtDlpSelection(
                                        capture = analysisCapture,
                                        editedName = editedName,
                                        container = container,
                                        saveFolderUri = uiState.settings.defaultSaveFolderUri,
                                        saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                        startPaused = false,
                                        queueId = queueId,
                                        formatId = formatId,
                                        audioOnlyExt = audioOnlyExt,
                                        subtitleLang = subtitleLang,
                                        embedSubs = embedSubs,
                                    )
                                },
                                onAddPaused = { editedName, container, queueId, formatId, audioOnlyExt, subtitleLang, embedSubs ->
                                    viewModel.confirmYtDlpSelection(
                                        capture = analysisCapture,
                                        editedName = editedName,
                                        container = container,
                                        saveFolderUri = uiState.settings.defaultSaveFolderUri,
                                        saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                        startPaused = true,
                                        queueId = queueId,
                                        formatId = formatId,
                                        audioOnlyExt = audioOnlyExt,
                                        subtitleLang = subtitleLang,
                                        embedSubs = embedSubs,
                                    )
                                },
                                onDismiss = viewModel::dismissAnalysis,
                            )
                        }

                        // Standard Capture Sheet (FaselHD / Browser / Direct Links)
                        val pendingCapture = uiState.pendingCapture
                        if (pendingCapture != null) {
                            CaptureDialogSheet(
                                capture = pendingCapture,
                                queues = uiState.queues,
                                defaultSaveFolderUri = uiState.settings.defaultSaveFolderUri,
                                defaultSaveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                onPickSaveFolder = { safFolderLauncher.launch(null) },
                                onDownloadNow = { editedName, container, queueId ->
                                    ensureNotificationPermission()
                                    viewModel.confirmCapture(
                                        capture = pendingCapture,
                                        editedName = editedName,
                                        container = container,
                                        saveFolderUri = uiState.settings.defaultSaveFolderUri,
                                        saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                        startPaused = false,
                                        queueId = queueId,
                                    )
                                },
                                onAddPaused = { editedName, container, queueId ->
                                    viewModel.confirmCapture(
                                        capture = pendingCapture,
                                        editedName = editedName,
                                        container = container,
                                        saveFolderUri = uiState.settings.defaultSaveFolderUri,
                                        saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                        startPaused = true,
                                        queueId = queueId,
                                    )
                                },
                                onDismiss = viewModel::dismissCapture,
                            )
                        }

                        val torrentSheet = uiState.torrentSheet
                        if (torrentSheet != null) {
                            TorrentCaptureSheet(
                                sourceUrl = torrentSheet.capture.url,
                                isLoadingMetadata = torrentSheet.isLoadingMetadata,
                                metadata = torrentSheet.metadata,
                                metadataError = torrentSheet.metadataError,
                                onDownloadNow = { indices, sequential ->
                                    ensureNotificationPermission()
                                    viewModel.confirmTorrentDownload(
                                        selectedIndices = indices,
                                        sequentialMode = sequential,
                                        saveFolderUri = uiState.settings.defaultSaveFolderUri,
                                        saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                        startPaused = false,
                                    )
                                },
                                onAddPaused = { indices, sequential ->
                                    viewModel.confirmTorrentDownload(
                                        selectedIndices = indices,
                                        sequentialMode = sequential,
                                        saveFolderUri = uiState.settings.defaultSaveFolderUri,
                                        saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                        startPaused = true,
                                    )
                                },
                                onPickSaveFolder = { safFolderLauncher.launch(null) },
                                saveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                                onDismiss = viewModel::dismissTorrentSheet,
                            )
                        }

                        val duplicatePrompt = uiState.duplicatePrompt
                        if (duplicatePrompt != null) {
                            AlertDialog(
                                onDismissRequest = viewModel::dismissDuplicatePrompt,
                                title = { Text(stringResource(R.string.dialog_duplicate_title)) },
                                text = {
                                    Text(
                                        text = stringResource(
                                            R.string.dialog_duplicate_body_percent,
                                            duplicatePrompt.existingItem.fileName,
                                            duplicatePrompt.completionPercent.toString(),
                                            duplicatePrompt.downloadedSizeLabel,
                                        ),
                                    )
                                },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            ensureNotificationPermission()
                                            viewModel.resumeExistingWithNewLink()
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("duplicate_resume_existing_button"),
                                    ) {
                                        Text(stringResource(R.string.btn_resume_update_link))
                                    }
                                },
                                dismissButton = {
                                    TextButton(
                                        onClick = viewModel::proceedDuplicateAsNew,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("duplicate_download_new_button"),
                                    ) {
                                        Text(stringResource(R.string.btn_download_new_copy))
                                    }
                                },
                            )
                        }

                        if (uiState.showAddLinkDialog) {
                            ManualAddLinkDialog(
                                onSubmit = viewModel::submitManualUrl,
                                onPickTorrentFile = {
                                    pickTorrentLauncher.launch(arrayOf("application/x-bittorrent", "*/*"))
                                },
                                onDismiss = viewModel::closeAddLinkDialog,
                            )
                        }

                        val renameTarget = uiState.renameTarget
                        if (renameTarget != null) {
                            RenameDownloadDialog(
                                item = renameTarget,
                                onSave = { newTitle, container ->
                                    viewModel.renameDownload(renameTarget, newTitle, container)
                                },
                                onDismiss = viewModel::closeRenameDialog,
                            )
                        }

                        if (uiState.showErrorLogSheet) {
                            ErrorLogSheet(
                                onSaveTxt = { exportLogTxtLauncher.launch("vdm_diagnostics.txt") },
                                onShareTxt = {
                                    runCatching { startActivity(VdmLogger.createShareIntent(this@MainActivity)) }
                                        .onFailure { viewModel.postMessage(getString(R.string.logs_export_failed)) }
                                },
                                onCleared = viewModel::postMessage,
                                onCopied = viewModel::postMessage,
                                onDismiss = viewModel::closeErrorLogSheet,
                            )
                        }

                        val selectedItem = uiState.selectedDownloadId?.let { selId ->
                            uiState.downloads.firstOrNull { it.id == selId }
                        }
                        if (selectedItem != null) {
                            DownloadDetailsSheet(
                                item = selectedItem,
                                configuredThreads = uiState.settings.threadsPerDownload,
                                onCopyUrlNotice = { viewModel.postMessage(getString(R.string.msg_url_copied)) },
                                onCopyErrorNotice = { viewModel.postMessage(getString(R.string.msg_error_copied)) },
                                onPlayOrPartial = { viewModel.watchInPlayer(this@MainActivity, selectedItem) },
                                onStreamToLaptop = {
                                    ensureNotificationPermission()
                                    viewModel.selectDownload(null)
                                    streamToLaptopDownloadId = selectedItem.id
                                },
                                onOpenExternal = { viewModel.openFileExternally(this@MainActivity, selectedItem) },
                                onPause = { viewModel.pauseDownload(selectedItem.id) },
                                onResume = {
                                    ensureNotificationPermission()
                                    viewModel.resumeDownload(selectedItem.id)
                                },
                                onRetryConversion = {
                                    ensureNotificationPermission()
                                    viewModel.retryConversion(selectedItem.id)
                                },
                                onConvertFormat = { fmt ->
                                    viewModel.convertMediaFormat(selectedItem.id, fmt)
                                },
                                onToggleTorrentSequential = { enabled ->
                                    viewModel.toggleTorrentSequential(selectedItem.id, enabled)
                                },
                                onRefreshLink = { newUrl, referer ->
                                    viewModel.refreshDownloadLink(selectedItem.id, newUrl, referer)
                                },
                                onOpenFolder = { viewModel.openSaveFolder(this@MainActivity, selectedItem) },
                                onDelete = { viewModel.deleteDownload(selectedItem.id) },
                                onDismiss = { viewModel.selectDownload(null) },
                            )
                        }

                        val activeStreamItem = streamToLaptopDownloadId?.let { sid ->
                            uiState.downloads.firstOrNull { it.id == sid }
                        }
                        if (activeStreamItem != null || streamToLaptopExplorerOpen) {
                            com.misterdownloadmanager.android.ui.player.StreamToLaptopOverlayHost(
                                download = activeStreamItem,
                                fallbackTarget = activeStreamItem?.outputUri ?: activeStreamItem?.partialFilePath,
                                fallbackTitle = activeStreamItem?.fileName ?: getString(R.string.app_name),
                                externalSubtitleText = null,
                                externalSubtitleFormat = com.misterdownloadmanager.android.engine.SubtitleFormat.SRT,
                                savedPositionMs = activeStreamItem?.lastPlaybackPositionMs ?: 0L,
                                onClose = {
                                    streamToLaptopDownloadId = null
                                    streamToLaptopExplorerOpen = false
                                },
                            )
                        }

                        if (showWhatsAppStatuses) {
                            WhatsAppStatusScreen(
                                onNotice = viewModel::postMessage,
                                onClose = { showWhatsAppStatuses = false },
                            )
                        }

                        if (showStoragePrompt) {
                            AlertDialog(
                                onDismissRequest = {
                                    showStoragePrompt = false
                                    viewModel.markStoragePromptShown()
                                },
                                title = { Text(stringResource(R.string.storage_dialog_title)) },
                                text = { Text(stringResource(R.string.storage_dialog_body)) },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            showStoragePrompt = false
                                            viewModel.markStoragePromptShown()
                                            manageAllFilesLauncher.launch(VdmStorage.createManageAllFilesIntent(this@MainActivity))
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("storage_dialog_grant_button"),
                                    ) {
                                        Text(stringResource(R.string.storage_dialog_grant))
                                    }
                                },
                                dismissButton = {
                                    TextButton(
                                        onClick = {
                                            showStoragePrompt = false
                                            viewModel.markStoragePromptShown()
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("storage_dialog_later_button"),
                                    ) {
                                        Text(stringResource(R.string.storage_dialog_later))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applySavedLocaleIfNeeded() {
        if (localeSyncedOnLaunch) return
        localeSyncedOnLaunch = true
        val saved = getSharedPreferences("vdm_ui_cache", MODE_PRIVATE)
            .getString("language_mode", "system") ?: "system"
        val currentLocales = AppCompatDelegate.getApplicationLocales()
        val currentLang = if (currentLocales.isEmpty) {
            ""
        } else {
            currentLocales[0]?.language?.lowercase(Locale.US).orEmpty()
        }
        val desiredLang = when (saved) {
            "en" -> "en"
            "ar" -> "ar"
            else -> ""
        }
        if (currentLang != desiredLang) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(desiredLang))
        }
    }

    override fun onStart() {
        super.onStart()
        inFront = true
    }

    override fun onStop() {
        inFront = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingIntent(this, intent, referrer?.host)
    }

    companion object {
        @Volatile
        var inFront = false
            private set

        @Volatile
        private var localeSyncedOnLaunch = false
    }
}
