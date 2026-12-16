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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.misterdownloadmanager.android.ui.CaptureDialogSheet
import com.misterdownloadmanager.android.ui.DownloadsScreen
import com.misterdownloadmanager.android.ui.ManualAddLinkDialog
import com.misterdownloadmanager.android.ui.QueuesScreen
import com.misterdownloadmanager.android.ui.RenameDownloadDialog
import com.misterdownloadmanager.android.ui.SettingsScreen
import com.misterdownloadmanager.android.ui.VdmSectionTab
import com.misterdownloadmanager.android.ui.VdmViewModel
import com.misterdownloadmanager.android.ui.theme.VdmTheme

class MainActivity : AppCompatActivity() {

    private val viewModel: VdmViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Mdm)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        Platform.init(applicationContext)
        Browser.init(applicationContext)
        Alarms.rearm(applicationContext)

        if (savedInstanceState == null) {
            viewModel.handleIncomingIntent(this, intent)
        }

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val snackbarHostState = remember { SnackbarHostState() }

            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { /* Foreground service works with or without notification banner on Android 13+ */ }

            val storagePermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { /* Legacy API <= 29 storage permission */ }

            val safFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree(),
            ) { uri ->
                viewModel.updateSaveFolderFromSaf(this, uri)
            }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }

            LaunchedEffect(uiState.snackbarMessage) {
                val msg = uiState.snackbarMessage
                if (!msg.isNullOrBlank()) {
                    snackbarHostState.showSnackbar(msg)
                    viewModel.clearSnackbar()
                }
            }

            VdmTheme(themeMode = uiState.settings.themeMode) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 840.dp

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
                                                contentDescription = "Downloads",
                                            )
                                        },
                                        label = { Text("Downloads") },
                                        modifier = Modifier.testTag("nav_downloads"),
                                    )
                                    NavigationBarItem(
                                        selected = false,
                                        onClick = { viewModel.openBrowser(this@MainActivity) },
                                        icon = {
                                            Icon(
                                                imageVector = Icons.Outlined.Public,
                                                contentDescription = "Browser",
                                            )
                                        },
                                        label = { Text("Browser") },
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
                                                contentDescription = "Queues",
                                            )
                                        },
                                        label = { Text("Queues") },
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
                                                contentDescription = "Settings",
                                            )
                                        },
                                        label = { Text("Settings") },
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
                                        icon = { Icon(Icons.Filled.Download, contentDescription = "Downloads") },
                                        label = { Text("Downloads") },
                                        modifier = Modifier.testTag("rail_downloads"),
                                    )
                                    NavigationRailItem(
                                        selected = false,
                                        onClick = { viewModel.openBrowser(this@MainActivity) },
                                        icon = { Icon(Icons.Filled.Public, contentDescription = "Browser") },
                                        label = { Text("Browser") },
                                        modifier = Modifier.testTag("rail_browser"),
                                    )
                                    NavigationRailItem(
                                        selected = uiState.selectedTab == VdmSectionTab.QUEUES,
                                        onClick = { viewModel.selectTab(VdmSectionTab.QUEUES) },
                                        icon = { Icon(Icons.Filled.Queue, contentDescription = "Queues") },
                                        label = { Text("Queues") },
                                        modifier = Modifier.testTag("rail_queues"),
                                    )
                                    NavigationRailItem(
                                        selected = uiState.selectedTab == VdmSectionTab.SETTINGS,
                                        onClick = { viewModel.selectTab(VdmSectionTab.SETTINGS) },
                                        icon = { Icon(Icons.Filled.Settings, contentDescription = "Settings") },
                                        label = { Text("Settings") },
                                        modifier = Modifier.testTag("rail_settings"),
                                    )
                                }
                            }

                            when (uiState.selectedTab) {
                                VdmSectionTab.DOWNLOADS -> DownloadsScreen(
                                    uiState = uiState,
                                    onAddLink = viewModel::openAddLinkDialog,
                                    onOpenBrowser = { viewModel.openBrowser(this@MainActivity) },
                                    onFilterChange = viewModel::setFilter,
                                    onSearchChange = viewModel::setSearchQuery,
                                    onPauseAll = viewModel::pauseAll,
                                    onResumeAll = viewModel::resumeAll,
                                    onClearCompleted = viewModel::clearCompleted,
                                    onPauseItem = { viewModel.pauseDownload(it.id) },
                                    onResumeItem = { viewModel.resumeDownload(it.id) },
                                    onDeleteItem = { viewModel.deleteDownload(it.id) },
                                    onRenameItem = viewModel::openRenameDialog,
                                    onOpenFile = { viewModel.openFile(this@MainActivity, it) },
                                    onShareFile = { viewModel.shareFile(this@MainActivity, it) },
                                    onOpenFolder = { viewModel.openSaveFolder(this@MainActivity, it) },
                                )
                                VdmSectionTab.QUEUES -> QueuesScreen(
                                    queues = uiState.queues,
                                    downloads = uiState.downloads,
                                    onStartQueue = viewModel::startQueue,
                                    onStopQueue = viewModel::stopQueue,
                                    onToggleSchedule = { queue, enabled, hour, minute ->
                                        viewModel.toggleQueueSchedule(this@MainActivity, queue, enabled, hour, minute)
                                    },
                                )
                                VdmSectionTab.SETTINGS -> SettingsScreen(
                                    settings = uiState.settings,
                                    ytDlpState = uiState.ytDlpState,
                                    onSetThemeMode = viewModel::setThemeMode,
                                    onSetDefaultContainer = viewModel::setDefaultContainer,
                                    onPickSaveFolder = { safFolderLauncher.launch(null) },
                                    onResetSaveFolder = viewModel::resetSaveFolderToDefault,
                                    onSetMaxConcurrent = viewModel::setMaxConcurrent,
                                    onSetWifiOnly = viewModel::setWifiOnly,
                                    onSetUpdateChannel = viewModel::setUpdateChannel,
                                    onInstallOrUpdateYtDlp = viewModel::installOrUpdateYtDlp,
                                    onOpenBrowser = { viewModel.openBrowser(this@MainActivity) },
                                    onOpenBrowserSettings = { viewModel.openBrowserSettings(this@MainActivity) },
                                )
                            }
                        }
                    }

                    // Capture Sheet for FaselHD / Browser / Manual Links
                    val pendingCapture = uiState.pendingCapture
                    if (pendingCapture != null) {
                        CaptureDialogSheet(
                            capture = pendingCapture,
                            queues = uiState.queues,
                            defaultSaveFolderUri = uiState.settings.defaultSaveFolderUri,
                            defaultSaveDisplayPath = uiState.settings.defaultSaveFolderLabel,
                            onPickSaveFolder = { safFolderLauncher.launch(null) },
                            onDownloadNow = { editedName, container, queueId ->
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

                    if (uiState.showAddLinkDialog) {
                        ManualAddLinkDialog(
                            onSubmit = viewModel::submitManualUrl,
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
                }
            }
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
        viewModel.handleIncomingIntent(this, intent)
    }

    companion object {
        @Volatile
        var inFront = false
            private set
    }
}
