package com.misterdownloadmanager.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListPrefetchScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Transform
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import com.misterdownloadmanager.android.auth.AccountProvider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.MediaConvertFormat
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.data.detectedFormatBadge
import com.misterdownloadmanager.android.data.hasPlayableLocalSource
import com.misterdownloadmanager.android.data.isApkFile
import com.misterdownloadmanager.android.data.isPlayableVideo
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DownloadsScreen(
    uiState: VdmUiState,
    storageRefreshTick: Int,
    onAddLink: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenWhatsAppStatuses: () -> Unit = {},
    onCastToLaptop: () -> Unit = {},
    onFilterChange: (DownloadFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearCompleted: () -> Unit,
    onPauseItem: (DownloadEntity) -> Unit,
    onResumeItem: (DownloadEntity) -> Unit,
    onSelectItem: (DownloadEntity) -> Unit,
    onDeleteItem: (DownloadEntity) -> Unit,
    onRenameItem: (DownloadEntity) -> Unit,
    onOpenFile: (DownloadEntity) -> Unit,
    onWatchNow: (DownloadEntity) -> Unit,
    onStreamItem: (DownloadEntity) -> Unit = {},
    onOpenExternal: (DownloadEntity) -> Unit,
    onShareFile: (DownloadEntity) -> Unit,
    onOpenFolder: (DownloadEntity) -> Unit,
    onRetryConversion: (DownloadEntity) -> Unit = {},
    onRemuxToMkv: (DownloadEntity) -> Unit = {},
    onInstallApk: (DownloadEntity) -> Unit = {},
    onPausePlaylist: (String) -> Unit = {},
    onResumePlaylist: (String) -> Unit = {},
    onRetryPlaylistFailed: (String) -> Unit = {},
    onConvertFormat: (DownloadEntity, MediaConvertFormat) -> Unit = { _, _ -> },
    onMarkWaitingForRefresh: (DownloadEntity) -> Unit = {},
    onCopyErrorNotice: () -> Unit = {},
    onCopyUrlNotice: () -> Unit = {},
    onSignInAccountBrowser: (AccountProvider) -> Unit = {},
    onConnectAccountOAuth: (AccountProvider) -> Unit = {},
    onDisconnectAccount: (AccountProvider) -> Unit = {},
    onDisableBatteryOptimization: () -> Unit,
    onDismissBatteryBanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val batteryRestricted = remember(storageRefreshTick, uiState.settings.batteryBannerDismissed) {
        !uiState.settings.batteryBannerDismissed &&
            !com.misterdownloadmanager.android.BatteryHelper.isIgnoringOptimizations(context)
    }

    val filteredDownloads = remember(uiState.downloads, uiState.filter, uiState.searchQuery) {
        val query = uiState.searchQuery.trim()
        uiState.downloads.filter { item ->
            val matchesFilter = matchesDownloadFilter(item, uiState.filter)
            val matchesQuery = query.isEmpty() ||
                item.fileName.contains(query, ignoreCase = true) ||
                item.displayTitle.contains(query, ignoreCase = true) ||
                item.url.contains(query, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }
    val listEntries = remember(filteredDownloads) {
        buildDownloadListEntries(filteredDownloads)
    }

    var menuExpanded by remember { mutableStateOf(false) }
    var searchExpanded by remember { mutableStateOf(uiState.searchQuery.isNotEmpty()) }
    var showAccountsDialog by remember { mutableStateOf(false) }
    // Disable unsafe LazyLayoutPrefetchState precomposition to prevent Compose MutableVector.add crashes
    val noPrefetchStrategy = remember {
        object : LazyListPrefetchStrategy {
            override fun LazyListPrefetchScope.onScroll(delta: Float, layoutInfo: LazyListLayoutInfo) = Unit
            override fun LazyListPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyListLayoutInfo) = Unit
            override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) = Unit
        }
    }
    val listState = rememberLazyListState(prefetchStrategy = noPrefetchStrategy)

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        val activeCount = uiState.downloads.count {
                            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.MUXING
                        }
                        if (activeCount > 0) {
                            Text(
                                text = stringResource(R.string.active_transfers_count, activeCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                actions = {
                    IconButton(
                        onClick = {
                            if (searchExpanded && uiState.searchQuery.isNotEmpty()) {
                                onSearchChange("")
                            }
                            searchExpanded = !searchExpanded
                        },
                        modifier = Modifier.testTag("topbar_search_button"),
                    ) {
                        Icon(
                            imageVector = if (searchExpanded) Icons.Outlined.Clear else Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.cd_search_downloads),
                            tint = if (searchExpanded || uiState.searchQuery.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(
                        onClick = { showAccountsDialog = true },
                        modifier = Modifier.testTag("topbar_accounts_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ManageAccounts,
                            contentDescription = stringResource(R.string.accounts_section_title),
                            tint = if (uiState.accountsState.any { it.isConnected }) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(
                        onClick = onCastToLaptop,
                        modifier = Modifier.testTag("topbar_cast_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Cast,
                            contentDescription = stringResource(R.string.btn_cast_to_laptop),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(
                        onClick = onOpenBrowser,
                        modifier = Modifier.testTag("topbar_browser_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Public,
                            contentDescription = stringResource(R.string.cd_open_browser),
                        )
                    }
                    IconButton(
                        onClick = onAddLink,
                        modifier = Modifier.testTag("topbar_add_link_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.cd_add_url),
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.testTag("topbar_more_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = stringResource(R.string.cd_transfer_options),
                                tint = if (uiState.filter != DownloadFilter.ALL) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            Text(
                                text = stringResource(R.string.menu_filter_section),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                            DownloadFilter.entries.forEach { filter ->
                                val selected = uiState.filter == filter
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(filter.labelRes),
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                        )
                                    },
                                    leadingIcon = {
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onFilterChange(filter)
                                    },
                                    modifier = Modifier.testTag("menu_filter_${filter.name.lowercase()}"),
                                )
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wa_status_title)) },
                                leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenWhatsAppStatuses()
                                },
                                modifier = Modifier.testTag("menu_whatsapp_status"),
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_pause_all)) },
                                leadingIcon = { Icon(Icons.Outlined.Pause, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onPauseAll()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_resume_all)) },
                                leadingIcon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onResumeAll()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_clear_completed)) },
                                leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onClearCompleted()
                                },
                            )
                        }
                    }
                },
            )

            AnimatedVisibility(
                visible = searchExpanded,
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text(stringResource(R.string.search_downloads_hint)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (uiState.searchQuery.isNotEmpty()) {
                                    onSearchChange("")
                                } else {
                                    searchExpanded = false
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Clear,
                                contentDescription = stringResource(R.string.cd_clear_search),
                            )
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("downloads_search_input"),
                )
            }

            if (batteryRestricted) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.battery_banner_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.battery_banner_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            androidx.compose.material3.TextButton(
                                onClick = onDismissBatteryBanner,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.btn_dismiss))
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(
                                onClick = onDisableBatteryOptimization,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("banner_disable_battery_opt"),
                            ) {
                                Text(stringResource(R.string.btn_disable_battery_opt))
                            }
                        }
                    }
                }
            }

            if (filteredDownloads.isEmpty()) {
                EmptyDownloadsState(
                    hasAnyDownloads = uiState.downloads.isNotEmpty(),
                    onAddLink = onAddLink,
                    onOpenBrowser = onOpenBrowser,
                    modifier = Modifier.weight(1f),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = 6.dp,
                        end = 6.dp,
                        top = 4.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(
                        items = listEntries,
                        key = { it.stableKey },
                        contentType = { it.contentType },
                    ) { entry ->
                        when (entry) {
                            is DownloadListEntry.PlaylistGroup -> CollapsiblePlaylistCard(
                                group = entry,
                                onPausePlaylist = onPausePlaylist,
                                onResumePlaylist = onResumePlaylist,
                                onRetryFailed = onRetryPlaylistFailed,
                                onSelectItem = onSelectItem,
                                onRetryItem = onResumeItem,
                                onOpenItem = { child ->
                                    if (child.isApkFile()) onInstallApk(child) else onOpenFile(child)
                                },
                            )
                            is DownloadListEntry.Single -> {
                                val item = entry.item
                                DownloadCard(
                                    item = item,
                                    onClick = { onSelectItem(item) },
                                    onPause = { onPauseItem(item) },
                                    onResume = { onResumeItem(item) },
                                    onDelete = { onDeleteItem(item) },
                                    onRename = { onRenameItem(item) },
                                    onOpenFile = { onOpenFile(item) },
                                    onWatchNow = { onWatchNow(item) },
                                    onStreamItem = { onStreamItem(item) },
                                    onOpenExternal = { onOpenExternal(item) },
                                    onShareFile = { onShareFile(item) },
                                    onOpenFolder = { onOpenFolder(item) },
                                    onRetryConversion = { onRetryConversion(item) },
                                    onRemuxToMkv = { onRemuxToMkv(item) },
                                    onInstallApk = { onInstallApk(item) },
                                    onConvertFormat = { fmt -> onConvertFormat(item, fmt) },
                                    onMarkWaitingForRefresh = { onMarkWaitingForRefresh(item) },
                                    onCopyErrorNotice = onCopyErrorNotice,
                                    onCopyUrlNotice = onCopyUrlNotice,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showAccountsDialog) {
            ConnectedAccountsQuickDialog(
                accounts = uiState.accountsState,
                onSignInViaBrowser = { provider ->
                    showAccountsDialog = false
                    onSignInAccountBrowser(provider)
                },
                onConnectOAuth = { provider ->
                    onConnectAccountOAuth(provider)
                },
                onDisconnect = { provider ->
                    onDisconnectAccount(provider)
                },
                onDismiss = { showAccountsDialog = false },
            )
        }
    }
}

@Composable
private fun EmptyDownloadsState(
    hasAnyDownloads: Boolean,
    onAddLink: () -> Unit,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(68.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = stringResource(R.string.empty_downloads_title),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(
                if (hasAnyDownloads) R.string.empty_downloads_filtered_title else R.string.empty_downloads_title,
            ),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(
                if (hasAnyDownloads) R.string.empty_downloads_filtered_subtitle else R.string.empty_downloads_subtitle,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onOpenBrowser,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("empty_open_browser_button"),
            ) {
                Icon(Icons.Outlined.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.nav_browser))
            }
            Button(
                onClick = onAddLink,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("empty_add_url_button"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.btn_add_url))
            }
        }
    }
}

@Composable
private fun DownloadCard(
    item: DownloadEntity,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit,
    onOpenFile: () -> Unit,
    onWatchNow: () -> Unit,
    onStreamItem: () -> Unit,
    onOpenExternal: () -> Unit,
    onShareFile: () -> Unit,
    onOpenFolder: () -> Unit,
    onRetryConversion: () -> Unit,
    onRemuxToMkv: () -> Unit,
    onInstallApk: () -> Unit = {},
    onConvertFormat: (MediaConvertFormat) -> Unit,
    onMarkWaitingForRefresh: () -> Unit,
    onCopyErrorNotice: () -> Unit,
    onCopyUrlNotice: () -> Unit = {},
) {
    val vdmColors = LocalVdmColors.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var overflowOpen by remember { mutableStateOf(false) }
    var showConvertDialog by remember(item.id) { mutableStateOf(false) }
    val isVideo = remember(item.id, item.mimeType, item.fileName, item.streamKind, item.ytDlpAudioOnlyExt) {
        item.isPlayableVideo()
    }
    val hasCompletedSegments = item.segmentsTotal > 0 && item.segmentsDone >= item.segmentsTotal
    val canWatchNow by produceState(
        initialValue = false,
        item.id,
        item.status,
        item.partialFilePath,
        item.outputUri,
        hasCompletedSegments,
        isVideo,
    ) {
        value = if (!isVideo) {
            false
        } else {
            withContext(Dispatchers.IO) { item.hasPlayableLocalSource() }
        }
    }
    val isMediaConvertible = remember(item.id, item.status, item.mimeType, item.fileName, item.streamKind, item.ytDlpAudioOnlyExt) {
        item.status == DownloadStatus.COMPLETED &&
            (isVideo || item.mimeType?.startsWith("audio/", ignoreCase = true) == true)
    }
    val canRetryConversion by produceState(
        initialValue = false,
        item.id,
        item.status,
        item.partialFilePath,
        hasCompletedSegments,
    ) {
        val partialPath = item.partialFilePath
        value = if (
            item.status == DownloadStatus.FAILED &&
            item.streamKind == StreamKind.HLS_M3U8 &&
            !partialPath.isNullOrBlank() &&
            hasCompletedSegments
        ) {
            withContext(Dispatchers.IO) {
                runCatching { File(partialPath).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
            }
        } else {
            false
        }
    }
    val canRemuxToMkv by produceState(
        initialValue = false,
        item.id,
        item.status,
        item.partialFilePath,
    ) {
        val partialPath = item.partialFilePath
        value = if (
            item.status == DownloadStatus.FAILED &&
            !partialPath.isNullOrBlank() &&
            partialPath.endsWith(".ts", ignoreCase = true)
        ) {
            withContext(Dispatchers.IO) {
                runCatching { File(partialPath).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
            }
        } else {
            false
        }
    }

    val progressFraction: Double? = VdmProgressPalette.computeProgressFraction(
        bytesDownloaded = item.bytesDownloaded,
        totalBytes = item.totalBytes,
        segmentsDone = item.segmentsDone,
        segmentsTotal = item.segmentsTotal,
        isHls = item.streamKind == StreamKind.HLS_M3U8,
        completed = item.status == DownloadStatus.COMPLETED,
    )

    val statusColor = when (item.status) {
        DownloadStatus.COMPLETED -> vdmColors.success
        DownloadStatus.RUNNING, DownloadStatus.MUXING -> MaterialTheme.colorScheme.primary
        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
        DownloadStatus.PAUSED -> vdmColors.warning
        DownloadStatus.QUEUED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val rawProgressPct = ((progressFraction ?: 0.0) * 100.0).toFloat().coerceIn(0f, 100f)
    val cardProgressPct = if (item.status == DownloadStatus.COMPLETED) 100f else rawProgressPct
    val isBarActive = item.status == DownloadStatus.RUNNING || item.status == DownloadStatus.MUXING

    VdmGlowingBorderCardContainer(
        progressPercent = cardProgressPct,
        isActive = isBarActive,
        cornerRadius = 16.dp,
        outerPadding = 10.dp,
        modifier = Modifier.testTag("download_card_${item.id}"),
    ) {
        Card(
            onClick = onClick,
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(label = statusText(item.status), color = statusColor)
                        StatusBadge(
                            label = when (item.streamKind) {
                                StreamKind.HLS_M3U8 -> "HLS"
                                StreamKind.YTDLP -> "yt-dlp"
                                StreamKind.TORRENT_MAGNET -> "P2P"
                                StreamKind.DIRECT -> "HTTP"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        StatusBadge(
                            label = item.detectedFormatBadge(),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (item.waitingForRefresh && item.status != DownloadStatus.COMPLETED) {
                            StatusBadge(
                                label = stringResource(R.string.badge_waiting_refresh),
                                color = vdmColors.warning,
                            )
                        }
                    }
                }

                // Primary action button (Stream / Pause / Resume / Retry / Open)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (canWatchNow) {
                        IconButton(
                            onClick = onStreamItem,
                            modifier = Modifier.testTag("stream_download_${item.id}"),
                        ) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Outlined.Cast,
                                contentDescription = stringResource(R.string.action_stream_to_laptop),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    when (item.status) {
                        DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                            IconButton(
                                onClick = onPause,
                                modifier = Modifier.testTag("pause_download_${item.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Pause,
                                    contentDescription = stringResource(R.string.cd_pause_download),
                                )
                            }
                        }
                        DownloadStatus.PAUSED -> {
                            IconButton(
                                onClick = onResume,
                                modifier = Modifier.testTag("resume_download_${item.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_resume_download),
                                    tint = vdmColors.go,
                                )
                            }
                        }
                        DownloadStatus.FAILED -> {
                            IconButton(
                                onClick = onResume,
                                modifier = Modifier.testTag("retry_download_${item.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = stringResource(R.string.cd_retry_download),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        DownloadStatus.COMPLETED -> {
                            if (item.isApkFile()) {
                                Button(
                                    onClick = onInstallApk,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("install_apk_${item.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.InstallMobile,
                                        contentDescription = stringResource(R.string.btn_install_apk),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.btn_install_apk))
                                }
                            } else {
                                IconButton(
                                    onClick = onOpenFile,
                                    modifier = Modifier.testTag("open_download_${item.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayArrow,
                                        contentDescription = stringResource(R.string.cd_open_file),
                                        tint = vdmColors.success,
                                    )
                                }
                            }
                        }
                        DownloadStatus.MUXING -> Unit
                    }

                    Box {
                        IconButton(
                            onClick = { overflowOpen = true },
                            modifier = Modifier.testTag("more_download_${item.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = stringResource(R.string.cd_item_actions),
                            )
                        }
                        DropdownMenu(
                            expanded = overflowOpen,
                            onDismissRequest = { overflowOpen = false },
                        ) {
                            if (canWatchNow) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.btn_watch_now)) },
                                    leadingIcon = { Icon(Icons.Outlined.PlayCircle, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onWatchNow()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_stream_to_laptop)) },
                                    leadingIcon = {
                                        Icon(
                                            androidx.compose.material.icons.Icons.Outlined.Cast,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        overflowOpen = false
                                        onStreamItem()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.player_open_external)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onOpenExternal()
                                    },
                                )
                            } else if (item.status == DownloadStatus.COMPLETED) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_open_file)) },
                                    leadingIcon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onOpenFile()
                                    },
                                )
                            }
                            if (item.status == DownloadStatus.COMPLETED) {
                                if (isMediaConvertible) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_convert_format)) },
                                        leadingIcon = { Icon(Icons.Outlined.Transform, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            showConvertDialog = true
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_share)) },
                                    leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onShareFile()
                                    },
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_mark_refresh_link)) },
                                    leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        onMarkWaitingForRefresh()
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.btn_copy_url)) },
                                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    clipboard.setText(AnnotatedString(item.url))
                                    onCopyUrlNotice()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_open_folder)) },
                                leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    onOpenFolder()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_rename_container)) },
                                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    onRename()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete)) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    overflowOpen = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }

            VdmCardProgressBar(
                progressPercent = cardProgressPct,
                isActive = isBarActive,
                modifier = Modifier.fillMaxWidth(),
            )

            // Line 1: Downloaded / Total (~prefix for HLS estimate)  +  Percent & Speed
            val isEstimatedHls = item.streamKind == StreamKind.HLS_M3U8 && item.status != DownloadStatus.COMPLETED
            val sizeLabel = buildString {
                append(HttpHeaderClient.formatBytes(item.bytesDownloaded))
                if (item.totalBytes > 0L) {
                    append(" / ")
                    if (isEstimatedHls) append("~")
                    append(HttpHeaderClient.formatBytes(item.totalBytes))
                }
            }
            val rightLine1 = when (item.status) {
                DownloadStatus.RUNNING -> {
                    val pct = progressFraction?.let { "${(it * 100).toInt()}% • " }.orEmpty()
                    "$pct${HttpHeaderClient.formatSpeed(item.speedBytesPerSec)}"
                }
                DownloadStatus.MUXING -> if (item.conversionStage == "CONVERTING") {
                    stringResource(R.string.conversion_status_converting)
                } else {
                    stringResource(R.string.muxing_container, item.containerFormat.label)
                }
                DownloadStatus.COMPLETED -> if (item.conversionStage == "COMPLETED") {
                    stringResource(R.string.conversion_status_completed)
                } else {
                    "100%"
                }
                else -> progressFraction?.let { "${(it * 100).toInt()}%" }.orEmpty()
            }

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = sizeLabel,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (rightLine1.isNotEmpty()) {
                        Text(
                            text = rightLine1,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Line 2: Full Segment Count / Torrent Seeds+Peers + ETA (never truncated)  &  Save Path
            val hasSegments = item.streamKind == StreamKind.HLS_M3U8 && item.segmentsTotal > 0
            val isTorrent = item.streamKind == StreamKind.TORRENT_MAGNET
            val segEtaLabel = buildString {
                if (hasSegments) {
                    append(stringResource(R.string.segments_progress, item.segmentsDone, item.segmentsTotal))
                } else if (isTorrent && item.status != DownloadStatus.COMPLETED) {
                    append(stringResource(R.string.torrent_seeds_peers, item.seedCount, item.peerCount))
                    if (item.uploadSpeedBytesPerSec > 0L) {
                        append(" • ")
                        append(stringResource(R.string.torrent_upload_speed, HttpHeaderClient.formatSpeed(item.uploadSpeedBytesPerSec)))
                    }
                }
                if (item.status == DownloadStatus.RUNNING && item.etaSeconds > 0L) {
                    if (isNotEmpty()) append(" • ")
                    append(HttpHeaderClient.formatEta(item.etaSeconds))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (segEtaLabel.isNotEmpty()) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = segEtaLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = item.saveDisplayPath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }

            if (canWatchNow && item.status != DownloadStatus.COMPLETED) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onWatchNow,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = vdmColors.go,
                            contentColor = vdmColors.onGo,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("watch_now_${item.id}"),
                    ) {
                        Icon(Icons.Outlined.PlayCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.btn_watch_now),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            if (!item.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = item.errorMessage,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(item.errorMessage))
                                    onCopyErrorNotice()
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("copy_error_${item.id}"),
                            ) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.btn_copy_error), maxLines = 1)
                            }
                            if (canRetryConversion) {
                                Button(
                                    onClick = onRetryConversion,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("retry_conversion_${item.id}"),
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.btn_retry_conversion), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (canRemuxToMkv) {
                                OutlinedButton(
                                    onClick = onRemuxToMkv,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("remux_mkv_${item.id}"),
                                ) {
                                    Icon(Icons.Outlined.Transform, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.btn_remux_mkv), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }

    if (showConvertDialog) {
        AlertDialog(
            onDismissRequest = { showConvertDialog = false },
            title = { Text(stringResource(R.string.dialog_convert_format_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.dialog_convert_format_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MediaConvertFormat.entries.forEach { fmt ->
                        OutlinedButton(
                            onClick = {
                                showConvertDialog = false
                                onConvertFormat(fmt)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("card_convert_format_${fmt.extension}_${item.id}"),
                        ) {
                            Text(
                                text = if (fmt == MediaConvertFormat.MP3) stringResource(R.string.format_mp3_audio) else fmt.label,
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showConvertDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
        )
    }
}

@Composable
private fun StatusBadge(label: String, color: androidx.compose.ui.graphics.Color) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = color.copy(alpha = 0.14f),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun statusText(status: DownloadStatus): String = when (status) {
    DownloadStatus.QUEUED -> stringResource(R.string.status_queued)
    DownloadStatus.RUNNING -> stringResource(R.string.status_running)
    DownloadStatus.PAUSED -> stringResource(R.string.status_paused)
    DownloadStatus.MUXING -> stringResource(R.string.status_muxing)
    DownloadStatus.COMPLETED -> stringResource(R.string.status_completed)
    DownloadStatus.FAILED -> stringResource(R.string.status_failed)
}
